package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
    private val epoch = session.epoch.get()
    private val pager = Paginator<Post>(scope) { it.id }
    private var generation = 0L
    private val current = MutableStateFlow(ProfileUploadsState())
    val state = current.asStateFlow()

    init {
        scope.launch {
            combine(session.sessionEpoch, session.safeOnly, session.preferences.state, settings.settings) { generation, safe, prefs, app ->
                listOf(generation, safe, prefs.ready, prefs.value.safe, prefs.value.blocked, prefs.value.blockAuthors,
                    app.galleryDisplay.pageSize, app.galleryDisplay.paginated)
            }.distinctUntilChanged().collect {
                generation++
                pager.invalidate()
                current.value = ProfileUploadsState()
                if (epoch == session.epoch.get() && session.isPreferencesReady() && userId > 0) refresh()
            }
        }
    }

    fun refresh() = load(true)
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
        val ui = current.value
        val display = settings.settings.value.galleryDisplay
        val page = if (reset) 1 else target ?: ui.page + 1
        val safe = session.isEffectiveSafe()
        val prefs = session.preferences.state.value.value
        val rules = Blacklist(prefs.blocked)
        val auth = session.credentials.get()
        val query = "user_id:$userId order:id_desc" + if (safe) " rating:s" else ""
        pager.load(reset, display.pageSize, { epoch == session.epoch.get() },
            onStart = { current.update { if (reset) it.copy(loading = true, error = null) else it.copy(loadingMore = true, error = null) } },
            fetch = {
                if (publicFavorites) session.galleryGateway.publicFavorites(userId, page, display.pageSize, auth) { epoch == session.epoch.get() }
                else Page(session.galleryGateway.search(query, page, display.pageSize, auth) { epoch == session.epoch.get() })
            },
            onSuccess = { loaded, end, wasReset ->
                val visible = loaded.items.filter { (!safe || it.rating == "s") && !rules.hides(it) &&
                    (!prefs.blockAuthors || !rules.hidesAuthor(it.uploaderId, it.uploaderName)) }
                session.cacheIfCurrent(epoch) { session.postCache.putAll(visible) }
                current.update { state -> state.copy(
                    posts = if (wasReset || display.paginated) visible else pager.merge(state.posts, visible),
                    page = page, endReached = end, loading = false, loadingMore = false,
                    filtered = visible.isEmpty() && (loaded.rawCount > 0 || (!wasReset && state.filtered)), error = null,
                    visibilityDenied = false, emptyRaw = wasReset && loaded.rawCount == 0,
                ) }
            },
            onFailure = { error ->
                val wait = (error as? BridgeException.Limited)?.retryAfterMs?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0L
                current.update { it.copy(loading = false, loadingMore = false,
                    posts = if (publicFavorites && error is BridgeException.Denied) emptyList() else it.posts,
                    filtered = if (publicFavorites && error is BridgeException.Denied) false else it.filtered,
                    endReached = if (publicFavorites && error is BridgeException.Denied) true else it.endReached,
                    visibilityDenied = publicFavorites && error is BridgeException.Denied,
                    error = if (publicFavorites && error is BridgeException.Denied) null else userMessage(error), retryBlocked = wait > 0) }
                if (wait > 0) scope.launch {
                    delay(wait)
                    if (requestGeneration == generation && epoch == session.epoch.get()) {
                        current.update { it.copy(retryBlocked = false) }
                    }
                }
            },
        )
    }
}
