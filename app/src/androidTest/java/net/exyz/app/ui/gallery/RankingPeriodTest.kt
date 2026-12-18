package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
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

    private fun assertRankingTransition(layout: GalleryLayoutMode) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
                    DiscoveryFilters(SortMode.TOP_SCORE, period, selectSort = {}, selectPeriod = { next ->
                        period = next
                        loading = next == RankingPeriod.WEEK
                        posts = if (loading) emptyList() else listOf(post(100L + next.ordinal))
                    })
                    PostGrid(
                        posts = posts, saved = emptySet(), states = rememberPostGridScrollStates(),
                        display = display, loading = loading, page = 1, ranked = true, rankingPeriod = period,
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

        val switches = listOf(
            R.string.rank_week to 101L,
            R.string.rank_month to 102L,
            R.string.rank_all_time to 103L,
            R.string.rank_day to 100L,
        )
        for ((label, id) in switches) {
            compose.onNodeWithText(context.getString(label)).performClick()
            compose.mainClock.advanceTimeBy(48)
            if (label == R.string.rank_week) {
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

    private fun post(id: Long) = Post(
        id = id, preview = "", sample = "", original = "", video = "", ext = "png",
        width = 300, height = 300, score = 0, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false,
    )
}
