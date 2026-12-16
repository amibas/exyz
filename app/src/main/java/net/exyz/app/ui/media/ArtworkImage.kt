package net.exyz.app.ui.media

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import net.exyz.app.BuildConfig
import net.exyz.app.R
import net.exyz.app.ui.theme.ExyzMotion

@Composable
internal fun ArtworkImage(url: String, id: Long, modifier: Modifier, scale: ContentScale = ContentScale.Fit, preview: String? = null) {
    if (preview == null) {
        ArtworkImageContent(url, id, modifier, scale)
        return
    }
    val context = LocalContext.current
    val description = stringResource(R.string.post, id)
    var attempt by remember(url) { mutableIntStateOf(0) }
    val request = remember(context, url, attempt) {
        ImageRequest.Builder(context)
            .data(url)
            .setParameter("retry", attempt, memoryCacheKey = null)
            .build()
    }
    val hasPreview = preview.isNotBlank() && preview != url
    val previewRequest = remember(context, preview, hasPreview) {
        if (hasPreview) ImageRequest.Builder(context).data(preview).crossfade(160).build() else null
    }
    val demo = demoArtworkPainter(id)
    var state by remember(request) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
    val loaded = state is AsyncImagePainter.State.Success
    val reveal by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(durationMillis = 240, easing = ExyzMotion.EmphasizedDecelerate),
        label = "artworkReveal",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        if (previewRequest != null && (!loaded || reveal < 1f)) {
            AsyncImage(
                model = previewRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = scale,
            )
        }
        AsyncImage(
            model = request,
            contentDescription = description,
            modifier = Modifier.fillMaxSize(),
            contentScale = scale,
            alpha = reveal,
            placeholder = demo,
            error = demo,
            fallback = demo,
            onLoading = { state = it },
            onSuccess = { state = it },
            onError = { state = it },
        )
        when {
            state is AsyncImagePainter.State.Success -> Unit
            state is AsyncImagePainter.State.Error && demo == null -> ArtworkError(onRetry = { attempt++ })
            demo == null -> ArtworkLoadingIndicator()
        }
    }
}

@Composable
private fun ArtworkImageContent(url: String, id: Long, modifier: Modifier, scale: ContentScale) {
    val context = LocalContext.current
    val request = remember(context, url) {
        ImageRequest.Builder(context).data(url).crossfade(160).build()
    }
    val demo = demoArtworkPainter(id)
    if (demo != null) {
        AsyncImage(
            model = request,
            contentDescription = stringResource(R.string.post, id),
            modifier = modifier,
            contentScale = scale,
            placeholder = demo,
            error = demo,
            fallback = demo,
        )
        return
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = stringResource(R.string.post, id),
        modifier = modifier,
        contentScale = scale,
        error = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun demoArtworkPainter(id: Long): Painter? {
    if (!BuildConfig.DEBUG) return null
    val context = LocalContext.current
    val name = "demo_art_${(id % 4).toInt() + 1}"
    val res = remember(context, name) {
        context.resources.getIdentifier(name, "drawable", context.packageName)
    }
    return if (res != 0) painterResource(res) else null
}

@Composable
private fun ArtworkLoadingIndicator() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
            )
        }
    }
}

@Composable
private fun ArtworkError(onRetry: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.unavailable),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            FilledTonalButton(onClick = onRetry) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}
