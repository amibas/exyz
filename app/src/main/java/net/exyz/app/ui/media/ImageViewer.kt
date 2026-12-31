package net.exyz.app.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import coil.imageLoader
import coil.memory.MemoryCache
import net.exyz.app.R
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.ui.post.NoteOverlay
import net.exyz.app.ui.post.NoteReadingCard
import net.exyz.app.ui.navigation.ImmersiveUi
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.model.resolveImage
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.supportsNotes
import net.exyz.app.ui.theme.appFullShape

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageViewer(
    post: Post,
    quality: ImageQuality = ImageQuality.ORIGINAL,
    localUri: String? = null,
    notes: List<Note> = emptyList(),
    showNotes: Boolean = true,
    onToggleShowNotes: ((Boolean) -> Unit)? = null,
    noteLoadError: Boolean = false,
    onRetryNotes: (() -> Unit)? = null,
    onRefreshNotes: (() -> Unit)? = null,
    localOnly: Boolean = false,
    close: () -> Unit,
) {
    var scale by remember(post.site, post.id) { mutableFloatStateOf(1f) }
    var pan by remember(post.site, post.id) { mutableStateOf(Offset.Zero) }
    var selectedNoteId by remember(post.site, post.id) { mutableStateOf<Long?>(null) }
    var showTip by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(3000); showTip = false }
    LaunchedEffect(showNotes) { if (!showNotes) selectedNoteId = null }
    val supportsNotes = post.supportsNotes
    val normalizedNotes = remember(post.width, post.height, notes) {
        normalizeNotes(post.width, post.height, notes)
    }
    val notesAvailable = supportsNotes && (normalizedNotes.isNotEmpty() || noteLoadError)
    val selectedNote = normalizedNotes.firstOrNull { it.id == selectedNoteId }
    val selectedNoteIndex = normalizedNotes.indexOfFirst { it.id == selectedNoteId }
    ImmersiveUi {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().clipToBounds()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val transform = rememberTransformableState { _, delta, offset, _ ->
            scale = (scale * delta).coerceIn(1f, 8f)
            val x = width * (scale - 1) / 2
            val y = height * (scale - 1) / 2
            pan = Offset((pan.x + offset.x).coerceIn(-x, x), (pan.y + offset.y).coerceIn(-y, y))
        }
        val local = localUri?.takeIf { it.isNotBlank() }
        val target = local ?: if (localOnly) "" else post.resolveImage(quality)
        val urls = remember(post, quality, local, localOnly) {
            if (local != null || localOnly) post.artworkLocalCandidates(local, quality, localOnly) else post.artworkRemoteCandidates(quality)
        }
        val context = LocalContext.current
        val cache = LocalMediaCacheScope.current
        val preview = remember(context, cache, post, target, local, localOnly) {
            if (local != null || localOnly) "" else when {
                target == post.preview -> ""
                target == post.sample ->
                    post.preview.takeIf { it.isNotBlank() && it != target }.orEmpty()
                else -> {
                    val sampleCached = post.sample.isNotBlank() && post.sample != target &&
                        context.imageLoader.memoryCache?.get(MemoryCache.Key(cache.key(post.sample))) != null
                    when {
                        sampleCached -> post.sample
                        post.preview.isNotBlank() && post.preview != target -> post.preview
                        post.sample.isNotBlank() && post.sample != target -> post.sample
                        else -> ""
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxSize()
                .transformable(transform)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1f) 1f else 2.5f
                            pan = Offset.Zero
                        },
                    )
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = pan.x
                    translationY = pan.y
                },
        ) {
            ArtworkImage(urls, post.id, Modifier.fillMaxSize(), preview = preview)
            if (showNotes && supportsNotes && normalizedNotes.isNotEmpty()) {
                NoteOverlay(
                    postWidth = post.width,
                    postHeight = post.height,
                    notes = normalizedNotes,
                    selectedId = selectedNoteId,
                    onSelect = { selectedNoteId = it.id },
                    onOutside = { if (selectedNoteId != null) selectedNoteId = null },
                    modifier = Modifier.matchParentSize(),
                    onDoubleTap = {
                        scale = if (scale > 1f) 1f else 2.5f
                        pan = Offset.Zero
                    },
                )
            }
        }
        AnimatedVisibility(
            visible = showTip && scale == 1f,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
            enter = fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
            exit = fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate)),
        ) {
            Text(stringResource(R.string.hint_zoom), color = Color.White, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.background(Color.Black.copy(alpha = .7f), MaterialTheme.shapes.large).padding(12.dp))
        }
        FlowRow(
            Modifier.align(Alignment.TopEnd).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (notesAvailable) {
                FilledTonalButton(onClick = {
                    val enabled = !showNotes
                    if (!enabled) selectedNoteId = null
                    onToggleShowNotes?.invoke(enabled)
                }, shape = appFullShape()) {
                    Text(stringResource(if (showNotes) R.string.hide_notes else R.string.show_notes))
                }
                if (noteLoadError) {
                    FilledTonalButton(onClick = { onRetryNotes?.invoke() }, shape = appFullShape()) {
                        Text(stringResource(R.string.retry_notes))
                    }
                }
            }
            if (onRefreshNotes != null) {
                FilledTonalButton(onClick = onRefreshNotes, shape = appFullShape()) {
                    Text(stringResource(R.string.download_refresh_notes))
                }
            }
            FilledTonalIconButton(close) {
                Icon(Icons.Default.Close, stringResource(R.string.close_image_viewer))
            }
        }
        if (showNotes && supportsNotes) selectedNote?.let { note ->
            NoteReadingCard(
                note = note,
                index = selectedNoteIndex,
                count = normalizedNotes.size,
                onPrevious = { if (selectedNoteIndex > 0) selectedNoteId = normalizedNotes[selectedNoteIndex - 1].id },
                onNext = { if (selectedNoteIndex < normalizedNotes.lastIndex) selectedNoteId = normalizedNotes[selectedNoteIndex + 1].id },
                onClose = { selectedNoteId = null },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
    }
}

