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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.decode.BitmapFactoryDecoder
import coil.request.ImageRequest
import net.exyz.app.R
import net.exyz.app.ResumableGifFetcherFactory
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun ArtworkImage(
    url: String,
    id: Long,
    modifier: Modifier,
    scale: ContentScale = ContentScale.Fit,
    preview: String? = null,
    staticFrame: Boolean = false,
    fallbackUrl: String? = null,
) {
    var useFallback by remember(url, fallbackUrl) { mutableStateOf(false) }
    val canFallback = !useFallback && !fallbackUrl.isNullOrBlank() && fallbackUrl != url
    val effectiveUrl = if (useFallback && !fallbackUrl.isNullOrBlank()) fallbackUrl else url
    if (preview == null) {
        ArtworkImageContent(
            url = effectiveUrl,
            id = id,
            modifier = modifier,
            scale = scale,
            staticFrame = staticFrame,
            onError = if (canFallback) ({ useFallback = true }) else null,
        )
        return
    }
    val context = LocalContext.current
    val cache = LocalMediaCacheScope.current
    val description = stringResource(R.string.post, id)
    var attempt by remember(effectiveUrl) { mutableIntStateOf(0) }
    val request = remember(context, cache, effectiveUrl, attempt) {
        ImageRequest.Builder(context)
            .scopedMedia(effectiveUrl, cache)
            .fetcherFactory(ResumableGifFetcherFactory)
            .setParameter("retry", attempt, memoryCacheKey = null)
            .build()
    }
    val hasPreview = preview.isNotBlank() && preview != effectiveUrl
    val previewRequest = remember(context, cache, preview, hasPreview) {
        if (hasPreview) ImageRequest.Builder(context).scopedMedia(preview, cache).crossfade(160).build() else null
    }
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
            onLoading = { state = it },
            onSuccess = { state = it },
            onError = { errorState ->
                if (canFallback) {
                    useFallback = true
                } else {
                    state = errorState
                }
            },
        )
        when (state) {
            is AsyncImagePainter.State.Success -> Unit
            is AsyncImagePainter.State.Error -> ArtworkError(onRetry = { attempt++ })
            else -> ArtworkLoadingIndicator()
        }
    }
}

@Composable
private fun ArtworkImageContent(
    url: String,
    id: Long,
    modifier: Modifier,
    scale: ContentScale,
    staticFrame: Boolean,
    onError: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val cache = LocalMediaCacheScope.current
    val request = remember(context, cache, url, staticFrame) {
        ImageRequest.Builder(context)
            .scopedMedia(url, cache, staticFrame)
            .fetcherFactory(ResumableGifFetcherFactory)
            .apply {
                if (staticFrame) {
                    decoderFactory(BitmapFactoryDecoder.Factory())
                    setParameter("static_frame", true)
                }
            }
            .crossfade(160)
            .build()
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = stringResource(R.string.post, id),
        modifier = modifier,
        contentScale = scale,
        error = {
            if (onError != null) {
                androidx.compose.runtime.LaunchedEffect(Unit) { onError() }
                ArtworkLoadingIndicator()
            } else {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.image_network_error),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
    )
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
            ExpressiveLoadingIndicator(
                modifier = Modifier.size(24.dp),
                color = MaterialTheme.colorScheme.primary,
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
                text = stringResource(R.string.image_network_error),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            FilledTonalButton(onClick = onRetry, shape = appFullShape()) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}
