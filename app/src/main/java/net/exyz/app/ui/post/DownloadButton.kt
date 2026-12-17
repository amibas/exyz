package net.exyz.app.ui.post

import android.Manifest
import android.widget.Toast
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.model.Post
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.downloads.downloadLocationLabel
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun DownloadButton(post: Post) {
    val context = LocalContext.current
    if (remember(post) { Downloads.source(post) } == null) return
    val scope = rememberCoroutineScope()
    fun start() {
        scope.launch(Dispatchers.IO) { Downloads.start(context, post) }
    }
    val records by Downloads.records.collectAsStateWithLifecycle()
    val record = records[Downloads.key(post.id)]

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else scope.launch(Dispatchers.IO) { Downloads.permissionDenied(context, post) }
    }

    fun requestDownload() {
        if (Downloads.needsStoragePermission(context)) {
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            start()
        }
    }

    LaunchedEffect(post.id) {
        withContext(Dispatchers.IO) { Downloads.sync(context) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (record == null) {
            FilledTonalButton(onClick = ::requestDownload, shape = appFullShape()) {
                Text(stringResource(R.string.download))
            }
        } else when (record.state) {
            DownloadState.QUEUED -> {
                FilledTonalButton(onClick = {}, enabled = false, shape = appFullShape()) {
                    Text(stringResource(R.string.download_queued))
                }
            }
            DownloadState.DOWNLOADING -> {
                FilledTonalButton(onClick = {}, enabled = false, shape = appFullShape()) {
                    val progress = record.progress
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
                        if (progress != null) stringResource(R.string.downloading_percent, (progress * 100).toInt())
                        else stringResource(R.string.downloading),
                    )
                }
            }
            DownloadState.DONE -> {
                FilledTonalButton(onClick = {
                    if (!Downloads.open(context, record)) {
                        Toast.makeText(context, R.string.download_open_failed, Toast.LENGTH_SHORT).show()
                    }
                }, shape = appFullShape()) {
                    Text(stringResource(R.string.download_open))
                }
                Text(
                    stringResource(R.string.download_saved, downloadLocationLabel(record.location)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DownloadState.FAILED -> {
                FilledTonalButton(onClick = ::requestDownload, shape = appFullShape()) {
                    Text(stringResource(R.string.download_retry))
                }
                Text(
                    stringResource(if (record.permissionDenied) R.string.download_permission else R.string.download_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
