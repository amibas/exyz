package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.data.Credentials
import net.exyz.app.data.FetchedPreferences
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.PostFilterPolicy
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.toFilterPolicy

internal data class PreferenceState(
    val value: SitePreferences = SitePreferences(),
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: Int? = null,
    val saved: Int = 0,
    val ready: Boolean = false,
    val filterReady: Boolean = ready,
    val origin: FilterPolicyOrigin = if (ready) FilterPolicyOrigin.REMOTE_CONFIRMED else FilterPolicyOrigin.UNKNOWN,
) {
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
    private var generation = 0L
    private var accessDenied = false

    fun switchAccount(requireFresh: Boolean = false) {
        job?.cancel()
        job = null
        current.value = PreferenceState()
        accessDenied = false
        launchLoad(null, requireFresh = requireFresh)
    }

    fun restoreGuest(value: SitePreferences) {
        job?.cancel()
        job = null
        generation++
        accessDenied = false
        current.value = PreferenceState(
            value = value,
            ready = true,
            filterReady = true,
            origin = FilterPolicyOrigin.GUEST_LOCAL,
        )
        applied(value)
    }

    fun refresh() {
        if (!current.value.saving) launchLoad(null)
    }

    fun save(value: SitePreferences) {
        if (!current.value.saving && !current.value.loading && current.value.ready) launchLoad(value)
    }

    private fun launchLoad(change: SitePreferences?, requireFresh: Boolean = false) {
        job?.cancel()
        val auth = credentials()
        val before = current.value
        val requestSession = session()
        val requestGeneration = ++generation
        current.value = before.copy(
            loading = change == null,
            saving = change != null,
            error = null,
        )
        job = scope.launch {
            try {
                if (requestSession != session() || requestGeneration != generation) throw CancellationException()
                val result = if (change == null) {
                    if (requireFresh || accessDenied || before.ready) fetchFresh(auth) else fetch(auth)
                } else {
                    FetchedPreferences(
                        value = savePreferences(auth, before.value, change),
                        origin = before.origin,
                    )
                }
                if (requestSession != session() || requestGeneration != generation) return@launch
                accessDenied = false
                val fullReady = !result.filterOnly
                current.value = PreferenceState(
                    value = result.value,
                    ready = fullReady,
                    filterReady = true,
                    origin = result.origin,
                    error = if (result.filterOnly) R.string.network_error else null,
                    saved = before.saved + if (change == null) 0 else 1,
                )
                applied(result.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestSession != session() || requestGeneration != generation) return@launch
                // A failed retry must not reinstate a cached policy after a Site refusal.
                if (change == null && isAccessRefusal(e)) {
                    accessDenied = true
                    current.value = PreferenceState(error = userMessage(e), saved = before.saved)
                } else {
                    current.value = before.copy(
                        loading = false,
                        saving = false,
                        error = userMessage(e),
                    )
                }
            }
        }
    }

    private fun isAccessRefusal(error: Throwable): Boolean =
        error is BridgeException.Auth ||
            error is BridgeException.Denied ||
            (error is IOException && (error.message == "auth" || error.message == "denied"))
}
