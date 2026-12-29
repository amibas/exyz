package net.exyz.app.ui.post

import android.Manifest
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.downloadKey
import net.exyz.app.data.downloadSource
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Post
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.downloads.downloadLocationLabel
import net.exyz.app.ui.downloads.downloadPauseLabel
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun DownloadButton(
    post: Post,
    downloads: DownloadCoordinator,
    defaultLocation: DownloadLocation,
    loadPool: suspend (Long) -> ArtworkPool,
    loadRelated: suspend (String) -> List<Post>,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean,
    canReadOffline: (DownloadRecord) -> Boolean,
    onDownloadStarted: (List<Post>) -> Unit = {},
) {
    val context = LocalContext.current
    if (remember(post) { downloadSource(post) } == null) return
    val poolId = post.poolIds.firstOrNull()
    val scope = rememberCoroutineScope()
    val records by downloads.records.collectAsStateWithLifecycle()
    val speeds by downloads.speeds.collectAsStateWithLifecycle()
    val record = records[downloadKey(post)]
    var showPoolPrompt by remember { mutableStateOf(false) }
    val poolDownload = rememberPoolDownloadAction(
        loadPool = { id -> loadPool(id) },
        loadRelated = loadRelated,
        safe = safe,
        rules = rules,
        blockAuthors = blockAuthors,
        downloads = downloads,
        onPoolStarted = onDownloadStarted,
    )

    fun startSingle() {
        scope.launch(Dispatchers.IO) {
            if (downloads.start(post)) onDownloadStarted(listOf(post))
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startSingle()
        } else {
            scope.launch(Dispatchers.IO) { downloads.permissionDenied(post) }
        }
    }

    fun requestSingle() {
        val location = record?.location ?: defaultLocation
        if (downloads.needsStoragePermission(location)) {
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            startSingle()
        }
    }

    fun requestDownload() {
        if (poolId != null) showPoolPrompt = true else requestSingle()
    }

    LaunchedEffect(post.site, post.id) {
        withContext(Dispatchers.IO) { downloads.sync() }
    }

    if (showPoolPrompt && poolId != null) {
        AlertDialog(
            onDismissRequest = { showPoolPrompt = false },
            title = { Text(stringResource(R.string.download_pool_prompt_title)) },
            text = { Text(stringResource(R.string.download_pool_prompt_message, poolId)) },
            confirmButton = {
                Button(
                    onClick = {
                        showPoolPrompt = false
                        poolDownload.download(poolId)
                    },
                    shape = appFullShape(),
                ) { Text(stringResource(R.string.download_whole_pool)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPoolPrompt = false
                    requestSingle()
                }) { Text(stringResource(R.string.download_single)) }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (record == null) {
            FilledTonalButton(onClick = ::requestDownload, enabled = !poolDownload.loading, shape = appFullShape()) {
                if (poolDownload.loading) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp), color = LocalContentColor.current)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(if (poolDownload.loading) R.string.download_pool_loading else R.string.download))
            }
        } else when (record.state) {
            DownloadState.QUEUED -> {
                FilledTonalButton(onClick = {}, enabled = false, shape = appFullShape()) {
                    Text(stringResource(R.string.download_queued))
                }
            }
            DownloadState.DOWNLOADING -> {
                val progress = record.progress
                val percent = progress?.let { (it * 100).toInt().coerceIn(0, 100) }
                val speed = speeds[record.key] ?: 0L
                val speedLabel = if (speed > 0L) stringResource(
                    R.string.download_speed,
                    Formatter.formatShortFileSize(context, speed),
                ) else null
                val pauseLabel = record.pauseReason?.let { downloadPauseLabel(it) }
                val statusText = when {
                    pauseLabel != null && percent != null -> "$pauseLabel · $percent%"
                    pauseLabel != null -> pauseLabel
                    percent != null && speedLabel != null -> "$percent% · $speedLabel"
                    percent != null -> "$percent%"
                    speedLabel != null -> speedLabel
                    else -> stringResource(R.string.downloading)
                }
                FilledTonalButton(onClick = {}, enabled = false, shape = appFullShape()) {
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
                        text = stringResource(R.string.downloading),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Box(
                    modifier = Modifier.width(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DownloadState.DONE -> if (canReadOffline(record)) {
                FilledTonalButton(onClick = {
                    scope.launch {
                        if (canReadOffline(record) && !downloads.open(record) { canReadOffline(record) } && canReadOffline(record)) {
                            Toast.makeText(context, R.string.download_open_failed, Toast.LENGTH_SHORT).show()
                        }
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
                FilledTonalButton(onClick = ::requestDownload, enabled = !poolDownload.loading, shape = appFullShape()) {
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
