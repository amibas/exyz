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
    private val session: () -> Long,
    private val safeOnly: () -> Boolean,
    private val ready: () -> Boolean,
    private val onLoaded: (List<Post>) -> Unit,
    private val queryRequired: Boolean,
) {
    private val pager = Paginator<Post>(scope, 40) { it.id }
    private val current = MutableStateFlow(GalleryUiState())
    val state = current.asStateFlow()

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

    private fun load(reset: Boolean) {
        val state = current.value
        if ((queryRequired && !state.hasSearch) || !ready()) return
        val page = if (reset) 1 else state.page + 1
        val tags = buildSearchTags(state.query, safeOnly(), state.sort, state.rankingPeriod, state.filters)
        val auth = credentials()
        val requestSession = session()
        pager.load(
            reset = reset,
            isCurrent = { requestSession == session() },
            onStart = {
                current.update {
                    if (reset) it.copy(posts = emptyList(), page = 0, endReached = false, loading = true,
                        loadingMore = false, error = null)
                    else it.copy(loadingMore = true, error = null)
                }
            },
            fetch = { gateway.search(tags, page, auth) },
            onSuccess = { loaded, endReached, wasReset ->
                current.update {
                    it.copy(
                        posts = if (wasReset) loaded else pager.merge(it.posts, loaded),
                        page = page,
                        endReached = endReached,
                        loading = false,
                        loadingMore = false,
                    )
                }
                onLoaded(loaded)
            },
            onFailure = { error ->
                current.update { it.copy(loading = false, loadingMore = false, error = userMessage(error)) }
            },
        )
    }
}
