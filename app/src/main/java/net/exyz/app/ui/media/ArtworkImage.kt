package net.exyz.app.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import coil.request.ImageRequest
import androidx.compose.ui.res.stringResource
import coil.compose.SubcomposeAsyncImage
import net.exyz.app.R

@Composable
internal fun ArtworkImage(url: String, id: Long, modifier: Modifier, scale: ContentScale = ContentScale.Fit) {
    val context = LocalContext.current
    val request = remember(context, url) {
        ImageRequest.Builder(context).data(url).crossfade(160).build()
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
