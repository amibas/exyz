package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.exyz.app.data.BridgeException
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.Page
import net.exyz.app.model.Post
import net.exyz.app.model.filterBySafety
import net.exyz.app.model.Site

internal class GalleryFeed(
    scope: CoroutineScope,
    private val gateway: GalleryGateway,
    private val site: Site,
    private val credentials: () -> Credentials,
    private val pageSize: () -> Int,
    private val paginated: () -> Boolean,
    private val session: () -> Long,
    private val safeOnly: () -> Boolean,
    private val ready: () -> Boolean,
    private val cacheVersion: () -> Long,
    private val onLoaded: (Long, Long, List<Post>) -> Unit,
    private val queryRequired: Boolean,
) {
    private val pager = Paginator<Post>(scope) { it.id }
    private var restoredPage = 1
    private val current = MutableStateFlow(GalleryUiState())
    val state = current.asStateFlow()

    fun snapshot(): GalleryUiState = current.value

    fun restore(state: GalleryUiState) {
        pager.invalidate()
        current.value = state.copy(loading = false, loadingMore = false)
    }

    fun setQuery(query: String, filters: Map<String, String>, sort: SortMode, rankingPeriod: RankingPeriod, restoredPage: Int = 1) {
        pager.invalidate()
        this.restoredPage = restoredPage
        current.value = GalleryUiState(query = query, filters = filters, sort = sort, rankingPeriod = rankingPeriod)
    }

    fun resetResults() {
        val state = current.value
        setQuery(state.query, state.filters, state.sort, state.rankingPeriod)
    }

    fun cancelInFlight() {
        pager.invalidate()
        current.update {
            if (it.loading || it.loadingMore) it.copy(loading = false, loadingMore = false) else it
        }
    }

    fun retainSafe() {
        current.update { state ->
            val filtered = state.posts.filterBySafety(safeOnly = true)
            if (filtered.size == state.posts.size) state else state.copy(posts = filtered)
        }
    }

    fun refresh(keepPage: Boolean = false) = load(reset = true, keepPage = keepPage)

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
        val state = current.value
        if (state.sort == sort) return
        reloadWithSort(sort, state.rankingPeriod)
    }

    fun setRankingPeriod(period: RankingPeriod) {
        val state = current.value
        if (state.sort != SortMode.TOP_SCORE || state.rankingPeriod == period) return
        reloadWithSort(state.sort, period)
    }

    private fun reloadWithSort(sort: SortMode, period: RankingPeriod) {
        val state = current.value
        setQuery(state.query, state.filters, sort, period)
        refresh()
    }

    fun updateFavorite(id: Long, favorited: Boolean) {
        current.update { state ->
            if (state.posts.none { it.id == id }) state
            else state.copy(posts = state.posts.map { if (it.id == id) it.copy(favorited = favorited) else it })
        }
    }

    private fun load(reset: Boolean, step: Int = 1, targetPage: Int? = null, keepPage: Boolean = false) {
        val state = current.value
        if ((queryRequired && !state.hasSearch) || !ready()) return
        val requestSession = session()
        if (!reset && state.sessionEpoch != requestSession) return
        val version = cacheVersion()
        val replacePage = paginated()
        var page = when {
            reset && keepPage && replacePage && state.sessionEpoch == requestSession && state.page > 0 -> state.page
            reset -> if (replacePage) restoredPage else 1
            targetPage != null -> targetPage
            else -> state.page + step
        }
        val keepContent = reset && state.sessionEpoch == requestSession && state.posts.isNotEmpty()
        val safe = safeOnly()
        val tags = buildSearchTags(state.query, safe, state.sort, state.rankingPeriod, state.filters, site)
        val auth = credentials()
        val limit = pageSize()
        pager.load(
            reset = reset,
            pageSize = limit,
            isCurrent = { requestSession == session() },
            onStart = {
                current.update {
                    if (reset) {
                        if (keepContent) {
                            val kept = it.posts.filterBySafety(safe)
                            it.copy(posts = kept, loading = true, loadingMore = false, error = null, refreshFailed = false)
                        } else {
                            it.copy(
                                posts = emptyList(), page = 0, endReached = false, loading = true,
                                loadingMore = false, error = null, refreshFailed = false,
                            )
                        }
                    } else it.copy(loadingMore = true, error = null, refreshFailed = false)
                }
            },
            fetch = {
                suspend fun request(): List<Post> {
                    if (requestSession != session() || !ready()) throw CancellationException()
                    return gateway.search(tags, page, limit, auth) { requestSession == session() }
                }
                if (reset && state.page == 0 && page > 1) {
                    // Only a missing raw page warrants fallback. Filtering and network failures do not.
                    val rows = try {
                        request()
                    } catch (_: BridgeException.NotFound) {
                        emptyList()
                    } catch (_: BridgeException.PageLimit) {
                        emptyList()
                    }
                    if (rows.isNotEmpty()) Page(rows) else {
                        page = 1
                        Page(request())
                    }
                } else Page(request())
            },
            onSuccess = { loaded, endReached, wasReset ->
                restoredPage = 1
                val visible = loaded.items.filterBySafety(safe)
                current.update {
                    if (replacePage && !wasReset && targetPage == null && step > 0 && loaded.rawCount == 0) {
                        it.copy(endReached = true, loadingMore = false, refreshFailed = false)
                    } else {
                        it.copy(
                            posts = if (wasReset || replacePage) visible else pager.merge(it.posts, visible),
                            sessionEpoch = requestSession,
                            refreshed = wasReset && keepContent,
                            page = page,
                            endReached = endReached,
                            loading = false,
                            loadingMore = false,
                            refreshFailed = false,
                        )
                    }
                }
                onLoaded(requestSession, version, visible)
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
