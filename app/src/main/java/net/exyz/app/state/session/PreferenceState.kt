package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.data.Credentials
import net.exyz.app.data.FetchedPreferences
import net.exyz.app.data.isAccessRefusal
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PostFilterPolicy
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.toFilterPolicy

internal data class PreferenceState(
    val value: SitePreferences = SitePreferences(),
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: Int? = null,
    val retryAfterMs: Long = 0L,
    val saved: Int = 0,
    val ready: Boolean = false,
    val filterReady: Boolean = ready,
    val storageBlocked: Boolean = false,
    val origin: FilterPolicyOrigin = if (ready) FilterPolicyOrigin.REMOTE_CONFIRMED else FilterPolicyOrigin.UNKNOWN,
) {
    fun effectiveSafe(localSafe: Boolean): Boolean = localSafe || value.safe || !filterReady

    fun poolReadingPolicy(localSafe: Boolean, revoked: Set<Long>, denied: Set<Long>) = PoolReadingPolicy(
        safe = effectiveSafe(localSafe),
        rules = value.rules,
        blockAuthors = value.blockAuthors,
        siteAccessDenied = !filterReady,
        revokedIds = revoked,
        deniedIds = denied,
    )

    val filterPolicy: PostFilterPolicy? get() = value.toFilterPolicy().takeIf { filterReady }
    val fullPreferences: SitePreferences? get() = value.takeIf { ready }
    val isCachedFilter: Boolean get() = filterReady && origin == FilterPolicyOrigin.CONFIRMED_CACHE
}

internal class PreferenceController(
    private val scope: CoroutineScope,
    private val fetch: suspend (Credentials) -> FetchedPreferences,
    private val savePreferences: suspend (Credentials, SitePreferences, SitePreferences) -> SitePreferences,
    private val credentials: () -> Credentials,
    private val session: () -> Long,
    private val fetchFresh: suspend (Credentials) -> FetchedPreferences = fetch,
    private val applied: (SitePreferences) -> Unit,
) {
    private val current = MutableStateFlow(PreferenceState())
    val state = current.asStateFlow()
    private var job: Job? = null
    private var cooldownJob: Job? = null
    private var hasCooldown = false
    private var retryDeadlineNanos = 0L
    private var generation = 0L
    private var accessDenied = false

    fun switchAccount(requireFresh: Boolean = false) {
        synchronized(this) {
            job?.cancel()
            job = null
            cancelCooldown()
            current.value = PreferenceState()
            accessDenied = false
            launchLoad(null, requireFresh = requireFresh)
        }
    }

    fun restoreGuest(value: SitePreferences) {
        synchronized(this) {
            if (current.value.storageBlocked) return
            job?.cancel()
            job = null
            cancelCooldown()
            generation++
            accessDenied = false
            current.value = PreferenceState(
                value = value,
                ready = true,
                filterReady = true,
                origin = FilterPolicyOrigin.GUEST_LOCAL,
            )
        }
        applied(value)
    }

    fun clear(storageBlocked: Boolean = false) {
        synchronized(this) {
            job?.cancel()
            job = null
            cancelCooldown()
            generation++
            accessDenied = false
            current.value = if (storageBlocked) {
                PreferenceState(storageBlocked = true, error = R.string.session_storage_unavailable)
            } else PreferenceState()
        }
    }

    fun cancel() {
        synchronized(this) {
            job?.cancel()
            job = null
            cancelCooldown()
            generation++
        }
    }

    fun refresh() {
        synchronized(this) {
            val state = current.value
            if (state.storageBlocked || state.saving || state.loading || blockedByCooldown(state)) return
            launchLoad(null)
        }
    }

    // A pending request and its old rules cannot verify a restore, even for the same account.
    @Synchronized
    fun reloadAfterBackup(replace: () -> Unit) {
        replace()
        val before = current.value
        val reset = PreferenceState(error = before.error, retryAfterMs = before.retryAfterMs)
        current.value = reset
        if (!blockedByCooldown(reset)) {
            launchLoad(null)
        } else {
            // Fence off any in-flight request using old credentials while keeping the countdown live.
            job?.cancel()
            job = null
            val requestGeneration = ++generation
            startCooldown(current.value.retryAfterMs, session(), requestGeneration)
        }
    }

    suspend fun awaitLoad() {
        synchronized(this) { job }?.join()
    }

    @Synchronized
    fun beginStorageCheck(): Boolean {
        val state = current.value
        if (!state.storageBlocked || state.loading) return false
        current.value = state.copy(loading = true)
        return true
    }

    fun onNetworkRecovered() {
        synchronized(this) {
            val state = current.value
            if (state.storageBlocked || state.saving || state.loading) return
            if (accessDenied || !credentials().isSignedIn || state.origin == FilterPolicyOrigin.GUEST_LOCAL) return
            val staleOrFailed = state.origin == FilterPolicyOrigin.CONFIRMED_CACHE ||
                !state.filterReady ||
                !state.ready ||
                state.error != null
            if (!staleOrFailed || blockedByCooldown(state)) return
            launchLoad(null)
        }
    }

    fun save(value: SitePreferences) {
        synchronized(this) {
            val state = current.value
            if (state.saving || state.loading || !state.ready || blockedByCooldown(state)) return
            launchLoad(value)
        }
    }

    private fun blockedByCooldown(state: PreferenceState): Boolean {
        if (!hasCooldown) return false
        val remainingNanos = retryDeadlineNanos - System.nanoTime()
        if (remainingNanos <= 0L) {
            hasCooldown = false
            return false
        }
        val remainingMs = (remainingNanos + 999_999L) / 1_000_000L
        if (state.retryAfterMs != remainingMs) current.value = state.copy(retryAfterMs = remainingMs)
        return true
    }

    private fun cancelCooldown() {
        cooldownJob?.cancel()
        cooldownJob = null
        hasCooldown = false
    }

    private fun startCooldown(waitMs: Long, requestSession: Long, requestGeneration: Long) {
        cancelCooldown()
        val safeWaitMs = waitMs.coerceAtMost(MAX_COOLDOWN_MS)
        hasCooldown = true
        retryDeadlineNanos = System.nanoTime() + safeWaitMs * 1_000_000L
        cooldownJob = scope.launch {
            retryCountdown(safeWaitMs) { remaining ->
                synchronized(this@PreferenceController) {
                    if (requestSession != session() || requestGeneration != generation) return@synchronized
                    if (remaining <= 0L) {
                        hasCooldown = false
                        cooldownJob = null
                    }
                    current.value = current.value.copy(retryAfterMs = remaining)
                }
            }
        }
    }

    private fun launchLoad(change: SitePreferences?, requireFresh: Boolean = false) {
        job?.cancel()
        cancelCooldown()
        val auth = credentials()
        val before = current.value
        val requestSession = session()
        val requestGeneration = ++generation
        val useFresh = requireFresh || accessDenied || before.ready || before.isCachedFilter
        current.value = before.copy(
            loading = change == null,
            saving = change != null,
            error = null,
            retryAfterMs = 0L,
        )
        job = scope.launch {
            var toApply: SitePreferences? = null
            try {
                if (requestSession != session() || requestGeneration != generation) throw CancellationException()
                val result = if (change == null) {
                    if (useFresh) fetchFresh(auth) else fetch(auth)
                } else {
                    FetchedPreferences(
                        value = savePreferences(auth, before.value, change),
                        origin = before.origin,
                    )
                }
                synchronized(this@PreferenceController) {
                    if (requestSession != session() || requestGeneration != generation) return@synchronized
                    cancelCooldown()
                    accessDenied = false
                    val fullReady = !result.filterOnly
                    current.value = PreferenceState(
                        value = result.value,
                        ready = fullReady,
                        filterReady = true,
                        origin = result.origin,
                        error = if (result.filterOnly) R.string.network_error else null,
                        retryAfterMs = 0L,
                        saved = before.saved + if (change == null) 0 else 1,
                    )
                    toApply = result.value
                }
            } catch (e: CancellationException) {
                // Only native in-band cancellations leave the coroutine active for the current generation.
                if (currentCoroutineContext().isActive) {
                    synchronized(this@PreferenceController) {
                        if (requestSession == session() && requestGeneration == generation) {
                            current.value = before.copy(loading = false, saving = false, retryAfterMs = 0L)
                        }
                    }
                }
                throw e
            } catch (e: Exception) {
                synchronized(this@PreferenceController) {
                    if (requestSession != session() || requestGeneration != generation) return@synchronized
                    // A failed retry must not reinstate a cached policy after a Site refusal.
                    if (e.isAccessRefusal()) {
                        cancelCooldown()
                        accessDenied = true
                        current.value = PreferenceState(error = userMessage(e), saved = before.saved)
                    } else {
                        val waitMs = (e as? BridgeException.Limited)?.waitMs?.coerceAtMost(MAX_COOLDOWN_MS) ?: 0L
                        current.value = before.copy(
                            loading = false,
                            saving = false,
                            error = userMessage(e),
                            retryAfterMs = waitMs,
                        )
                        if (waitMs > 0L) startCooldown(waitMs, requestSession, requestGeneration)
                    }
                }
            }
            toApply?.let(applied)
        }
    }

    private companion object {
        const val MAX_COOLDOWN_MS = Long.MAX_VALUE / 1_000_000L
    }
}
