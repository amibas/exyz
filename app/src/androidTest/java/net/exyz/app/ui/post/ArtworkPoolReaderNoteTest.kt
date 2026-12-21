package net.exyz.app.ui.post

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.NotesCache
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArtworkPoolReaderNoteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun poolLoadsNotesPerPageDismissesCardTogglesAndReusesNotesInFullscreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val posts = listOf(post(7), post(8))
        cache.pools.load(42L, { ArtworkPool("comic", posts.map(Post::id)) })
        cache.searches.load("id:7,8", { posts })
        val loads = AtomicInteger(0)
        var showNotes by mutableStateOf(true)

        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", posts.map(Post::id)) },
                loadRelated = { posts },
                loadNotes = { post ->
                    loads.incrementAndGet()
                    listOf(Note(post.id, post.id, 20, 20, 80, 80, true, "page ${post.id}"))
                },
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
            )
        }

        val note7 = context.getString(R.string.note_item, 7)
        val note8 = context.getString(R.string.note_item, 8)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note7).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(1, loads.get()) }
        compose.onNodeWithContentDescription(note7).performClick()
        compose.onNodeWithText("page 7").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.hide_notes)).performClick()
        compose.onNodeWithText("page 7").assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, showNotes) }
        compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
        compose.runOnIdle { assertEquals(true, showNotes) }

        compose.onNodeWithContentDescription(note7).performClick()
        compose.onNodeWithText("page 7").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note8).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("page 7").assertDoesNotExist()
        compose.onNodeWithContentDescription(note8).performClick()
        compose.onNodeWithText("page 8").assertIsDisplayed()

        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.onNodeWithText("page 8").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.onNodeWithContentDescription(context.getString(R.string.close)).assertIsDisplayed()
        compose.onNodeWithContentDescription(note8).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(true, showNotes)
            assertEquals(2, loads.get())
        }
    }

    @Test
    fun settledEligiblePagesReportFullIndexAndFinalCompletion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val posts = listOf(post(7), post(8), post(9))
        val settlements = mutableListOf<List<Any>>()

        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", posts.map(Post::id)) },
                loadRelated = { listOf(post(7), post(9)) },
                loadNotes = { emptyList() },
                showNotes = false,
                onToggleShowNotes = {},
                onPageSettled = { postId, pageIndex, totalPosts, completed ->
                    settlements += listOf(postId, pageIndex, totalPosts, completed)
                },
                close = {},
            )
        }

        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(7L, 0, 2, false), settlements.last()) }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.artwork_page_number, 2, 3))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) { settlements.any { it == listOf(9L, 2, 2, true) } }
        compose.runOnIdle {
            assertEquals(listOf(7L, 0, 2, false), settlements.first())
            assertEquals(listOf(9L, 2, 2, true), settlements.last())
        }
    }

    private fun post(id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
        video = "",
        ext = "png",
        width = 400,
        height = 400,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
        hasNotes = true,
    )
}
