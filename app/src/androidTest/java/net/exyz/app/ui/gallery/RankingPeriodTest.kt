package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
import net.exyz.app.state.FavoriteFilter
import net.exyz.app.state.FavoritesUiState
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RankingPeriodTest {
    @get:Rule val compose = createComposeRule()

    @Test fun masonryCardsWaitForTheNewRanking() = assertRankingTransition(GalleryLayoutMode.MASONRY)

    @Test fun gridCardsWaitForTheNewRanking() = assertRankingTransition(GalleryLayoutMode.GRID)

    @Test fun listRowsWaitForTheNewRanking() = assertRankingTransition(GalleryLayoutMode.LIST)

    @Test fun changingDiscoverySortAnimatesResultsBeforeCardsRespond() = assertDiscoveryTransition(
        GalleryLayoutMode.GRID,
        initialSort = SortMode.NEWEST,
        switches = listOf(R.string.hot to 101L, R.string.ranking to 102L, R.string.most_saved to 103L, R.string.newest to 100L),
    )

    private fun assertRankingTransition(layout: GalleryLayoutMode) = assertDiscoveryTransition(
        layout,
        initialSort = SortMode.TOP_SCORE,
        switches = listOf(R.string.rank_week to 101L, R.string.rank_month to 102L, R.string.rank_all_time to 103L, R.string.rank_day to 100L),
    )

    private fun assertDiscoveryTransition(
        layout: GalleryLayoutMode,
        initialSort: SortMode,
        switches: List<Pair<Int, Long>>,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var sort by mutableStateOf(initialSort)
        var period by mutableStateOf(RankingPeriod.DAY)
        var posts by mutableStateOf(listOf(post(100L)))
        var loading by mutableStateOf(false)
        var opened: Long? = null
        val display = GalleryDisplaySettings(
            layoutMode = layout,
            columns = 2,
            bookmarkPlacement = ActionPlacement.HIDDEN,
            favoritePlacement = ActionPlacement.HIDDEN,
        )
        compose.setContent {
            ExyzTheme {
                Column {
                    DiscoveryFilters(sort, period,
                        selectSort = { next ->
                            sort = next
                            loading = next == SortMode.HOT
                            posts = if (loading) emptyList() else listOf(post(100L + next.ordinal))
                        },
                        selectPeriod = { next ->
                            period = next
                            loading = next == RankingPeriod.WEEK
                            posts = if (loading) emptyList() else listOf(post(100L + next.ordinal))
                        },
                    )
                    PostGrid(
                        posts = posts, saved = emptySet(), states = rememberPostGridScrollStates(),
                        display = display, loading = loading, page = 1, ranked = sort == SortMode.TOP_SCORE,
                        discoverySort = sort, rankingPeriod = period.takeIf { sort == SortMode.TOP_SCORE },
                        hasMore = false, error = null, empty = R.string.empty_discovery,
                        more = {}, previousPage = null, pageChanging = false, refresh = null,
                        open = { opened = it.id }, bookmark = {}, pendingFavorites = emptySet(),
                        showStats = false, filtered = false, favorite = {},
                    )
                }
            }
        }
        compose.onNodeWithText("#100").assertIsEnabled()
        compose.mainClock.autoAdvance = false

        for ((label, id) in switches) {
            compose.onNodeWithText(context.getString(label)).performClick()
            compose.mainClock.advanceTimeBy(48)
            if (loading) {
                compose.onNodeWithText("#100").assertDoesNotExist()
                compose.runOnIdle {
                    posts = listOf(post(id))
                    loading = false
                }
                compose.mainClock.advanceTimeBy(48)
            }
            val card = compose.onNodeWithText("#$id")
            card.assertIsNotEnabled().performTouchInput { click() }
            compose.runOnIdle { assertEquals(null, opened) }

            compose.mainClock.advanceTimeBy(250)
            card.assertIsEnabled().performClick()
            compose.runOnIdle {
                assertEquals(id, opened)
                opened = null
            }
        }
    }

    @Test fun shortLoadsSkipTheIndicatorAndLongLoadsExposeOneStatus() {
        val description = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.loading_art)
        var loading by mutableStateOf(false)
        var posts by mutableStateOf(emptyList<Post>())
        compose.setContent {
            ExyzTheme {
                PostGrid(
                    posts = posts, saved = emptySet(), states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(), loading = loading, page = 1, ranked = false,
                    hasMore = false, error = null, empty = R.string.empty_search,
                    more = {}, previousPage = null, pageChanging = false, refresh = {},
                    open = {}, bookmark = {}, pendingFavorites = emptySet(), showStats = false,
                    filtered = false, favorite = {},
                )
            }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { loading = true }
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithContentDescription(description).assertDoesNotExist()
        compose.runOnIdle { loading = false; posts = listOf(post(1)) }
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithContentDescription(description).assertDoesNotExist()
        compose.runOnIdle { loading = true }
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithContentDescription(description).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithContentDescription(description).assertIsDisplayed()
        compose.onNodeWithText("#1").assertIsDisplayed()
        compose.runOnIdle { loading = false }
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithContentDescription(description).assertDoesNotExist()
        compose.runOnIdle { loading = true; posts = emptyList() }
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithContentDescription(description).assertIsDisplayed()
    }

    @Test fun refreshKeepsVisiblePostAndFallsBackWhenItDisappears() = checkRefresh(false)

    @Test fun favoritesKeepAnchorUntilNavigationOrFilterChange() = checkRefresh(true)

    private fun checkRefresh(favorites: Boolean) {
        var filter by mutableStateOf(FavoriteFilter())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val display = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST, paginated = true)
        var posts by mutableStateOf((1L..40L).map(::post))
        var loading by mutableStateOf(false)
        var error by mutableStateOf<Int?>(null)
        var page by mutableStateOf(2)
        var refreshed by mutableStateOf(false)
        lateinit var grid: PostGridScrollStates
        compose.setContent {
            ExyzTheme {
                grid = rememberPostGridScrollStates()
                if (favorites) grid.FollowFavorites(
                    FavoritesUiState(posts = posts, page = page, loading = loading, error = error,
                        refreshFailed = error != null, refreshed = refreshed, filter = filter), display,
                ) else grid.FollowPage(page, display, refreshed)
                PostGrid(
                    posts = posts, saved = emptySet(), states = grid, display = display,
                    loading = loading, page = page, ranked = false, hasMore = true,
                    error = error, refreshError = error != null, empty = R.string.empty_discovery,
                    more = { page++ }, previousPage = {}, pageChanging = false,
                    refresh = { loading = true }, open = {}, bookmark = {}, pendingFavorites = emptySet(),
                    showStats = false, filtered = false, favorite = {},
                )
            }
        }
        compose.runOnIdle { grid.list.requestScrollToItem(15, 12) }
        val anchor = compose.onNodeWithText("#16")
        val top = anchor.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.refresh)).performClick()
        anchor.assertIsDisplayed()
        compose.runOnIdle { loading = false; error = R.string.network_error }
        anchor.assertIsDisplayed()
        compose.runOnIdle { error = null; loading = true }
        compose.runOnIdle {
            posts = listOf(post(100)) + posts
            page = 1
            refreshed = true
            loading = false
        }
        assertEquals(top, anchor.fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { loading = true }
        compose.runOnIdle { posts = (41L..50L).map(::post); loading = false }
        anchor.assertDoesNotExist()
        compose.onNodeWithText("#50").assertIsDisplayed()
        compose.runOnIdle { refreshed = false; page++ }
        compose.onNodeWithText("#41").assertIsDisplayed()
        if (favorites) {
            compose.runOnIdle { posts = (41L..80L).map(::post) }
            compose.runOnIdle { grid.list.requestScrollToItem(15) }
            compose.onNodeWithText("#56").assertIsDisplayed()
            compose.runOnIdle { filter = FavoriteFilter(query = "fox") }
            compose.onNodeWithText("#41").assertIsDisplayed()
        }
    }

    private fun post(id: Long) = Post(
        id = id, preview = "", sample = "", original = "", video = "", ext = "png",
        width = 300, height = 300, score = 0, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false,
    )
}
