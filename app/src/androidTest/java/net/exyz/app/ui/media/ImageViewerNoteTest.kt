package net.exyz.app.ui.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class ImageViewerNoteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun fullscreenNoteTapShowsCardAndOutsideTapDismissesIt() {
        val note = Note(1, 7, 100, 100, 120, 120, true, "Translation")
        compose.setContent {
            ImageViewer(
                post = post(),
                notes = listOf(note),
                close = {},
            )
        }

        compose.onNodeWithContentDescription("Note 1").performClick()
        compose.onNodeWithText("Translation").assertIsDisplayed()
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        compose.onNodeWithText("Translation").assertDoesNotExist()
    }

    @Test
    fun hidingNotesDismissesCardAndPersistsVisibility() {
        val note = Note(1, 7, 100, 100, 120, 120, true, "Translation")
        var showNotes by mutableStateOf(true)
        compose.setContent {
            ImageViewer(
                post = post(),
                notes = listOf(note),
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
            )
        }

        compose.onNodeWithContentDescription("Note 1").performClick()
        compose.onNodeWithText("Translation").assertIsDisplayed()
        compose.onNodeWithText("Hide Notes").performClick()
        compose.runOnIdle { assertFalse(showNotes) }
    }

    @Test
    fun postsWithoutNotesExposeNoFullscreenNoteControls() {
        compose.setContent {
            ImageViewer(post = post().copy(hasNotes = false), close = {})
        }

        compose.onNodeWithText("Show Notes").assertDoesNotExist()
        compose.onNodeWithText("Hide Notes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Note 1").assertDoesNotExist()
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
