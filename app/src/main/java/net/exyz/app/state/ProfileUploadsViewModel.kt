package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.Page
import net.exyz.app.data.BridgeException
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post

internal fun Post.permittedBy(safe: Boolean, rules: Blacklist, blockAuthors: Boolean, uploadOwner: Long? = null): Boolean {
    if (safe && rating != "s") return false
    if (rules.isEmpty) return true
    val subject = if (uploaderId <= 0 && uploadOwner != null) copy(uploaderId = uploadOwner) else this
    return !rules.hides(subject) && (!blockAuthors || !rules.hidesAuthor(subject.uploaderId, subject.uploaderName))
}

internal data class ProfileUploadsState(
    val posts: List<Post> = emptyList(),
    val page: Int = 0,
    val endReached: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val filtered: Boolean = false,
    val error: Int? = null,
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
    val state = current.asStateFlow()

    init {
        scope.launch {
            session.postCache.revokedIds.collect { revoked ->
                current.update { state ->
                    if (state.posts.none { it.id in revoked }) return@update state
                    val posts = state.posts.filterNot { it.id in revoked }
                    state.copy(posts = posts, filtered = state.filtered || posts.isEmpty())
                }
            }
        }
        scope.launch {
            combine(session.sessionEpoch, session.safeOnly, session.preferences.state, settings.settings) { version, safe, prefs, app ->
                GridRequest(version, safe || prefs.value.safe, prefs.filterReady, prefs.error.takeUnless { prefs.filterReady },
                    prefs.value.blocked, prefs.value.blockAuthors, app.galleryDisplay.pageSize, app.galleryDisplay.paginated)
            }.distinctUntilChanged().collect { request ->
                if (request.epoch != session.epoch.get()) return@collect
                generation++
                pager.invalidate()
                if (accountGeneration != session.accountGeneration) {
                    current.value = ProfileUploadsState()
                    return@collect
                }
                if (epoch != request.epoch && request.paginated) renewalPage = current.value.page.takeIf { it > 1 }
                epoch = request.epoch
                current.value = ProfileUploadsState(error = request.error)
                if (request.ready) {
                    load(reset = true, target = renewalPage.takeIf { request.paginated })
                    renewalPage = null
                }
            }
        }
    }

    fun permits(post: Post, safe: Boolean, rules: Blacklist, blockAuthors: Boolean): Boolean =
        post.id !in session.postCache.revokedIds.value && post.permittedBy(safe, rules, blockAuthors, userId.takeUnless { publicFavorites })

    fun applyDetail(id: Long, post: Post?) {
        if (epoch != session.epoch.get()) return
        val prefs = session.preferences.state.value.value
        val allowed = post?.takeIf { permits(it, session.isEffectiveSafe(), Blacklist(prefs.blocked), prefs.blockAuthors) }
        current.update { state ->
            if (state.posts.none { it.id == id }) return@update state
            val posts = state.posts.mapNotNull { if (it.id == id) allowed else it }
            state.copy(posts = posts, filtered = state.filtered || posts.isEmpty())
        }
    }

    private data class GridRequest(
        val epoch: Long, val safe: Boolean, val ready: Boolean, val error: Int?,
        val blocked: String, val blockAuthors: Boolean, val pageSize: Int, val paginated: Boolean,
    )

    fun refresh() = load(true)
    fun retry() {
        if (epoch != session.epoch.get()) return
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
            (publicFavorites && !session.site.capabilities.publicFavorites)) return
        val requestGeneration = ++generation
        val requestEpoch = epoch
        val revocationVersion = session.postCache.revocationVersion()
        val ui = current.value
        val display = settings.settings.value.galleryDisplay
        val page = target ?: if (reset) 1 else ui.page + 1
        val safe = session.isEffectiveSafe()
        val prefs = session.preferences.state.value.value
        val rules = Blacklist(prefs.blocked)
        val auth = session.credentials.get()
        val query = "user_id:$userId order:id_desc" + if (safe) " rating:s" else ""
        pager.load(reset, display.pageSize, { requestEpoch == session.epoch.get() },
            onStart = { current.update { if (reset) it.copy(loading = true, error = null) else it.copy(loadingMore = true, error = null) } },
            fetch = {
                if (publicFavorites) session.galleryGateway.publicFavorites(userId, page, display.pageSize, auth) { requestEpoch == session.epoch.get() }
                else Page(session.galleryGateway.search(query, page, display.pageSize, auth) { requestEpoch == session.epoch.get() })
            },
            onSuccess = { loaded, end, wasReset ->
                session.cacheIfCurrent(requestEpoch) {
                    val visible = loaded.items.mapNotNull { listed ->
                        if (session.postCache.revokedSince(listed.id, revocationVersion) ||
                            !listed.permittedBy(safe, rules, prefs.blockAuthors, userId.takeUnless { publicFavorites })) null
                        else {
                            val restored = session.postCache.allowFiltered(listed.id, revocationVersion) {
                                it.permittedBy(safe, rules, prefs.blockAuthors)
                            }
                            val candidate = if (!restored && session.postCache.newerThan(listed.id, revocationVersion))
                                session.postCache.get(listed.id) else session.currentPost(listed)
                            candidate?.takeIf { permits(it, safe, rules, prefs.blockAuthors) }?.also {
                                val version = if (restored) session.postCache.revocationVersion() else revocationVersion
                                session.postCache.put(it, version)
                            }
                        }
                    }
                    failedPage = null
                    current.update { state -> state.copy(
                        posts = if (wasReset || display.paginated) visible else pager.merge(state.posts, visible),
                        page = page, endReached = end, loading = false, loadingMore = false,
                        filtered = visible.isEmpty() && (loaded.rawCount > 0 || (!wasReset && state.filtered)), error = null,
                        visibilityDenied = false, emptyRaw = page == 1 && loaded.rawCount == 0,
                    ) }
                }
            },
            onFailure = { error ->
                failedRefresh = reset
                failedPage = page
                val wait = (error as? BridgeException.Limited)?.waitMs ?: 0L
                current.update { it.copy(loading = false, loadingMore = false,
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
