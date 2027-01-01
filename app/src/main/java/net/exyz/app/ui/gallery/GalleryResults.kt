package net.exyz.app.ui.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.state.FavoritesUiState
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.PopularState
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.PostBrowsingSequences
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.state.visibleList
import net.exyz.app.ui.search.FavoriteSearch

@Composable
internal fun PostGridScrollStates.FollowPage(page: Int, display: GalleryDisplaySettings, refreshed: Boolean) {
    LaunchedEffect(page) {
        if (page == 0) reset()
        else if (display.paginated && !refreshed) animateScrollToTop(display.layoutMode)
    }
}

/** Each list defines its own paging, refresh and empty-state behavior. */
internal sealed class GalleryResults {
    abstract val grid: PostGridScrollStates
    protected abstract fun contains(id: Long): Boolean
    protected abstract val source: PostDetailSource

    fun opening(selected: Post, sequences: PostBrowsingSequences, epoch: Long): PostOpening? {
        if (posts.none { it.id == selected.id } || !contains(selected.id)) return null
        val post = sequences.permitted(selected) ?: return null
        val sequence = if (source == PostDetailSource.SEARCH) sequences.search(posts, epoch) else null
        return PostOpening(post, source, sequenceId = sequence)
    }
    abstract fun favorite(post: Post)
    @Composable abstract fun Filters()

    @Composable
    fun Content(
        display: GalleryDisplaySettings,
        saved: Set<Long>,
        pendingFavorites: Set<Long>,
        showStats: Boolean,
        open: (Post) -> Unit,
        bookmark: (Post) -> Unit,
        chooseFolder: (Post) -> Unit,
        login: (() -> Unit)?,
        reserveBottomBar: Boolean,
        bottomBarHeight: Dp,
        showBottomBar: Boolean,
        restoringSearch: Boolean,
        focus: GalleryChrome?,
    ) {
        PostGrid(
            posts = posts, saved = saved, states = grid, display = display,
            focus = focus,
            loading = loading, page = page, ranked = ranked, discoverySort = discoverySort,
            rankingPeriod = rankingPeriod, hasMore = hasMore, error = error, refreshError = refreshError,
            empty = empty, more = ::more, previousPage = previousPage, goToPage = goToPage,
            pageChanging = pageChanging, deferLoadMore = restoringSearch && page == 1,
            refresh = refresh, open = open, bookmark = bookmark, chooseBookmarkFolder = chooseFolder,
            pendingFavorites = pendingFavorites, showStats = showStats, filtered = filtered,
            favorite = { if (login == null) favorite(it) else login() },
            toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
            reserveBottomBar = reserveBottomBar, bottomBarHeight = bottomBarHeight,
        )
    }
    abstract val posts: List<Post>
    abstract val loading: Boolean
    abstract val page: Int
    abstract val ranked: Boolean
    open val discoverySort: SortMode? = null
    open val rankingPeriod: RankingPeriod? = null
    abstract val hasMore: Boolean
    abstract val error: Int?
    abstract val refreshError: Boolean
    abstract val empty: Int
    abstract val pageChanging: Boolean
    abstract val filtered: Boolean
    abstract fun more()
    open val previousPage: (() -> Unit)? = null
    open val goToPage: ((Int) -> Unit)? = null
    abstract val refresh: () -> Unit
}

internal class FeedResults(
    private val model: FeedViewModel,
    private val state: GalleryUiState,
    display: GalleryDisplaySettings,
    private val search: Boolean,
    override val grid: PostGridScrollStates,
) : GalleryResults() {
    override fun contains(id: Long) = model.contains(id)
    override val source = if (search) PostDetailSource.SEARCH else PostDetailSource.BROWSE
    override fun favorite(post: Post) = model.toggleFavorite(post)
    @Composable override fun Filters() {
        if (search) return
        DiscoveryFilters(
            state.sort, state.rankingPeriod,
            selectSort = { sort ->
                if (sort != state.sort) {
                    grid.reset()
                    model.setSort(sort)
                }
            },
            selectPeriod = { period ->
                if (period != state.rankingPeriod) {
                    grid.reset()
                    model.setRankingPeriod(period)
                }
            },
        )
    }
    override val posts = if (state.sessionEpoch == model.siteSession.epoch.get()) {
        model.siteSession.visibleList(state.posts)
    } else emptyList()
    override val loading = state.loading
    override val page = state.page
    override val ranked = !search && state.sort == SortMode.TOP_SCORE
    override val discoverySort = state.sort.takeUnless { search }
    override val rankingPeriod = state.rankingPeriod.takeIf { ranked }
    override val hasMore = !state.endReached
    override val error = state.error
    override val refreshError = state.refreshFailed
    override val empty = if (search) R.string.empty_search else R.string.empty_discovery
    override val pageChanging = state.loadingMore
    override val filtered = posts.size < state.posts.size || (posts.isEmpty() && state.page > 0 && !state.endReached)
    override fun more() = model.loadMore()
    override val previousPage: (() -> Unit)? = if (display.paginated) model::previousPage else null
    override val goToPage: ((Int) -> Unit)? = if (display.paginated) model::goToPage else null
    override val refresh = model::requestRefresh
}

internal class PopularResults(
    private val model: PopularViewModel,
    private val state: PopularState,
    override val grid: PostGridScrollStates,
) : GalleryResults() {
    override fun contains(id: Long) = model.contains(id)
    override val source = PostDetailSource.POPULAR
    override fun favorite(post: Post) = model.toggleFavorite(post)
    @Composable override fun Filters() = PopularCalendar(state.period, model::load)
    override val posts = model.siteSession.visibleList(state.posts)
    override val loading = state.needsLoad || state.loading
    override val page = 0
    override val ranked = true
    override val hasMore = false
    override val error = state.error
    override val refreshError = state.error != null
    override val empty = R.string.popular_empty
    override val pageChanging = false
    override val filtered = posts.size < state.posts.size
    override fun more() = model.refresh()
    override val refresh = model::refresh
}

internal class FavoriteResults(
    private val model: FavoritesViewModel,
    private val state: FavoritesUiState,
    display: GalleryDisplaySettings,
    override val grid: PostGridScrollStates,
) : GalleryResults() {
    override fun contains(id: Long) = model.contains(id)
    override val source = PostDetailSource.FAVORITES
    override fun favorite(post: Post) = model.toggleFavorite(post)
    @Composable override fun Filters() {
        val session = model.siteSession
        if (session.isFilterPolicyReady()) FavoriteSearch(session.site, session.isEffectiveSafe(), state.filter, model::setFilter)
    }
    override val posts = model.siteSession.visibleList(state.posts)
    override val loading = state.loading
    override val page = state.page
    override val ranked = false
    override val hasMore = !state.endReached
    override val error = state.error
    override val refreshError = state.refreshFailed
    override val empty = R.string.empty_favorites
    override val pageChanging = state.loadingMore
    override val filtered = posts.size < state.posts.size || (posts.isEmpty() && state.page > 0 && !state.endReached)
    override fun more() = model.loadMore()
    override val previousPage: (() -> Unit)? = if (display.paginated) model::previousPage else null
    override val goToPage: ((Int) -> Unit)? = if (display.paginated) model::goToPage else null
    override val refresh = model::refresh
}
