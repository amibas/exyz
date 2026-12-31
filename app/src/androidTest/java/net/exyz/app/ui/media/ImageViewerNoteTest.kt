package net.exyz.app.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class ImageViewerNoteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun fullscreenNoteTapShowsCardAndOutsideTapDismissesIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val note = Note(1, 7, 100, 100, 120, 120, true, "Translation")
        compose.setContent {
            ImageViewer(
                post = post(),
                notes = listOf(note),
                close = {},
            )
        }

        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).performClick()
        compose.onNodeWithText("Translation").assertIsDisplayed()
        compose.onRoot().performTouchInput { click(Offset(right - 16f, centerY)) }
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        compose.onNodeWithText("Translation").assertDoesNotExist()
    }

    @Test
    fun hidingNotesDismissesCardAndPersistsVisibility() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val note = Note(1, 7, 100, 100, 120, 120, true, "Translation")
        var showNotes by mutableStateOf(true)
        var viewing by mutableStateOf(true)
        compose.setContent {
            ImageViewer(
                post = post(),
                notes = listOf(note),
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = { viewing = false },
            )
        }

        val target = compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1))
        target.performClick()
        compose.onNodeWithText("Translation").assertIsDisplayed()
        val viewer = compose.onNodeWithContentDescription(context.getString(R.string.close_image_viewer))
        viewer.assertHasClickAction()
        compose.onNodeWithText(context.getString(R.string.close_note)).performClick()
        compose.onNodeWithText("Translation").assertDoesNotExist()
        compose.runOnIdle { check(viewing) }
        target.performClick()
        compose.onNodeWithText(context.getString(R.string.hide_notes)).performClick()
        compose.onNodeWithText("Translation").assertDoesNotExist()
        compose.runOnIdle { assertFalse(showNotes) }
        compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
        target.assertExists()
        viewer.performClick()
        compose.runOnIdle { assertFalse(viewing) }
    }

    @Test
    fun postsWithoutNotesExposeNoFullscreenNoteControls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            ImageViewer(
                post = post().copy(hasNotes = false),
                notes = listOf(Note(1, 7, 100, 100, 120, 120, true, "Ignored")),
                close = {},
            )
        }

        compose.onNodeWithText(context.getString(R.string.show_notes)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.hide_notes)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.retry_notes)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).assertDoesNotExist()
    }

    @Test
    fun transformedImageMovesNoteBoundsWithTheArtwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val note = Note(1, 7, 100, 100, 120, 120, true, "Translation")
        compose.setContent {
            Box(Modifier.size(400.dp)) {
                ImageViewer(post = post(), notes = listOf(note), close = {})
            }
        }

        val label = context.getString(R.string.note_item, 1)
        val before = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.left
        compose.onRoot().performTouchInput { doubleClick(Offset(200f, 200f)) }
        compose.waitForIdle()
        val after = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.left
        assertNotEquals(before, after)
    }

    private fun post() = Post(
        id = 7,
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
        hasNotes = true,
    )
}
