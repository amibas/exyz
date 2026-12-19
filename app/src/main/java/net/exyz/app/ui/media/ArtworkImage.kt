package net.exyz.app.ui.media

import android.content.Context
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.decode.BitmapFactoryDecoder
import coil.fetch.Fetcher
import coil.request.ImageRequest
import net.exyz.app.R
import net.exyz.app.ResumableGifFetcherFactory
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun ArtworkImage(
    urls: List<String>,
    id: Long,
    modifier: Modifier,
    scale: ContentScale = ContentScale.Fit,
    preview: String? = null,
    staticFrame: Boolean = false,
) {
    val candidates = remember(urls) { cleanArtworkCandidates(urls) }
    var candidate by remember(candidates) { mutableStateOf(ArtworkCandidateState(candidates)) }
    val current = candidate.current
    val retry = { candidate = candidate.retry() }
    if (current == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            ArtworkInlineError(Modifier.fillMaxSize())
        }
        return
    }
    if (preview == null) {
        ArtworkImageContent(
            url = current,
            id = id,
            modifier = modifier,
            scale = scale,
            staticFrame = staticFrame,
            attempt = candidate.attempt,
            onAdvance = if (candidate.canAdvance) ({ candidate = candidate.advance() }) else null,
            onRetry = retry,
        )
        return
    }
    val context = LocalContext.current
    val cache = LocalMediaCacheScope.current
    val description = stringResource(R.string.post, id)
    val request = remember(context, cache, current, staticFrame, candidate.attempt) {
        artworkRequest(context, cache, current, staticFrame, candidate.attempt).build()
    }
    val hasPreview = preview.isNotBlank() && preview != current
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
                if (candidate.canAdvance) {
                    candidate = candidate.advance()
                } else {
                    state = errorState
                }
            },
        )
        when (state) {
            is AsyncImagePainter.State.Success -> Unit
            is AsyncImagePainter.State.Error -> ArtworkRetryButton(onRetry = retry)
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
    attempt: Int,
    onAdvance: (() -> Unit)?,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val cache = LocalMediaCacheScope.current
    val request = remember(context, cache, url, staticFrame, attempt) {
        artworkRequest(context, cache, url, staticFrame, attempt).crossfade(160).build()
    }
    key(url, attempt) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = stringResource(R.string.post, id),
            modifier = modifier,
            contentScale = scale,
            error = {
                if (onAdvance != null) {
                    LaunchedEffect(Unit) { onAdvance() }
                    ArtworkLoadingIndicator()
                } else {
                    ArtworkRetryButton(onRetry = onRetry, modifier = Modifier.fillMaxSize())
                }
            },
        )
    }
}

// Coil maps request data to Android URIs before selecting a fetcher.
private val artworkGifFetcherFactory = Fetcher.Factory<Uri> { data, options, imageLoader ->
    if (data.encodedPath?.endsWith(".gif", ignoreCase = true) == true) {
        data.toString().toHttpUrlOrNull()?.let { ResumableGifFetcherFactory.create(it, options, imageLoader) }
    } else {
        null
    }
}

private fun artworkRequest(
    context: Context,
    cache: MediaCacheScope,
    url: String,
    staticFrame: Boolean,
    attempt: Int,
): ImageRequest.Builder = ImageRequest.Builder(context)
    .scopedMedia(url, cache, staticFrame)
    .fetcherFactory(artworkGifFetcherFactory)
    .setParameter("retry", attempt, memoryCacheKey = null)
    .apply {
        if (staticFrame) {
            decoderFactory(BitmapFactoryDecoder.Factory())
            setParameter("static_frame", true)
        }
    }

@Composable
private fun ArtworkInlineError(modifier: Modifier = Modifier) {
    Box(modifier.padding(12.dp), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.image_network_error),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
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
private fun ArtworkRetryButton(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.retry_image)
    Box(modifier, contentAlignment = Alignment.Center) {
        FilledTonalButton(
            onClick = onRetry,
            modifier = Modifier.semantics { contentDescription = description },
            shape = appFullShape(),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        ) {
            Text(
                text = stringResource(R.string.retry),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
