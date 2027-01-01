package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import net.exyz.app.data.BridgeException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.NotesCache
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RestoredBackupSite
import net.exyz.app.data.SessionLruCache
import net.exyz.app.data.SessionPoolCache
import net.exyz.app.data.SessionPostCache
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.identityFor
import net.exyz.app.data.passesContentFilter
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter
import net.exyz.app.model.PostFilterPolicy
import net.exyz.app.model.Site
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class ViewerIdentity(val id: Long? = null, val problem: VoteProblem? = null)

private data class SiteQueryPolicy(val epoch: Long, val safe: Boolean?)

internal enum class QueryChange { INITIAL, SESSION, POLICY }

/**
 * Slim per-[Site] session core owning cross-destination state:
 * active credentials and [sessionEpoch], remote/guest [preferences] and [effectiveSafe] policy,
 * reactive [favoriteOverrides] bus with active mutation-job cancellation on account switch,
 * bounded session caches, and the slimmed [refreshAfterBackup] coordinator.
 */
internal class SiteSession(
    val site: Site,
    val scope: CoroutineScope,
    val galleryGateway: GalleryGateway,
    val preferencesGateway: PreferencesGateway,
    val accountSession: GalleryAccountSession = GalleryAccountSession(),
    val postCache: SessionPostCache = SessionPostCache(),
    val poolCache: SessionPoolCache = SessionPoolCache(),
    val notesCache: NotesCache = NotesCache(),
    initialSafeOnly: Boolean = false,
    private val onPreferencesApplied: () -> Unit = {},
) {
    val credentials: AtomicReference<Credentials> get() = accountSession.credentials
    val epoch: AtomicLong get() = accountSession.epoch
    val account: MutableStateFlow<AccountUiState> get() = accountSession.account

    private val _sessionEpoch = MutableStateFlow(accountSession.epoch.get())
    val sessionEpoch: StateFlow<Long> = _sessionEpoch.asStateFlow()

    private val _viewer = MutableStateFlow(ViewerIdentity())
    val viewer = _viewer.asStateFlow()
    val viewerId: Long? get() = viewer.value.id
    @Volatile var accountGeneration: Long = 0
        private set
    // A verified Login can return to its Post. Backup, logout and explicit switches cannot.
    @Volatile var activatedByLogin: Boolean = false
        private set
    private var verification: Job? = null

    @Synchronized
    fun verifyViewer() {
        val auth = credentials.get()
        if (!auth.isSignedIn || viewerId != null || verification?.isActive == true) return
        val requestEpoch = epoch.get()
        _viewer.value = ViewerIdentity()
        verification = scope.launch {
            val result = try {
                val identity = galleryGateway.verify(auth.username, auth.key)
                if (identity.id <= 0) throw BridgeException.Auth()
                ViewerIdentity(identity.id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                ViewerIdentity(problem = VoteProblem(userMessage(error), signIn = error is BridgeException.Auth,
                    retryAfterMs = voteProblem(error).retryAfterMs))
            }
            synchronized(this@SiteSession) {
                if (requestEpoch != epoch.get()) return@launch
                _viewer.value = result
            }
            val problem = result.problem ?: return@launch
            if (problem.retryAfterMs > 0) {
                delay(problem.retryAfterMs)
                synchronized(this@SiteSession) {
                    if (requestEpoch == epoch.get()) _viewer.value = ViewerIdentity(problem = problem.copy(retryAfterMs = 0))
                }
            }
        }
    }

    suspend fun signIn(username: String, key: String, save: CredentialStore.Writer.(Credentials) -> Unit) {
        val requestEpoch = epoch.get()
        val identity = galleryGateway.verify(username, key)
        if (identity.id <= 0) throw BridgeException.Auth()
        val auth = site.verifiedCredentials(username, key, identity)
        CredentialStore.Writer.withLock {
            synchronized(this@SiteSession) {
                if (epoch.get() != requestEpoch) throw CancellationException()
                save.invoke(this, auth)
                activate(auth, identity.id, requireFresh = true) {}
            }
        }
    }

    suspend fun signOut(
        requestEpoch: Long = epoch.get(),
        clear: CredentialStore.Writer.() -> Unit,
    ) {
        CredentialStore.Writer.withLock {
            synchronized(this@SiteSession) {
                if (epoch.get() != requestEpoch) throw CancellationException()
                clear.invoke(this)
                activate(Credentials.ANONYMOUS, null) {}
            }
        }
    }

    private val _savedSearchesEpoch = MutableStateFlow(0L)
    val savedSearchesEpoch: StateFlow<Long> = _savedSearchesEpoch.asStateFlow()

    val safeOnly = MutableStateFlow(initialSafeOnly)

    val preferences = PreferenceController(
        scope = scope,
        fetch = preferencesGateway::fetchWithOrigin,
        savePreferences = preferencesGateway::save,
        credentials = credentials::get,
        session = epoch::get,
        fetchFresh = { preferencesGateway.fetchWithOrigin(it, allowOfflineFallback = false) },
    ) {
        onPreferencesApplied()
    }

    val effectiveSafe: StateFlow<Boolean> = combine(safeOnly, preferences.state) { localSafe, prefs ->
        prefs.effectiveSafe(localSafe)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = preferences.state.value.effectiveSafe(initialSafeOnly),
    )

    init {
        scope.launch {
            combine(safeOnly, preferences.state) { local, prefs -> local to prefs.filterPolicy }
                .distinctUntilChanged().collect {
                    synchronized(this@SiteSession) {
                        if (postCache.revokedIds.value.isEmpty()) return@collect
                        val prefs = preferences.state.value
                        if (!prefs.filterReady) return@collect
                        val safe = prefs.effectiveSafe(safeOnly.value)
                        postCache.restoreFiltered { it.passesContentFilter(safe, prefs.value.rules, prefs.value.blockAuthors) }
                    }
                }
        }
    }

    // Read readiness and safety together so one confirmation cannot submit two different Site queries.
    private val queryPolicy = combine(sessionEpoch, safeOnly, preferences.state) { version, local, prefs ->
        SiteQueryPolicy(version, if (prefs.filterReady) prefs.effectiveSafe(local) else null)
    }.filter { it.epoch == epoch.get() }.distinctUntilChanged()

    fun observeQueryPolicy(owner: CoroutineScope, onChange: (QueryChange, Boolean?) -> Unit) {
        var previousEpoch = epoch.get()
        owner.launch {
            var initial = true
            queryPolicy.collect { policy ->
                val change = when {
                    policy.epoch != previousEpoch -> QueryChange.SESSION
                    initial -> QueryChange.INITIAL
                    else -> QueryChange.POLICY
                }
                previousEpoch = policy.epoch
                initial = false
                onChange(change, policy.safe)
            }
        }
    }

    private val _favoriteOverrides = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val favoriteOverrides: StateFlow<Map<Long, Boolean>> = _favoriteOverrides.asStateFlow()

    private val favoriteMutationJobs = mutableMapOf<Long, Job>()
    private val postVotes = mutableMapOf<Long, PostVoteTarget>()
    private val commentVotes = mutableMapOf<Long, CommentVotes>()

    @Synchronized
    fun attachCommentVotes(postId: Long, thread: CommentThread): CommentVotes =
        commentVotes.getOrPut(postId) { CommentVotes(this, postId) }.also { it.attach(thread) }

    @Synchronized
    fun detachCommentVotes(postId: Long, thread: CommentThread) {
        if (commentVotes[postId]?.detach(thread) == true) commentVotes.remove(postId)
    }

    @Synchronized
    fun attachPostVote(id: Long, entry: Job, uploadOwner: Long?): PostVoteTarget {
        val target = postVotes.getOrPut(id) { PostVoteTarget(this, id) }
        if (uploadOwner != null) target.uploadOwner = uploadOwner
        target.readers++
        entry.invokeOnCompletion {
            synchronized(this) {
                if (--target.readers == 0 && !target.state.value.vote.waiting) {
                    target.reset()
                    postVotes.remove(id, target)
                }
            }
        }
        return target
    }

    /** An overlapping listing may predate a detail read or access denial. */
    @Synchronized
    fun currentPost(listed: Post): Post? {
        val read = postVotes[listed.id]?.state?.value?.read ?: return listed
        return read.post ?: listed.takeIf { read.error == net.exyz.app.R.string.filtered_post && listed.id !in postCache.revokedIds.value }
    }

    private val tagCountCache = SessionLruCache<String, Long>(MAX_TAG_COUNTS)
    val poolCoordinator = PoolSessionCoordinator(this, scope)

    fun isEffectiveSafe(): Boolean = preferences.state.value.effectiveSafe(safeOnly.value)

    fun canReadOffline(record: DownloadRecord): Boolean {
        val prefs = preferences.state.value
        return prefs.filterReady &&
            record.site == site.id &&
            record.postId !in postCache.revokedIds.value &&
            record.postId !in poolCoordinator.deniedIds.value &&
            record.state == DownloadState.DONE &&
            !record.localUri.isNullOrBlank() &&
            record.passesContentFilter(prefs.effectiveSafe(safeOnly.value), prefs.value.rules, prefs.value.blockAuthors)
    }

    val poolPolicies = combine(
        safeOnly, preferences.state, postCache.revokedIds, poolCoordinator.deniedIds,
    ) { localSafe, prefs, revoked, denied -> prefs.poolReadingPolicy(localSafe, revoked, denied) }.distinctUntilChanged()

    fun poolReadingPolicy(): PoolReadingPolicy = preferences.state.value.poolReadingPolicy(
        safeOnly.value, postCache.revokedIds.value, poolCoordinator.deniedIds.value,
    )

    // Permission results and I/O may resume before the next composition.
    fun isPolicyCurrent(expectedEpoch: Long, displayed: PoolReadingPolicy): Boolean {
        val prefs = preferences.state.value
        return epoch.get() == expectedEpoch && prefs.filterReady && !displayed.siteAccessDenied &&
            prefs.effectiveSafe(safeOnly.value) == displayed.safe && prefs.value.rules == displayed.rules &&
            prefs.value.blockAuthors == displayed.blockAuthors && postCache.revokedIds.value == displayed.revokedIds &&
            poolCoordinator.deniedIds.value == displayed.deniedIds
    }

    fun isFilterPolicyReady(): Boolean = preferences.state.value.filterReady

    fun isPreferencesReady(): Boolean = preferences.state.value.ready

    fun filterPolicyOrigin(): FilterPolicyOrigin = preferences.state.value.origin

    fun currentFilterPolicy(): PostFilterPolicy? = preferences.state.value.filterPolicy

    @Synchronized
    fun onNetworkRecovered() = preferences.onNetworkRecovered()

    @Synchronized
    fun switchAccount(auth: Credentials, onReset: () -> Unit = {}) = activate(auth, null, onReset = onReset)

    private fun activate(
        auth: Credentials,
        verifiedId: Long?,
        requireFresh: Boolean = false,
        onReset: () -> Unit,
    ) {
        val sameViewer = verifiedId != null && verifiedId == viewerId
        verification?.cancel()
        verification = null
        if (!sameViewer) {
            accountGeneration++
            commentVotes.values.toList().forEach { it.closeThreads() }
        }
        _viewer.value = ViewerIdentity()
        cancelFavoriteMutations()
        _favoriteOverrides.value = emptyMap()
        accountSession.switchAccount(auth, preferences, requireFresh = requireFresh) {
            clearCaches(preserveCommunityWait = sameViewer)
            onReset()
        }
        _viewer.value = ViewerIdentity(verifiedId)
        activatedByLogin = verifiedId != null
        _sessionEpoch.value = accountSession.epoch.get()
    }

    fun setFavoriteOverride(postId: Long, favorited: Boolean) {
        _favoriteOverrides.update { it + (postId to favorited) }
    }

    fun clearFavoriteOverrides() {
        _favoriteOverrides.value = emptyMap()
    }

    fun toggleFavorite(
        post: Post,
        onFailure: (Throwable) -> Unit = {},
        onSettled: (Boolean) -> Unit = {},
    ) {
        val auth = credentials.get()
        if (!auth.isSignedIn || post.site != site) return
        val currentFavorited = _favoriteOverrides.value[post.id] ?: post.favorited
        val target = !currentFavorited
        val requestSession = epoch.get()

        synchronized(favoriteMutationJobs) {
            favoriteMutationJobs.remove(post.id)?.cancel()
        }
        _favoriteOverrides.update { it + (post.id to target) }

        var launchedJob: Job? = null
        val job = scope.launch {
            try {
                val applied = galleryGateway.setFavorite(post.id, target, auth) {
                    requestSession == epoch.get()
                }
                if (applied && requestSession == epoch.get()) {
                    onSettled(target)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                if (requestSession == epoch.get()) {
                    _favoriteOverrides.update { it + (post.id to currentFavorited) }
                    onFailure(error)
                }
            } finally {
                synchronized(favoriteMutationJobs) {
                    if (favoriteMutationJobs[post.id] === launchedJob) {
                        favoriteMutationJobs.remove(post.id)
                    }
                }
            }
        }
        launchedJob = job
        synchronized(favoriteMutationJobs) {
            favoriteMutationJobs[post.id] = job
        }
    }

    private var storageCheck: (suspend (Site) -> RestoredBackupSite)? = null

    @Synchronized
    fun blockStorage(check: suspend (Site) -> RestoredBackupSite) {
        clearSession(storageBlocked = true)
        storageCheck = check
    }

    @Synchronized
    fun recheckSession() {
        val check = storageCheck ?: return
        if (!preferences.beginStorageCheck()) return
        val current = epoch.get()
        scope.launch {
            while (true) {
                val expectedSafe = synchronized(this@SiteSession) {
                    if (current != epoch.get() || storageCheck !== check) return@launch
                    safeOnly.value
                }
                val result = check(site)
                val retry = synchronized(this@SiteSession) {
                    if (current != epoch.get() || storageCheck !== check) return@launch
                    if (safeOnly.value != expectedSafe) {
                        true
                    } else {
                        applySession(result, check)
                        false
                    }
                }
                if (!retry) return@launch
            }
        }
    }

    suspend fun reconcileAfterBackup(restored: RestoredBackupSite, check: suspend (Site) -> RestoredBackupSite) {
        val appliedEpoch: Long
        while (true) {
            val expectedEpoch: Long
            val expectedSafe: Boolean
            val expectedCheck: (suspend (Site) -> RestoredBackupSite)?
            synchronized(this) {
                expectedEpoch = epoch.get()
                expectedSafe = safeOnly.value
                expectedCheck = storageCheck
            }
            val verified = check(site)
            val outcome = synchronized(this) {
                if (epoch.get() != expectedEpoch || safeOnly.value != expectedSafe || storageCheck !== expectedCheck) {
                    null
                } else {
                    applySession(verified, check) to epoch.get()
                }
            }
            if (outcome != null) {
                if (!outcome.first) return
                appliedEpoch = outcome.second
                break
            }
        }
        preferences.awaitLoad()
        if (epoch.get() == appliedEpoch && !isFilterPolicyReady()) throw IOException("Session refresh failed")
    }

    @Synchronized
    private fun applySession(restored: RestoredBackupSite, check: suspend (Site) -> RestoredBackupSite): Boolean {
        if (!restored.credentialsReadable || restored.safeOnly == null) {
            blockStorage(check)
            return false
        }
        storageCheck = null
        safeOnly.value = restored.safeOnly
        refreshAfterBackup(restored.credentials, restored.savedSearches)
        return true
    }

    @Synchronized
    fun refreshAfterBackup(
        restoredCredentials: Credentials?,
        restoredSavedSearches: List<String>? = null,
        onResetSearches: (List<String>?) -> Unit = {},
    ) {
        val nextAuth = restoredCredentials ?: Credentials.ANONYMOUS
        val currentAuth = credentials.get()
        if (preferences.state.value.storageBlocked || nextAuth.identityFor(site) != currentAuth.identityFor(site)) {
            switchAccount(nextAuth) { onResetSearches(restoredSavedSearches) }
        } else {
            preferences.reloadAfterBackup { credentials.set(nextAuth) }
            account.update { it.copy(username = nextAuth.username) }
            onResetSearches(restoredSavedSearches)
            _savedSearchesEpoch.update { it + 1L }
        }
    }

    // Keep the epoch check and cache write atomic with respect to account changes.
    @Synchronized
    fun cacheIfCurrent(requestSession: Long, write: () -> Unit) {
        if (requestSession != epoch.get()) throw CancellationException()
        write()
    }

    suspend fun loadPool(id: Long, requestSession: Long = epoch.get()): PoolSummary =
        poolCoordinator.loadPoolSummary(id, requestSession)

    suspend fun tagCounts(tags: List<String>): Map<String, Long> {
        val requestSession = epoch.get()
        val missing = tagCountCache.read { cache -> tags.filter { cache[it] == null } }
        if (missing.isNotEmpty()) {
            try {
                val loaded = galleryGateway.tagCounts(missing)
                cacheIfCurrent(requestSession) {
                    tagCountCache.mutate { cache -> cache.putAll(loaded) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                // Retain the cached subset offline.
            }
        }
        return tagCountCache.read { cache ->
            buildMap { tags.forEach { tag -> cache[tag]?.let { put(tag, it) } } }
        }
    }

    fun activeFavoriteMutationCount(): Int = synchronized(favoriteMutationJobs) {
        favoriteMutationJobs.values.count { it.isActive }
    }

    private fun cancelFavoriteMutations() {
        val toCancel = synchronized(favoriteMutationJobs) {
            val copy = favoriteMutationJobs.values.toList()
            favoriteMutationJobs.clear()
            copy
        }
        toCancel.forEach { it.cancel() }
    }

    @Synchronized
    fun release() {
        storageCheck = null
        clearSession(storageBlocked = false)
    }

    private fun clearSession(storageBlocked: Boolean) {
        val nextEpoch = epoch.incrementAndGet()
        preferences.clear(storageBlocked)
        credentials.set(Credentials.ANONYMOUS)
        account.value = AccountUiState()
        accountGeneration++
        commentVotes.values.toList().forEach { it.closeThreads() }
        verification?.cancel()
        verification = null
        _viewer.value = ViewerIdentity()
        cancelFavoriteMutations()
        _favoriteOverrides.value = emptyMap()
        clearCaches()
        activatedByLogin = false
        _sessionEpoch.value = nextEpoch
    }

    private fun clearCaches(preserveCommunityWait: Boolean = false) {
        postVotes.values.forEach { it.reset(preserveCommunityWait) }
        if (!preserveCommunityWait) postVotes.clear()
        if (preserveCommunityWait) commentVotes.values.forEach { it.reauthenticate() }
        else {
            commentVotes.values.forEach { it.reset() }
            commentVotes.clear()
        }
        tagCountCache.clear()
        postCache.clear()
        poolCache.clear()
        notesCache.clearAll()
        poolCoordinator.clear()
    }

    private companion object {
        const val MAX_TAG_COUNTS = 256
    }
}

/** Pure overlay helper used by destination ViewModels to reflect [SiteSession.favoriteOverrides]. */
internal fun List<Post>.withFavoriteOverrides(overrides: Map<Long, Boolean>): List<Post> {
    if (overrides.isEmpty()) return this
    var changed = false
    val mapped = map { post ->
        val override = overrides[post.id]
        if (override != null && override != post.favorited) {
            changed = true
            post.copy(favorited = override)
        } else {
            post
        }
    }
    return if (changed) mapped else this
}
