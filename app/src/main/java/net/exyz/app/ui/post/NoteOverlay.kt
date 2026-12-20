package net.exyz.app.ui.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import net.exyz.app.R
import net.exyz.app.model.Note
import net.exyz.app.model.ProjectedNote
import net.exyz.app.model.projectNotes
import kotlin.math.roundToInt

@Composable
internal fun NoteOverlay(
    postWidth: Int,
    postHeight: Int,
    notes: List<Note>,
    selectedId: Long?,
    onSelect: (Note) -> Unit,
    onOutside: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val projected = remember(postWidth, postHeight, notes, maxWidth, maxHeight) {
            with(density) {
                projectNotes(
                    postWidth,
                    postHeight,
                    maxWidth.toPx(),
                    maxHeight.toPx(),
                    notes,
                    minimumTouchTarget = 48.dp.toPx(),
                )
            }
        }
        val latestProjected by rememberUpdatedState(projected)
        val latestOnSelect by rememberUpdatedState(onSelect)
        val latestOnOutside by rememberUpdatedState(onOutside)
        val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { latestOnDoubleTap?.invoke() }) { position ->
                if (latestProjected.none { it.hitRect.contains(position.x, position.y) }) latestOnOutside()
            }
        })
        projected.forEach { projectedNote ->
            NoteHitTarget(projectedNote, projectedNote.note.id == selectedId, latestOnSelect)
        }
    }
}

@Composable
private fun NoteHitTarget(
    projectedNote: ProjectedNote,
    selected: Boolean,
    onSelect: (Note) -> Unit,
) {
    val density = LocalDensity.current
    val hit = projectedNote.hitRect
    val visual = projectedNote.rect
    with(density) {
        Box(
            Modifier
                .offset { IntOffset(hit.left.roundToInt(), hit.top.roundToInt()) }
                .size(hit.width.toDp(), hit.height.toDp())
                .zIndex(1f)
                .semantics {
                    contentDescription = stringResource(R.string.note_item, projectedNote.note.id)
                    role = Role.Button
                }
                .clickable { onSelect(projectedNote.note) }
                .drawBehind {
                    val left = visual.left - hit.left
                    val top = visual.top - hit.top
                    val width = visual.width
                    val height = visual.height
                    val fill = if (selected) Color(0x66FFB300) else Color(0x5533B5E5)
                    val stroke = if (selected) Color(0xFFFFC107) else Color(0xFFB3E5FC)
                    drawRect(fill, Offset(left, top), androidx.compose.ui.geometry.Size(width, height))
                    drawRect(stroke, Offset(left, top), androidx.compose.ui.geometry.Size(width, height), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                },
        )
    }
}

@Composable
internal fun NoteReadingCard(
    note: Note,
    index: Int,
    count: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val translatorColor = MaterialTheme.colorScheme.tertiary
    val formatted = remember(note.body, translatorColor) { formatNoteBody(note.body, translatorColor) }
    var copied by remember { mutableStateOf(false) }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 280.dp)
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.note_card_title), style = MaterialTheme.typography.titleMedium)
                Text("${index + 1} / $count", style = MaterialTheme.typography.labelLarge)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Text(formatted.text, style = MaterialTheme.typography.bodyLarge)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = {
                    clipboard.setText(AnnotatedString(formatted.plainText))
                    copied = true
                }) { Text(stringResource(if (copied) R.string.note_copied else R.string.copy_note)) }
                Spacer(Modifier.width(8.dp))
                if (count > 1) {
                    OutlinedButton(onPrevious, enabled = index > 0) { Text(stringResource(R.string.previous_note)) }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onNext, enabled = index < count - 1) { Text(stringResource(R.string.next_note)) }
                    Spacer(Modifier.width(8.dp))
                }
                Button(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
        }
    }
}
