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
    private val current = MutableStateFlow(ProfileUploadsState())
    val state = current.asStateFlow()

    init {
        scope.launch {
            combine(session.sessionEpoch, session.safeOnly, session.preferences.state, settings.settings) { generation, safe, prefs, app ->
                listOf(generation, safe, prefs.ready, prefs.value.safe, prefs.value.blocked, prefs.value.blockAuthors,
                    app.galleryDisplay.pageSize, app.galleryDisplay.paginated)
            }.distinctUntilChanged().collect {
                if (accountGeneration == session.accountGeneration) epoch = session.epoch.get()
                generation++
                pager.invalidate()
                current.value = ProfileUploadsState()
                if (epoch == session.epoch.get() && session.isPreferencesReady() && userId > 0) refresh()
            }
        }
    }

    fun permits(post: Post, safe: Boolean, rules: Blacklist, blockAuthors: Boolean): Boolean {
        if (safe && post.rating != "s") return false
        if (rules.isEmpty) return true
        val subject = if (!publicFavorites && post.uploaderId <= 0) post.copy(uploaderId = userId) else post
        return !rules.hides(subject) && (!blockAuthors || !rules.hidesAuthor(subject.uploaderId, subject.uploaderName))
    }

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

    fun refresh() = load(true)
    fun retry() = if (failedRefresh) load(true) else load(false, failedPage)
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
        if (epoch != session.epoch.get() || !session.isPreferencesReady() || userId <= 0 || current.value.retryBlocked ||
            (publicFavorites && !session.site.capabilities.publicFavorites)) return
        val requestGeneration = ++generation
        val requestEpoch = epoch
        val ui = current.value
        val display = settings.settings.value.galleryDisplay
        val page = if (reset) 1 else target ?: ui.page + 1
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
                val visible = loaded.items.filter { permits(it, safe, rules, prefs.blockAuthors) }
                session.cacheIfCurrent(requestEpoch) { session.postCache.putAll(visible) }
                failedPage = null
                current.update { state -> state.copy(
                    posts = if (wasReset || display.paginated) visible else pager.merge(state.posts, visible),
                    page = page, endReached = end, loading = false, loadingMore = false,
                    filtered = visible.isEmpty() && (loaded.rawCount > 0 || (!wasReset && state.filtered)), error = null,
                    visibilityDenied = false, emptyRaw = wasReset && loaded.rawCount == 0,
                ) }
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
