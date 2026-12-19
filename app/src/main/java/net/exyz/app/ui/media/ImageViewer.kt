package net.exyz.app.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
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
import net.exyz.app.model.Post
import net.exyz.app.ui.navigation.ImmersiveUi
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.model.resolveImage

@Composable
internal fun ImageViewer(
    post: Post,
    quality: ImageQuality = ImageQuality.ORIGINAL,
    localUri: String? = null,
    close: () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var showTip by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(3000); showTip = false }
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
        val target = local ?: post.resolveImage(quality)
        val urls = remember(post, quality, local) {
            if (local != null) post.artworkLocalCandidates(local, quality) else post.artworkRemoteCandidates(quality)
        }
        val context = LocalContext.current
        val cache = LocalMediaCacheScope.current
        val preview = remember(context, cache, post, target, local) {
            if (local != null) "" else when {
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
        ArtworkImage(urls, post.id,
            Modifier.fillMaxSize().transformable(transform).pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; pan = Offset.Zero })
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y },
            preview = preview)
        AnimatedVisibility(
            visible = showTip && scale == 1f,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
            enter = fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
            exit = fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate)),
        ) {
            Text(stringResource(R.string.hint_zoom), color = Color.White, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.background(Color.Black.copy(alpha = .7f), MaterialTheme.shapes.large).padding(12.dp))
        }
        FilledTonalIconButton(close, Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Default.Close, stringResource(R.string.close))
        }
    }
    }
}

