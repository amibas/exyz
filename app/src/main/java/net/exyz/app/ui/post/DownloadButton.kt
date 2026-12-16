package net.exyz.app.ui.post

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import net.exyz.app.R
import net.exyz.app.data.OriginalDownloads
import net.exyz.app.model.Post
import kotlin.math.roundToInt

@Composable
internal fun DownloadButton(post: Post) {
    val context = LocalContext.current
    if (remember(post) { OriginalDownloads.source(post) } == null) return
    val scope = rememberCoroutineScope()
    fun start() {
        scope.launch(Dispatchers.IO) { OriginalDownloads.start(context, post) }
    }
    val states by OriginalDownloads.states.collectAsStateWithLifecycle()
    val status = states[post.id] ?: OriginalDownloads.Status.Idle

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start()
        else OriginalDownloads.permissionDenied(post.id)
    }

    fun requestDownload() {
        if (OriginalDownloads.needsStoragePermission(context)) {
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            start()
        }
    }

    LaunchedEffect(post.id) { withContext(Dispatchers.IO) { OriginalDownloads.refresh(context, post.id) } }

    val downloading = status is OriginalDownloads.Status.Downloading
    LaunchedEffect(post.id, downloading) {
        if (!downloading) return@LaunchedEffect
        while (isActive) {
            delay(450)
            withContext(Dispatchers.IO) { OriginalDownloads.refresh(context, post.id) }
            if (OriginalDownloads.states.value[post.id] !is OriginalDownloads.Status.Downloading) break
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (val current = status) {
            OriginalDownloads.Status.Idle -> FilledTonalButton(onClick = ::requestDownload) {
                Text(stringResource(R.string.download))
            }
            is OriginalDownloads.Status.Downloading -> {
                FilledTonalButton(onClick = {}, enabled = false) {
                    val progress = current.progress
                    if (progress != null) {
                        CircularWavyProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.size(18.dp),
                            color = LocalContentColor.current,
                            trackColor = LocalContentColor.current.copy(alpha = 0.24f),
                            stroke = with(LocalDensity.current) { Stroke(width = 2.dp.toPx()) },
                        )
                    } else {
                        ExpressiveLoadingIndicator(
                            modifier = Modifier.size(18.dp),
                            color = LocalContentColor.current,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (progress != null) stringResource(R.string.downloading_percent, (progress * 100).roundToInt())
                        else stringResource(R.string.downloading),
                    )
                }
            }
            OriginalDownloads.Status.Done -> {
                FilledTonalButton(onClick = {}, enabled = false) {
                    Text(stringResource(R.string.downloaded))
                }
                Text(
                    stringResource(R.string.download_saved, OriginalDownloads.FOLDER_HINT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is OriginalDownloads.Status.Failed -> {
                FilledTonalButton(onClick = ::requestDownload) {
                    Text(stringResource(R.string.download_retry))
                }
                Text(
                    stringResource(if (current.permissionDenied) R.string.download_permission else R.string.download_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
