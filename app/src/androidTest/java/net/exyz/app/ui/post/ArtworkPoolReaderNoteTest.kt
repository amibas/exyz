package net.exyz.app.ui.post

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.NotesCache
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArtworkPoolReaderNoteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun poolLoadsNotesPerPageDismissesCardAndReusesNotesInFullscreen() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val posts = listOf(post(7), post(8))
        cache.pools.load(42L, { ArtworkPool("comic", posts.map(Post::id)) })
        cache.searches.load("id:7,id:8", { posts })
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

        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Note 7").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Note 7").performClick()
        compose.onNodeWithText("page 7").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next page").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Note 8").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("page 7").assertDoesNotExist()
        compose.onNodeWithContentDescription("Note 8").performClick()
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        assertTrue(compose.onAllNodesWithContentDescription("Note 8").fetchSemanticsNodes().isNotEmpty())
        compose.runOnIdle {
            assertEquals(true, showNotes)
            assertEquals(2, loads.get())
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
