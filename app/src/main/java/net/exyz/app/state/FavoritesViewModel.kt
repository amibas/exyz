package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.Page
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post
import net.exyz.app.model.filterBySafety

internal data class FavoritesUiState(
    val posts: List<Post> = emptyList(),
    val page: Int = 0,
    val endReached: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: Int? = null,
    val refreshFailed: Boolean = false,
    val refreshed: Boolean = false,
    val filter: FavoriteFilter = FavoriteFilter(),
)

/**
 * Pure Navigation 3 entry-scoped [ViewModel] owning Favorites pagination and [FavoriteFilter].
 * Reactively overlays [SiteSession.favoriteOverrides] and refreshes autonomously on
 * [SiteSession.observeQueryPolicy] and per-page display settings.
 */
internal class FavoritesViewModel(
    val siteSession: SiteSession,
    private val settingsRepository: SettingsRepository,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val paginator = Paginator<Post>(vmScope) { it.id }
    private val current = MutableStateFlow(FavoritesUiState())
    private var active = initialActive
    private var dirty = false

    val state: StateFlow<FavoritesUiState> = combine(
        current,
        siteSession.favoriteOverrides,
    ) { ui, overrides ->
        if (overrides.isEmpty()) return@combine ui
        val filtered = ui.posts.mapNotNull { post ->
            val override = overrides[post.id]
            when {
                override == false -> null
                override == true && !post.favorited -> post.copy(favorited = true)
                else -> post
            }
        }
        if (filtered == ui.posts) ui else ui.copy(posts = filtered)
    }.stateIn(vmScope, SharingStarted.Eagerly, current.value)

    init {
        siteSession.observeQueryPolicy(vmScope) { change, safe ->
            when {
                change == QueryChange.SESSION -> {
                    paginator.invalidate()
                    current.value = FavoritesUiState()
                }
                safe == null -> {
                    paginator.invalidate()
                    current.update { FavoritesUiState(filter = it.filter) }
                }
                change == QueryChange.INITIAL -> {
                    if (current.value.page != 0 || current.value.loading) return@observeQueryPolicy
                }
                safe && !active -> retainSafePosts()
            }
            refresh()
        }
        vmScope.launch {
            settingsRepository.settings
                .map { GalleryDisplayState(it.galleryDisplay, it.galleryPageDisplays).forPage(GalleryPage.FAVORITES) }
                .map { it.pageSize to it.paginated }
                .distinctUntilChanged()
                .drop(1)
                .collect { refresh() }
        }
    }

    private fun cancelInFlight() {
        paginator.invalidate()
        current.update {
            if (it.loading || it.loadingMore) it.copy(loading = false, loadingMore = false) else it
        }
    }

    private fun retainSafePosts() {
        current.update { state ->
            val filtered = state.posts.filterBySafety(safeOnly = true)
            if (filtered.size == state.posts.size) state else state.copy(posts = filtered)
        }
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active && dirty) refresh()
    }

    private fun currentDisplay() = GalleryDisplayState(
        settingsRepository.settings.value.galleryDisplay,
        settingsRepository.settings.value.galleryPageDisplays,
    ).forPage(GalleryPage.FAVORITES)

    fun refresh() {
        dirty = siteSession.credentials.get().isSignedIn
        if (!active) {
            cancelInFlight()
        } else if (dirty && siteSession.isFilterPolicyReady()) {
            dirty = false
            load(reset = true)
        }
    }

    fun neighbors(postId: Long) = siteSession.listNeighbors(state.value.posts, postId)
    fun contains(postId: Long) = state.value.posts.any { it.id == postId }

    fun loadMore() {
        val ui = current.value
        if (ui.loading || ui.loadingMore || ui.endReached || ui.page == 0) return
        load(reset = false)
    }

    fun previousPage() {
        val ui = current.value
        if (!currentDisplay().paginated || ui.loading || ui.loadingMore || ui.page <= 1) return
        load(reset = false, step = -1)
    }

    fun goToPage(target: Int) {
        val ui = current.value
        if (!currentDisplay().paginated || ui.loading || ui.loadingMore || target < 1 || target == ui.page) return
        load(reset = false, targetPage = target)
    }

    fun setFilter(filter: FavoriteFilter) {
        if (filter == current.value.filter) return
        paginator.invalidate()
        current.update { FavoritesUiState(filter = filter) }
        refresh()
    }

    fun clearFilter() = setFilter(FavoriteFilter())

    fun toggleFavorite(post: Post) {
        siteSession.toggleFavorite(
            post = post,
            onSettled = { nowFavorited ->
                if (nowFavorited && current.value.filter.active) refresh()
            },
        )
    }

    private fun load(reset: Boolean, step: Int = 1, targetPage: Int? = null) {
        val creds = siteSession.credentials.get()
        if (!creds.isSignedIn || !siteSession.isFilterPolicyReady()) return
        val ui = current.value
        val display = currentDisplay()
        val requestSession = siteSession.epoch.get()
        val cacheVersion = siteSession.postCache.revocationVersion()
        val page = when {
            reset -> 1
            targetPage != null -> targetPage
            else -> ui.page + step
        }
        val safeOnly = siteSession.isEffectiveSafe()
        val activeFilter = ui.filter
        val limit = display.pageSize

        paginator.load(
            reset = reset,
            pageSize = limit,
            isCurrent = { requestSession == siteSession.epoch.get() },
            onStart = {
                current.update {
                    if (reset) {
                        val kept = it.posts.filterBySafety(safeOnly)
                        it.copy(
                            posts = kept,
                            page = if (kept.isNotEmpty()) it.page else 0,
                            endReached = false,
                            loading = true,
                            loadingMore = false,
                            error = null,
                            refreshFailed = false,
                        )
                    } else {
                        it.copy(loadingMore = true, error = null, refreshFailed = false)
                    }
                }
            },
            fetch = {
                if (requestSession != siteSession.epoch.get()) throw CancellationException()
                if (activeFilter.active) {
                    val tags = activeFilter.searchTags(siteSession.site, creds.username, creds.accountId, safeOnly)
                        ?: throw java.io.IOException("bad_request")
                    Page(gateway.search(tags, page, limit, creds))
                } else {
                    gateway.favorites(page, limit, creds, safeOnly)
                }
            },
            onSuccess = { loaded, endReached, wasReset ->
                val visible = loaded.items.filterBySafety(safeOnly)
                siteSession.cacheIfCurrent(requestSession) { siteSession.postCache.putAll(visible, cacheVersion) }
                current.update {
                    if (display.paginated && !wasReset && targetPage == null && step > 0 && loaded.rawCount == 0) {
                        it.copy(endReached = true, loadingMore = false, refreshFailed = false)
                    } else {
                        it.copy(
                            posts = if (wasReset || display.paginated) visible else paginator.merge(it.posts, visible),
                            page = page,
                            refreshed = wasReset && it.posts.isNotEmpty(),
                            endReached = endReached,
                            loading = false,
                            loadingMore = false,
                            refreshFailed = false,
                        )
                    }
                }
            },
            onFailure = { error ->
                current.update {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        error = userMessage(error),
                        refreshFailed = reset && it.posts.isNotEmpty(),
                    )
                }
            },
        )
    }
}
