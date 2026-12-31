package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppendRetryTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun narrowGridRetainsRetryFocus() = retry(GalleryLayoutMode.GRID, narrow = true)
    @Test fun masonryRetainsRetryFocus() = retry(GalleryLayoutMode.MASONRY, narrow = false)
    @Test fun narrowListRetainsRetryFocus() = retry(GalleryLayoutMode.LIST, narrow = true)

    @Test fun backgroundFailureKeepsTheReadingPositionAndDoesNotRestartWhenRevisited() {
        lateinit var scroll: PostGridScrollStates
        var waiting by mutableStateOf(false)
        var error by mutableStateOf<Int?>(null)
        var requests = 0
        val posts = List(30) { index -> post(100L + index) }
        compose.setContent {
            ExyzTheme {
                scroll = rememberPostGridScrollStates()
                PostGrid(
                    posts = posts, saved = emptySet(), states = scroll,
                    display = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST),
                    loading = false, page = 1, ranked = false, hasMore = true,
                    error = error, empty = R.string.empty_discovery,
                    more = { requests++; waiting = true }, previousPage = null,
                    pageChanging = waiting, refresh = {}, open = {}, bookmark = {},
                    pendingFavorites = emptySet(), showStats = false, filtered = false, favorite = {},
                    reserveBottomBar = true, bottomBarHeight = 80.dp, toolbarBottomPadding = 96.dp,
                )
            }
        }
        compose.runOnIdle { scroll.list.requestScrollToItem(posts.size) }
        compose.onNodeWithText(context.getString(R.string.append_loading)).assertIsDisplayed()
        compose.runOnIdle { scroll.list.requestScrollToItem(8, 11) }
        compose.runOnIdle {
            assertEquals(1, requests)
            waiting = false
            error = R.string.network_error
        }
        compose.runOnIdle {
            assertEquals(8 to 11, scroll.position(GalleryLayoutMode.LIST))
            scroll.list.requestScrollToItem(posts.size)
        }
        val reason = compose.onNodeWithText(context.getString(R.string.append_network)).assertIsDisplayed()
        val menu = compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).assertIsDisplayed()
        check(!menu.fetchSemanticsNode().boundsInRoot.overlaps(reason.fetchSemanticsNode().boundsInRoot))
        compose.runOnIdle { assertEquals(1, requests) }
    }

    private fun post(id: Long) = Post(
        id = id, preview = "", sample = "", original = "", video = "", ext = "png",
        width = 300, height = 300, score = 0, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false,
    )

    private fun retry(layout: GalleryLayoutMode, narrow: Boolean) {
        var requests = 0
        var error by mutableStateOf<Int?>(null)
        var waiting by mutableStateOf(false)
        var complete by mutableStateOf(false)
        val post = post(100L)
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(input) { input.requestInputMode(InputMode.Keyboard) }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (narrow) 2f else 1f)) {
                ExyzTheme {
                    Box(Modifier.width(if (narrow) 320.dp else 411.dp)) {
                        PostGrid(
                            posts = if (complete) listOf(post, post.copy(id = 101L)) else listOf(post),
                            saved = emptySet(), states = rememberPostGridScrollStates(),
                            display = GalleryDisplaySettings(layoutMode = layout, columns = 2),
                            loading = false, page = if (complete) 2 else 1, ranked = false,
                            hasMore = !complete, error = error, empty = R.string.empty_discovery,
                            more = { requests++; waiting = true; error = null },
                            previousPage = null, pageChanging = waiting, refresh = {},
                            open = {}, bookmark = {}, pendingFavorites = emptySet(),
                            showStats = false, filtered = false, favorite = {},
                            reserveBottomBar = narrow, bottomBarHeight = 80.dp,
                        )
                    }
                }
            }
        }
        val retry = compose.onNodeWithText(context.getString(R.string.retry))
        val live = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        compose.runOnIdle {
            assertEquals(1, requests)
            waiting = false
            error = R.string.denied
        }
        val reason = compose.onNodeWithText(context.getString(R.string.append_denied))
        reason.assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        retry.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        val bounds = retry.fetchSemanticsNode().boundsInRoot
        retry.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.mainClock.autoAdvance = false
        retry.performKeyInput { pressKey(Key.Enter) }
        compose.mainClock.advanceTimeBy(48)
        val busy = compose.onNodeWithContentDescription(context.getString(R.string.retry))
        busy.assertIsFocused().assertIsNotEnabled().performKeyInput { pressKey(Key.Enter) }
        compose.onAllNodes(live).assertCountEquals(1)
        assertEquals(bounds, busy.fetchSemanticsNode().boundsInRoot)
        compose.mainClock.advanceTimeBy(300)
        busy.assertIsFocused().assertIsNotEnabled()
        assertEquals(bounds, busy.fetchSemanticsNode().boundsInRoot)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            assertEquals(2, requests)
            waiting = false
            error = R.string.limited
        }
        retry.assertIsFocused().assertIsEnabled()
        compose.onNodeWithText(context.getString(R.string.append_limited)).assertIsDisplayed()
        assertEquals(bounds, retry.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(2, requests) }
        retry.performClick()
        compose.runOnIdle {
            assertEquals(3, requests)
            complete = true
            waiting = false
        }
        retry.assertDoesNotExist()
        compose.onNodeWithText("#100").assertIsDisplayed()
        compose.onNodeWithText("#101").assertIsDisplayed()
        compose.onAllNodes(live).assertCountEquals(0)
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.onAllNodes(isFocused()).assertCountEquals(1)
    }
}
