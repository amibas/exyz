package net.exyz.app.ui.gallery

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.*
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PostCardBoundsTest {
    @get:Rule val compose = createComposeRule()

    private val post = Post(
        id = 42, preview = "", sample = "", original = "", video = "", ext = "png",
        width = 300, height = 300, score = 42, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false,
    )

    @Test fun squareShortcutsReceiveCenterAndEdgeTouchesWithoutOpeningPost() {
        var placement by mutableStateOf(ActionPlacement.TITLE)
        var fontScale by mutableStateOf(1f)
        var opens = 0
        var bookmarks = 0
        var favorites = 0
        var folders = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, fontScale)) {
                ExyzTheme(cornerScale = 1.5f) {
                    Box(Modifier.width(184.dp)) {
                        PostCard(
                            post, false, null,
                            GalleryDisplaySettings(titleMode = ThumbnailTitleMode.ID,
                                bookmarkPlacement = placement, favoritePlacement = placement),
                            previewSize = null, favoritePending = false, showStats = true, enabled = true,
                            open = { opens++ }, bookmark = { bookmarks++ }, favorite = { favorites++ },
                            chooseBookmarkFolder = { folders++ },
                        )
                    }
                }
            }
        }
        for (scale in listOf(1f, 2f)) for (place in listOf(ActionPlacement.TITLE, ActionPlacement.IMAGE)) {
            compose.runOnIdle { fontScale = scale; placement = place }
            for ((label, expectedBookmark) in listOf("Bookmark on device" to true, "Add to online favorites" to false)) {
                val bounds = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
                assertTrue("$label must be at least 48dp wide", bounds.width >= 72f)
                assertTrue("$label must be at least 48dp high", bounds.height >= 72f)
                val beforeBookmark = bookmarks
                val beforeFavorite = favorites
                for (x in listOf(-23f, 0f, 23f)) for (y in listOf(-23f, 0f, 23f)) {
                    compose.onRoot().performTouchInput {
                        click(Offset(bounds.center.x + x * 1.5f, bounds.center.y + y * 1.5f))
                    }
                }
                compose.runOnIdle {
                    assertEquals(beforeBookmark + if (expectedBookmark) 9 else 0, bookmarks)
                    assertEquals(beforeFavorite + if (expectedBookmark) 0 else 9, favorites)
                    assertEquals(0, opens)
                }
            }
            val bounds = compose.onNodeWithContentDescription("Bookmark on device").fetchSemanticsNode().boundsInRoot
            compose.onRoot().performTouchInput { longClick(bounds.center) }
        }
        compose.runOnIdle { assertEquals(4, folders); assertEquals(0, opens) }
    }

    @Test fun gridArtistSlotSharesShortcutHeightAndKeepsNamesAndScore() {
        var artists by mutableStateOf(emptyList<String>())
        var corner by mutableStateOf(1f)
        var width by mutableStateOf(188.dp)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, 1f)) {
                ExyzTheme(cornerScale = corner) {
                    Box(Modifier.width(width).testTag("card")) {
                        PostCard(post.copy(artists = artists), false, null,
                            GalleryDisplaySettings(titleMode = ThumbnailTitleMode.ID, showArtist = true),
                            DpSize(width, 180.dp), false, true, true, open = {}, bookmark = {}, favorite = {})
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("card")
        val emptyHeight = card.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Expected at least 31dp saved from the 276dp card", emptyHeight <= 245f * 2.625f)
        compose.runOnIdle { artists = listOf("Mira") }
        assertEquals(emptyHeight, card.fetchSemanticsNode().boundsInRoot.height, 0f)
        // The clickable card merges its text into one node with the full card bounds.
        fun textBounds(label: String) = compose.onNodeWithText(label, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val artist = textBounds("Mira")
        val title = textBounds("#42")
        val score = textBounds("42")
        val bookmark = compose.onNodeWithContentDescription("Bookmark on device").fetchSemanticsNode().boundsInRoot
        val layout = "title=$title artist=$artist score=$score bookmark=$bookmark"
        assertTrue("Expected artist below title and both rows left of bookmark. $layout",
            title.bottom <= artist.top && artist.right <= bookmark.left && score.right <= bookmark.left)
        for (cell in listOf(188.dp, 144.dp)) for (scale in listOf(0f, 1f, 1.5f)) {
            compose.runOnIdle { width = cell; corner = scale }

            val bounds = card.fetchSemanticsNode().boundsInRoot
            val target = compose.onNodeWithContentDescription("Add to online favorites").fetchSemanticsNode().boundsInRoot
            val geometry = "width=$cell corner=$scale card=$bounds favorite=$target"
            assertTrue("Expected a 48dp square target. $geometry", target.width >= 126f && target.height >= 126f)
            val radius = 28f * scale * 2.625f
            val dx = (radius - (bounds.right - target.right)).coerceAtLeast(0f)
            val dy = (radius - (bounds.bottom - target.bottom)).coerceAtLeast(0f)
            assertTrue("Clipped target. $geometry radius=$radius dx=$dx dy=$dy", dx * dx + dy * dy <= radius * radius)
        }

        compose.runOnIdle { corner = 1f; artists = emptyList() }
        val compactHeight = card.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Expected compact card under 285dp, got ${compactHeight / 2.625f}dp", compactHeight <= 285f * 2.625f)
        compose.runOnIdle { artists = listOf("Mira") }
        assertEquals(compactHeight, card.fetchSemanticsNode().boundsInRoot.height, 0f)
        val id = textBounds("#42")
        val points = textBounds("42")
        val name = textBounds("Mira")
        val save = compose.onNodeWithContentDescription("Bookmark on device").fetchSemanticsNode().boundsInRoot
        val favorite = compose.onNodeWithContentDescription("Add to online favorites").fetchSemanticsNode().boundsInRoot
        val compactLayout = "id=$id score=$points save=$save favorite=$favorite artist=$name"
        assertTrue(compactLayout, id.right <= points.left && id.top < points.bottom && points.top < id.bottom)
        assertTrue(compactLayout, maxOf(id.bottom, points.bottom) <= save.top && save.bottom <= name.top)
        assertTrue(compactLayout, save.width >= 126f && save.height >= 126f && save.right < favorite.left)
    }

    @Test fun compactGridKeepsLongIdAndSignedScoreOnSeparateRowsWhenNeeded() {
        var score by mutableStateOf(1234)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, 2f)) {
                ExyzTheme {
                    Box(Modifier.width(160.dp).testTag("card")) {
                        PostCard(post.copy(id = 1234567L, score = score), false, null,
                            GalleryDisplaySettings(titleMode = ThumbnailTitleMode.ID),
                            DpSize(160.dp, 140.dp), false, true, true, open = {}, bookmark = {}, favorite = {})
                    }
                }
            }
        }
        fun textBounds(label: String): Rect {
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            // The paragraph can be wider than the text it contains. Check the visible line itself.
            val left = layout.getLineLeft(0)
            val right = layout.getLineRight(0)
            val bottom = layout.getLineBottom(0)
            val details = "$label size=${layout.size} line=[$left, $right] bottom=$bottom"
            assertTrue(details, layout.lineCount == 1 && !layout.isLineEllipsized(0))
            assertEquals(details, label.length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue(details, left >= 0f && right <= layout.size.width && bottom <= layout.size.height)
            return node.fetchSemanticsNode().boundsInRoot
        }
        for (value in listOf(1234, -1234)) {
            compose.runOnIdle { score = value }
            val card = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
            val id = textBounds("#1234567")
            val points = textBounds(value.toString())
            val save = compose.onNodeWithContentDescription("Bookmark on device").fetchSemanticsNode().boundsInRoot
            val bounds = "card=$card id=$id score=$points save=$save"
            assertTrue(bounds, id.bottom <= points.top && points.bottom <= save.top)
            assertTrue(bounds, id.right <= card.right && points.right <= card.right)
            assertEquals(bounds, card.width - 24f, id.width, 0f)
            assertEquals(bounds, id.width - 24f, points.width, 0f)
            assertTrue(bounds, save.width >= 72f && save.height >= 72f)
        }
    }

    @Test fun shortHistoryThumbnailSeparatesRemoveAndImageShortcutTouches() {
        val taps = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, 1f)) {
                ExyzTheme(cornerScale = 1.5f) {
                    Box(Modifier.width(120.dp)) {
                        PostCard(post, false, null,
                            GalleryDisplaySettings(uniformImageHeight = true, imageHeightPercent = 70,
                                bookmarkPlacement = ActionPlacement.IMAGE, favoritePlacement = ActionPlacement.IMAGE),
                            null, false, false, true, open = { taps += "open" }, bookmark = { taps += "save" },
                            favorite = { taps += "favorite" }, onRemoveHistory = { taps += "remove" })
                    }
                }
            }
        }
        for ((label, action) in listOf("Remove history entry for post #42" to "remove",
            "Add to online favorites" to "favorite", "Bookmark on device" to "save")) {
            val bounds = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.width >= 72f && bounds.height >= 72f)
            for (x in listOf(-23f, 0f, 23f)) for (y in listOf(-23f, 0f, 23f)) {
                compose.onRoot().performTouchInput { click(bounds.center + Offset(x * 1.5f, y * 1.5f)) }
            }
            compose.runOnIdle {
                assertEquals(List(9) { action }, taps)
                taps.clear()
            }
        }
    }

    @Test fun narrowCardMenuKeepsFolderEntry() {
        var pending by mutableStateOf(true)
        var favorites = 0
        var folder = 0
        var bookmarks = 0
        var opens = 0
        compose.setContent {
            ExyzTheme {
                Box(Modifier.width(68.dp)) {
                    PostCard(post, false, null, GalleryDisplaySettings(), null, pending, true, true,
                        open = { opens++ }, bookmark = { bookmarks++ }, favorite = { favorites++ }, chooseBookmarkFolder = { folder++ })
                }
            }
        }
        val more = compose.onNodeWithContentDescription("More actions")
        more.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val edge = with(compose.density) { 23.dp.toPx() }
        val offsets = listOf(-edge, 0f, edge)
        for (x in offsets) for (y in offsets) {
            more.performTouchInput { click(center + Offset(x, y)) }
            compose.onNodeWithText("Add to online favorites (saving…)").assertIsNotEnabled()
            compose.onNodeWithText("Choose Bookmark Folder").performClick()
        }
        compose.runOnIdle {
            assertEquals(9, folder)
            assertEquals(0, bookmarks)
            assertEquals(0, favorites)
            assertEquals(0, opens)
            pending = false
        }
        more.performTouchInput { click(center) }
        compose.onNodeWithText("Add to online favorites").performClick()
        compose.runOnIdle { assertEquals(9, folder); assertEquals(1, favorites); assertEquals(0, opens) }
    }

    @Test fun moveTargetUsesItsWholeSquareAndDoesNotOpenPost() {
        var moves = 0
        var opens = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, 2f)) {
                ExyzTheme(cornerScale = 1.5f) {
                    Box(Modifier.width(92.dp)) {
                        PostCard(post, false, null, GalleryDisplaySettings(), null, false, true, true,
                            open = { opens++ }, bookmark = {}, favorite = {}, moveBookmark = { moves++ })
                    }
                }
            }
        }
        val bounds = compose.onNodeWithContentDescription("Move to folder").fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.width >= 72f && bounds.height >= 72f)
        for (x in listOf(-23f, 0f, 23f)) for (y in listOf(-23f, 0f, 23f)) {
            compose.onRoot().performTouchInput {
                click(Offset(bounds.center.x + x * 1.5f, bounds.center.y + y * 1.5f))
            }
        }
        compose.runOnIdle { assertEquals(9, moves); assertEquals(0, opens) }
    }

    @Test fun hiddenActionsStayHiddenOnNarrowCard() {
        compose.setContent {
            ExyzTheme {
                Box(Modifier.width(68.dp)) {
                    PostCard(post, false, null,
                        GalleryDisplaySettings(bookmarkPlacement = ActionPlacement.HIDDEN,
                            favoritePlacement = ActionPlacement.HIDDEN),
                        null, false, true, true, open = {}, bookmark = {}, favorite = {})
                }
            }
        }
        compose.onNodeWithContentDescription("More actions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Bookmark on device").assertDoesNotExist()
        compose.onNodeWithContentDescription("Add to online favorites").assertDoesNotExist()
    }

    @Test fun adjacentNarrowCardsOpenOnlyTheTouchedPost() {
        val opened = mutableListOf<Long>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, 2f)) {
                ExyzTheme(cornerScale = 1.5f) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (id in listOf(101L, 102L)) Box(Modifier.width(68.dp)) {
                            PostCard(post.copy(id = id), false, null,
                                GalleryDisplaySettings(titleMode = ThumbnailTitleMode.ID,
                                    bookmarkPlacement = ActionPlacement.HIDDEN,
                                    favoritePlacement = ActionPlacement.HIDDEN),
                                null, false, false, true, open = { opened += id }, bookmark = {}, favorite = {})
                        }
                    }
                }
            }
        }
        for (id in listOf(101L, 102L)) {
            val card = compose.onNodeWithText("#$id")
            card.performTouchInput { click(center + Offset(if (id == 101L) 34f else -34f, 0f)) }
        }
        compose.runOnIdle { assertEquals(listOf(101L, 102L), opened) }
    }

    @Test fun fixedColumnsAdaptWithoutLosingTheBrowsingPosition() {
        val posts = List(160) { post.copy(id = 101L + it, height = 180 + it % 4 * 100) }
        var width by mutableStateOf(411)
        var scale by mutableStateOf(1f)
        var mode by mutableStateOf(GalleryLayoutMode.GRID)
        var columns by mutableStateOf(2)
        lateinit var states: PostGridScrollStates
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, scale)) {
                ExyzTheme {
                    states = rememberPostGridScrollStates()
                    Box(Modifier.requiredSize(width.dp, 640.dp)) {
                        PostGrid(
                            posts, emptySet(), states, GalleryDisplaySettings(layoutMode = mode, columns = columns),
                            loading = false, page = 1, ranked = false, hasMore = false, error = null,
                            empty = R.string.filtered_page, more = {}, previousPage = null, pageChanging = false,
                            refresh = null, open = {}, bookmark = {}, pendingFavorites = emptySet(),
                            showStats = true, filtered = false, favorite = {},
                        )
                    }
                }
            }
        }
        fun measure(): Int = compose.runOnIdle {
            val positions = if (mode == GalleryLayoutMode.GRID) with(states.grid.layoutInfo) {
                visibleItemsInfo.filter { it.offset.y >= viewportStartOffset && it.offset.y + it.size.height <= viewportEndOffset }
                    .map { it.index to it.offset }
            } else with(states.masonry.layoutInfo) {
                visibleItemsInfo.filter { it.offset.y >= viewportStartOffset && it.offset.y + it.size.height <= viewportEndOffset }
                    .map { it.index to it.offset }
            }
            val rows = positions.groupBy { it.second.y }.values.count { it.size == columns }
            Log.i("CardCapacity", "$mode $width $scale $columns rows=$rows items=${positions.size} $positions")
            positions.distinctBy { it.second.x }.size
        }
        for (layout in listOf(GalleryLayoutMode.GRID, GalleryLayoutMode.MASONRY)) {
            for (font in listOf(1f, 2f)) for (window in listOf(411, 320)) {
                compose.runOnIdle { mode = layout; scale = font; width = window; columns = 2 }
                assertEquals(2, measure())
            }
        }
        for (layout in listOf(GalleryLayoutMode.GRID, GalleryLayoutMode.MASONRY)) {
            compose.runOnIdle { mode = layout; columns = 8; width = 640 }
            assertEquals(8, measure())
            compose.runOnIdle { states.restorePosition(layout, 32, 17) }
            for (window in listOf(320, 411, 640)) {
                compose.runOnIdle { width = window }
                assertEquals(if (window == 320) 4 else if (window == 411) 5 else 8, measure())
                compose.runOnIdle {
                    val visible = if (layout == GalleryLayoutMode.GRID) states.grid.layoutInfo.visibleItemsInfo.map { it.index }
                    else states.masonry.layoutInfo.visibleItemsInfo.map { it.index }
                    assertTrue("Anchor missing from $visible", 32 in visible)
                    assertEquals(8, columns)
                }
            }
        }
    }
}
