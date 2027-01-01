package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.Page
import net.exyz.app.data.BridgeException
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter

internal data class ProfileUploadsState(
    val posts: List<Post> = emptyList(),
    val page: Int = 0,
    val endReached: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val filtered: Boolean = false,
    val error: Int? = null,
    val appendFailed: Boolean = false,
    val retryBlocked: Boolean = false,
    val retryAfterMs: Long = 0,
    val visibilityDenied: Boolean = false,
    val emptyRaw: Boolean = false,
)

internal class ProfileUploadsViewModel(
    private val session: SiteSession,
    private val userId: Long,
    private val settings: SettingsRepository,
    coroutineScope: CoroutineScope? = null,
    private val publicFavorites: Boolean = false,
) : ViewModel() {
    private val scope = coroutineScope ?: viewModelScope
    private var epoch = session.epoch.get()
    private val accountGeneration = session.accountGeneration
    private val pager = Paginator<Post>(scope) { it.id }
    private var generation = 0L
    private var failedPage: Int? = null
    private var failedRefresh = true
    private var renewalPage: Int? = null
    private val current = MutableStateFlow(ProfileUploadsState())
    val state = combine(current, session.safeOnly, session.preferences.state, session.postCache.revokedIds) { raw, localSafe, prefs, revoked ->
        if (raw.posts.isEmpty()) return@combine raw
        if (!prefs.filterReady || accountGeneration != session.accountGeneration) return@combine raw.copy(posts = emptyList())
        val rules = prefs.value.rules
        val safe = prefs.effectiveSafe(localSafe)
        val visible = raw.posts.filter {
            it.id !in revoked && it.passesContentFilter(
                safe, rules, prefs.value.blockAuthors, userId.takeUnless { publicFavorites },
            )
        }
        raw.copy(posts = visible, filtered = visible.size < raw.posts.size)
    }.stateIn(scope, SharingStarted.Eagerly, current.value)

    init {
        scope.launch {
            combine(session.sessionEpoch, session.safeOnly, session.preferences.state, settings.settings) { version, safe, prefs, app ->
                GridRequest(
                    version, prefs.effectiveSafe(safe), prefs.filterReady, prefs.error.takeUnless { prefs.filterReady },
                    app.galleryDisplay.pageSize, app.galleryDisplay.paginated,
                )
            }.distinctUntilChanged().collect { request ->
                if (request.epoch != session.epoch.get()) return@collect
                pager.invalidate()
                if (accountGeneration != session.accountGeneration) {
                    current.value = ProfileUploadsState()
                    return@collect
                }
                if (epoch != request.epoch || !request.ready) {
                    if (epoch != request.epoch && request.paginated) renewalPage = current.value.page.takeIf { it > 1 }
                    epoch = request.epoch
                    current.value = ProfileUploadsState(error = request.error)
                }
                if (request.ready) {
                    load(reset = true, target = renewalPage.takeIf { request.paginated })
                    renewalPage = null
                }
            }
        }
    }

    fun permits(post: Post, safe: Boolean, rules: Blacklist, blockAuthors: Boolean): Boolean =
        accountGeneration == session.accountGeneration && post.site == session.site &&
            post.id !in session.postCache.revokedIds.value && post.passesContentFilter(safe, rules, blockAuthors, userId.takeUnless { publicFavorites })

    fun listedPost(postId: Long): Post? {
        val prefs = session.preferences.state.value
        if (!prefs.filterReady || accountGeneration != session.accountGeneration) return null
        return state.value.posts.firstOrNull { it.id == postId &&
            permits(it, prefs.effectiveSafe(session.safeOnly.value), prefs.value.rules, prefs.value.blockAuthors) }
    }

    fun neighbors(postId: Long): Pair<Post?, Post?> {
        val prefs = session.preferences.state.value
        if (!prefs.filterReady || accountGeneration != session.accountGeneration) return null to null
        return session.listNeighbors(state.value.posts, postId, userId.takeUnless { publicFavorites })
    }

    fun applyDetail(id: Long, post: Post?) {
        if (epoch != session.epoch.get()) return
        val prefs = session.preferences.state.value.value
        val allowed = post?.takeIf { permits(it, session.isEffectiveSafe(), prefs.rules, prefs.blockAuthors) }
        current.update { state ->
            if (state.posts.none { it.id == id }) return@update state
            val posts = state.posts.mapNotNull { if (it.id == id) allowed else it }
            state.copy(posts = posts, filtered = state.filtered || posts.isEmpty())
        }
    }

    private data class GridRequest(
        val epoch: Long, val safe: Boolean, val ready: Boolean, val error: Int?,
        val pageSize: Int, val paginated: Boolean,
    )

    fun refresh() {
        if (!current.value.loading) load(true)
    }
    fun retry() {
        if (epoch != session.epoch.get() || current.value.loading || current.value.loadingMore) return
        if (!session.isFilterPolicyReady()) session.preferences.refresh() else load(failedRefresh, failedPage)
    }
    fun loadMore() {
        val ui = current.value
        if (!ui.loading && !ui.loadingMore && !ui.endReached && ui.page > 0) load(false)
    }
    fun previousPage() {
        val ui = current.value
        if (!ui.loading && !ui.loadingMore && ui.page > 1) load(false, ui.page - 1)
    }
    fun goToPage(page: Int) {
        val ui = current.value
        if (!ui.loading && !ui.loadingMore && page > 0 && page != ui.page) load(false, page)
    }

    private fun load(reset: Boolean, target: Int? = null) {
        if (epoch != session.epoch.get() || !session.isFilterPolicyReady() || userId <= 0 || current.value.retryBlocked ||
            (publicFavorites && !session.site.capabilities.publicFavorites)
        ) {
            return
        }
        val requestGeneration = ++generation
        val requestEpoch = epoch
        val revocationVersion = session.postCache.revocationVersion()
        val ui = current.value
        val display = settings.settings.value.galleryDisplay
        val page = target ?: if (reset) 1 else ui.page + 1
        val safe = session.isEffectiveSafe()
        val auth = session.credentials.get()
        val query = "user_id:$userId order:id_desc" + if (safe) " rating:s" else ""
        pager.load(reset, display.pageSize, { requestEpoch == session.epoch.get() },
            onStart = { current.update { it.copy(loading = reset, loadingMore = !reset, error = null, appendFailed = false) } },
            fetch = {
                if (publicFavorites) session.galleryGateway.publicFavorites(userId, page, display.pageSize, auth) { requestEpoch == session.epoch.get() }
                else Page(session.galleryGateway.search(query, page, display.pageSize, auth) { requestEpoch == session.epoch.get() })
            },
            onSuccess = { loaded, end, wasReset ->
                session.cacheIfCurrent(requestEpoch) {
                    val prefs = session.preferences.state.value.value
                    val rules = prefs.rules
                    val rows = loaded.items.mapNotNull { listed ->
                        if (session.postCache.revokedSince(listed.id, revocationVersion)) null
                        else {
                            val restored = session.postCache.allowFiltered(listed.id, revocationVersion) {
                                it.passesContentFilter(safe, rules, prefs.blockAuthors)
                            }
                            val candidate = if (!restored && session.postCache.newerThan(listed.id, revocationVersion))
                                session.postCache.get(listed.id) else session.currentPost(listed)
                            if (candidate != null && permits(candidate, safe, rules, prefs.blockAuthors)) {
                                val version = if (restored) session.postCache.revocationVersion() else revocationVersion
                                session.postCache.put(candidate, version)
                            }
                            candidate
                        }
                    }
                    failedPage = null
                    current.update { state -> state.copy(
                        posts = if (wasReset || display.paginated) rows else pager.merge(state.posts, rows),
                        page = page, endReached = end, loading = false, loadingMore = false,
                        filtered = rows.isEmpty() && (loaded.rawCount > 0 || (!wasReset && state.filtered)), error = null,
                        visibilityDenied = false, emptyRaw = page == 1 && loaded.rawCount == 0,
                    ) }
                }
            },
            onFailure = { error ->
                failedRefresh = reset
                failedPage = page
                val wait = (error as? BridgeException.Limited)?.waitMs ?: 0L
                current.update { it.copy(loading = false, loadingMore = false,
                    appendFailed = !reset && !display.paginated && page == it.page + 1,
                    posts = if (publicFavorites && error is BridgeException.Denied) emptyList() else it.posts,
                    filtered = if (publicFavorites && error is BridgeException.Denied) false else it.filtered,
                    endReached = if (publicFavorites && error is BridgeException.Denied) true else it.endReached,
                    visibilityDenied = publicFavorites && error is BridgeException.Denied,
                    error = if (publicFavorites && error is BridgeException.Denied) null else userMessage(error), retryBlocked = wait > 0, retryAfterMs = wait) }
                if (wait > 0) scope.launch {
                    retryCountdown(wait) { remaining ->
                        if (requestGeneration == generation && requestEpoch == session.epoch.get()) {
                            current.update { it.copy(retryBlocked = remaining > 0, retryAfterMs = remaining) }
                        }
                    }
                }
            },
        )
    }
}
