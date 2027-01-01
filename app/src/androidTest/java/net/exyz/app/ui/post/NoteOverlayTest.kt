package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Note
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NoteOverlayTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tinyNotesKeepExpandedHitsAndSelectionDoesNotReorderOverlappingTargets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notes = listOf(
            Note(1, 1, 79, 99, 2, 2, true, "First"),
            Note(2, 1, 99, 99, 2, 2, true, "Second"),
        )
        compose.setContent {
            var selected by remember { mutableStateOf<Long?>(null) }
            NoteOverlay(
                postWidth = 200, postHeight = 200, notes = notes, selectedId = selected,
                onSelect = { selected = it.id }, onOutside = { selected = null },
                modifier = Modifier.size(200.dp).testTag("image"),
            )
        }
        val image = compose.onNodeWithTag("image")
        val first = compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1))
        val second = compose.onNodeWithContentDescription(context.getString(R.string.note_item, 2))
        first.assertIsNotSelected()
        image.performTouchInput { click(Offset(width * 0.30f, center.y)) }
        first.assertIsSelected()
        second.assertIsNotSelected()
        image.performTouchInput { click(Offset(width * 0.45f, center.y)) }
        second.assertIsSelected()
        first.assertIsNotSelected()
    }

    @Test
    fun tappingNoteOpensReadingCardStepsCopiesAndResetsFeedback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notes = listOf(
            Note(1, 1, 10, 10, 30, 30, true, "<b>First</b> note"),
            Note(2, 1, 60, 60, 30, 30, true, "Second note"),
        )
        var doubleTaps = 0
        compose.setContent {
            var selectedId by remember { mutableStateOf<Long?>(null) }
            val index = notes.indexOfFirst { it.id == selectedId }
            Box(Modifier.fillMaxSize()) {
                NoteOverlay(
                    postWidth = 100,
                    postHeight = 100,
                    notes = notes,
                    selectedId = selectedId,
                    onSelect = { selectedId = it.id },
                    onOutside = { selectedId = null },
                    modifier = Modifier.fillMaxSize(),
                    onDoubleTap = { doubleTaps++ },
                )
                if (index >= 0) {
                    NoteReadingCard(
                        note = notes[index],
                        index = index,
                        count = notes.size,
                        onPrevious = { if (index > 0) selectedId = notes[index - 1].id },
                        onNext = { if (index < notes.lastIndex) selectedId = notes[index + 1].id },
                        onClose = { selectedId = null },
                    )
                }
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).performClick()
        compose.onNodeWithText("First note").assertIsDisplayed()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.copy_note)).performClick()
        compose.onNodeWithText(context.getString(R.string.note_copied)).assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.next_note)).performClick()
        compose.onNodeWithText("Second note").assertIsDisplayed()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.copy_note)).assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.close_note)).performClick()
        compose.onNodeWithText("Second note").assertDoesNotExist()

        compose.onRoot().performTouchInput { doubleClick(Offset(2f, 2f)) }
        compose.runOnIdle { assertEquals(1, doubleTaps) }
    }
}
