package net.exyz.app.ui.downloads

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadSelection
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Site

@Composable
internal fun RedactedDownloads(
    site: Site,
    records: Map<DownloadKey, DownloadRecord>,
    coordinator: DownloadCoordinator?,
    snackbar: SnackbarHostState,
    preferenceStatus: (@Composable () -> Unit)?,
) {
    // Each owner can be removed independently, even when several share one file.
    val selections = remember(site, records) {
        buildList {
            for ((key, record) in records) {
                if (key.site != site.id) continue
                if (record.standalone) add(DownloadSelection.Single(key))
                for (pool in record.memberships) add(DownloadSelection.Pool(key, pool.poolId))
            }
        }
    }
    val context = LocalContext.current
    val removeFailed by rememberUpdatedState(stringResource(R.string.download_remove_failed))
    val scope = rememberCoroutineScope()
    var deleting by remember(site) { mutableStateOf<DownloadSelection?>(null) }
    fun remove(selection: DownloadSelection, cancel: Boolean) {
        if (coordinator == null) return
        scope.launch {
            val removed = withContext(Dispatchers.IO) {
                if (cancel) coordinator.cancel(selection) else coordinator.delete(selection)
            }
            if (!removed) snackbar.showSnackbar(removeFailed)
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(
                stringResource(R.string.download_hidden),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (preferenceStatus != null) item { preferenceStatus() }
        if (selections.isEmpty()) item {
            Text(stringResource(R.string.download_empty_title), style = MaterialTheme.typography.titleMedium)
        }
        itemsIndexed(selections) { index, selection ->
            val record = records.getValue(selection.key)
            val title = stringResource(R.string.download_number, index + 1)
            val status = when (record.state) {
                DownloadState.QUEUED -> stringResource(R.string.download_queued)
                DownloadState.DOWNLOADING -> record.progress?.let {
                    stringResource(R.string.downloading_percent, (it * 100).toInt())
                } ?: stringResource(R.string.downloading)
                DownloadState.FAILED -> stringResource(R.string.download_section_failed)
                DownloadState.DONE -> {
                    val size = maxOf(record.bytesDownloaded, record.totalBytes)
                    if (size > 0) stringResource(R.string.download_status_done_with_size, Formatter.formatShortFileSize(context, size))
                    else stringResource(R.string.download_status_done)
                }
            }
            val active = record.state == DownloadState.QUEUED || record.state == DownloadState.DOWNLOADING
            val action = stringResource(if (active) R.string.cancel else R.string.download_delete)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(
                        onClick = { if (active) remove(selection, cancel = true) else deleting = selection },
                        modifier = Modifier.semantics { contentDescription = "$action, $title" },
                    ) { Text(action) }
                }
            }
        }
    }
    deleting?.let { selection ->
        val index = selections.indexOf(selection)
        if (index < 0) return@let
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.download_delete_title)) },
            text = { Text(stringResource(R.string.download_delete_pool_message, stringResource(R.string.download_number, index + 1))) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    remove(selection, cancel = false)
                }) { Text(stringResource(R.string.download_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
