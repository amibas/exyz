package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.exyz.app.model.Note
import org.junit.Rule
import org.junit.Test

class NoteOverlayTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tappingNoteOpensReadingCardAndCloseDismissesIt() {
        val note = Note(1, 1, 10, 10, 40, 40, true, "Translation")
        compose.setContent {
            var selected by remember { mutableStateOf<Note?>(null) }
            Box(Modifier.fillMaxSize()) {
                NoteOverlay(
                    postWidth = 100,
                    postHeight = 100,
                    notes = listOf(note),
                    selectedId = selected?.id,
                    onSelect = { selected = it },
                    onOutside = {},
                    modifier = Modifier.fillMaxSize(),
                )
                selected?.let {
                    NoteReadingCard(
                        note = it,
                        index = 0,
                        count = 1,
                        onPrevious = {},
                        onNext = {},
                        onClose = { selected = null },
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Note 1").performClick()
        compose.onNodeWithText("Translation").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Translation").assertDoesNotExist()
    }
}
