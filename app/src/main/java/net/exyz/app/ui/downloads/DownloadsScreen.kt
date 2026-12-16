package net.exyz.app.ui.downloads

import android.Manifest
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads

@Composable
internal fun DownloadsScreen(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by Downloads.records.collectAsStateWithLifecycle()
    val sorted = remember(records) {
        records.values.sortedWith(
            compareBy<DownloadRecord> { stateOrder(it.state) }.thenByDescending { it.updatedAt },
        )
    }
    val openFailed = stringResource(R.string.download_open_failed)
    var deleteTarget by remember { mutableStateOf<DownloadRecord?>(null) }
    var pendingRetry by remember { mutableStateOf<DownloadKey?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val key = pendingRetry
        pendingRetry = null
        if (key != null) scope.launch(Dispatchers.IO) {
            if (granted) Downloads.retry(context, key) else Downloads.permissionDenied(context, key)
        }
    }

    fun retry(record: DownloadRecord) {
        if (Downloads.needsStoragePermission(context)) {
            pendingRetry = record.key
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch(Dispatchers.IO) { Downloads.retry(context, record.key) }
        }
    }

    fun open(record: DownloadRecord) {
        if (!Downloads.open(context, record)) {
            scope.launch { snackbar.showSnackbar(openFailed) }
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Downloads.sync(context) }
    }

    if (sorted.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    null,
                    Modifier.size(52.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(R.string.download_empty_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.download_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val sections = listOf(
                (setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING)) to R.string.download_section_active,
                setOf(DownloadState.DONE) to R.string.download_section_done,
                setOf(DownloadState.FAILED) to R.string.download_section_failed,
            )
            for ((states, title) in sections) {
                val section = sorted.filter { it.state in states }
                if (section.isEmpty()) continue
                item(key = "header_${states.first().name}") {
                    Text(
                        stringResource(title),
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(section, key = { "${it.site}_${it.postId}" }) { record ->
                    DownloadRow(
                        record = record,
                        onCancel = { scope.launch(Dispatchers.IO) { Downloads.cancel(context, record.key) } },
                        onRetry = { retry(record) },
                        onRemove = { scope.launch(Dispatchers.IO) { Downloads.delete(context, record.key) } },
                        onOpen = { open(record) },
                        onDelete = { deleteTarget = record },
                    )
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.download_delete_title)) },
            text = { Text(stringResource(R.string.download_delete_message, target.filename)) },
            confirmButton = {
                TextButton({
                    deleteTarget = null
                    scope.launch(Dispatchers.IO) { Downloads.delete(context, target.key) }
                }) { Text(stringResource(R.string.download_delete)) }
            },
            dismissButton = {
                TextButton({ deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun DownloadRow(
    record: DownloadRecord,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val title = record.artists.joinToString(", ").ifBlank { stringResource(R.string.post, record.postId) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DownloadThumbnail(record, Modifier.size(72.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        record.filename,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    when (record.state) {
                        DownloadState.QUEUED -> Text(
                            stringResource(R.string.download_queued),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DownloadState.DOWNLOADING -> {
                            val progress = record.progress
                            if (progress != null) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                )
                                Text(
                                    stringResource(R.string.downloading_percent, (progress * 100).toInt()),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 3.dp))
                                Text(
                                    stringResource(R.string.downloading),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        DownloadState.DONE -> {
                            val size = maxOf(record.bytesDownloaded, record.totalBytes)
                            if (size > 0) Text(
                                Formatter.formatShortFileSize(context, size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DownloadState.FAILED -> Text(
                            stringResource(if (record.permissionDenied) R.string.download_permission else R.string.download_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                when (record.state) {
                    DownloadState.QUEUED, DownloadState.DOWNLOADING -> TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.cancel))
                    }
                    DownloadState.DONE -> {
                        TextButton(onClick = onOpen) { Text(stringResource(R.string.download_open)) }
                        TextButton(onClick = onDelete) { Text(stringResource(R.string.download_delete)) }
                    }
                    DownloadState.FAILED -> {
                        if (record.sourceUrl.isNotBlank()) TextButton(onClick = onRetry) {
                            Text(stringResource(R.string.download_retry))
                        }
                        TextButton(onClick = onRemove) { Text(stringResource(R.string.download_remove)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadThumbnail(record: DownloadRecord, modifier: Modifier) {
    val localUri = record.localUri?.takeIf { it.isNotBlank() }
    val shape = RoundedCornerShape(14.dp)
    if (record.state == DownloadState.DONE && record.isImage && localUri != null) {
        AsyncImage(
            model = localUri,
            contentDescription = null,
            modifier = modifier.clip(shape),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (record.isVideo) Icons.Filled.PlayArrow else Icons.Filled.KeyboardArrowDown,
                null,
                Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun stateOrder(state: DownloadState): Int = when (state) {
    DownloadState.DOWNLOADING -> 0
    DownloadState.QUEUED -> 1
    DownloadState.FAILED -> 2
    DownloadState.DONE -> 3
}
