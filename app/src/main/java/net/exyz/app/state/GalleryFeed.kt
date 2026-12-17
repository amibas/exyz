package net.exyz.app.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.Post

internal class GalleryFeed(
    scope: CoroutineScope,
    private val gateway: GalleryGateway,
    private val credentials: () -> Credentials,
    private val pageSize: () -> Int,
    private val paginated: () -> Boolean,
    private val session: () -> Long,
    private val safeOnly: () -> Boolean,
    private val ready: () -> Boolean,
    private val onLoaded: (List<Post>) -> Unit,
    private val queryRequired: Boolean,
) {
    private val pager = Paginator<Post>(scope) { it.id }
    private val current = MutableStateFlow(GalleryUiState())
    val state = current.asStateFlow()

    fun snapshot(): GalleryUiState = current.value

    fun restore(state: GalleryUiState) {
        pager.invalidate()
        current.value = state.copy(loading = false, loadingMore = false)
    }

    fun submit(query: String, filters: Map<String, String> = current.value.filters) {
        pager.invalidate()
        current.update { GalleryUiState(query = query, filters = filters, sort = it.sort, rankingPeriod = it.rankingPeriod) }
        refresh()
    }

    fun refresh() = load(reset = true)

    fun loadMore() {
        val state = current.value
        if (state.loading || state.loadingMore || state.endReached || state.page == 0) return
        load(reset = false)
    }

    fun previousPage() {
        val state = current.value
        if (!paginated() || state.loading || state.loadingMore || state.page <= 1) return
        load(reset = false, step = -1)
    }

    fun goToPage(target: Int) {
        val state = current.value
        if (!paginated() || state.loading || state.loadingMore || target < 1 || target == state.page) return
        load(reset = false, targetPage = target)
    }

    fun setSort(sort: SortMode) {
        if (current.value.sort == sort) return
        current.update { it.copy(sort = sort) }
        refresh()
    }

    fun setRankingPeriod(period: RankingPeriod) {
        val state = current.value
        if (state.sort != SortMode.TOP_SCORE || state.rankingPeriod == period) return
        current.update { it.copy(rankingPeriod = period) }
        refresh()
    }

    fun updateFavorite(id: Long, favorited: Boolean) {
        current.update { state ->
            if (state.posts.none { it.id == id }) state
            else state.copy(posts = state.posts.map { if (it.id == id) it.copy(favorited = favorited) else it })
        }
    }

    private fun load(reset: Boolean, step: Int = 1, targetPage: Int? = null) {
        val state = current.value
        if ((queryRequired && !state.hasSearch) || !ready()) return
        val page = when {
            reset -> 1
            targetPage != null -> targetPage
            else -> state.page + step
        }
        val keepContent = reset && state.posts.isNotEmpty()
        val replacePage = paginated()
        val tags = buildSearchTags(state.query, safeOnly(), state.sort, state.rankingPeriod, state.filters)
        val auth = credentials()
        val requestSession = session()
        val limit = pageSize()
        pager.load(
            reset = reset,
            pageSize = limit,
            isCurrent = { requestSession == session() },
            onStart = {
                current.update {
                    if (reset) {
                        if (keepContent) it.copy(loading = true, loadingMore = false, error = null)
                        else it.copy(posts = emptyList(), page = 0, endReached = false, loading = true,
                            loadingMore = false, error = null)
                    } else it.copy(loadingMore = true, error = null)
                }
            },
            fetch = { gateway.search(tags, page, limit, auth) },
            onSuccess = { loaded, endReached, wasReset ->
                current.update {
                    if (replacePage && !wasReset && targetPage == null && step > 0 && loaded.isEmpty()) {
                        it.copy(endReached = true, loadingMore = false)
                    } else {
                        it.copy(
                            posts = if (wasReset || replacePage) loaded else pager.merge(it.posts, loaded),
                            page = page,
                            endReached = endReached,
                            loading = false,
                            loadingMore = false,
                        )
                    }
                }
                onLoaded(loaded)
            },
            onFailure = { error ->
                current.update { it.copy(loading = false, loadingMore = false, error = userMessage(error)) }
            },
        )
    }
}
