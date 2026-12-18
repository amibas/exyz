package net.exyz.app.ui.downloads

import android.Manifest
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadPoolKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.model.Blacklist
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.state.DownloadFilter
import net.exyz.app.ui.media.ImageViewer

private data class DownloadPoolGroup(
    val site: Site,
    val poolId: Long,
    val name: String?,
    val records: List<DownloadRecord>,
    val startPostId: Long,
    val matchCount: Int,
)

@Composable
internal fun DownloadsScreen(
    site: Site,
    filter: DownloadFilter,
    safeOnly: Boolean,
    rules: Blacklist,
    snackbar: SnackbarHostState,
    onOpenDetails: (DownloadRecord) -> Unit,
    onOpenPool: (Long, Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allRecords by Downloads.records.collectAsStateWithLifecycle()
    val speeds by Downloads.speeds.collectAsStateWithLifecycle()
    val siteRecords = remember(allRecords, site) {
        allRecords.values.filter { it.siteValue == site }
    }
    val list = rememberLazyListState()
    LaunchedEffect(filter) { list.scrollToItem(0) }
    val singles = remember(siteRecords, filter) {
        siteRecords.filter { it.poolId == null && filter.matches(it) }
            .sortedWith(compareBy<DownloadRecord> { stateOrder(it.state) }.thenByDescending { it.updatedAt })
    }
    val pools = remember(siteRecords) {
        siteRecords.filter { it.poolId != null }.groupBy { it.poolId!! }.toSortedMap()
            .mapValues { (_, items) -> items.sortedWith(
                compareBy<DownloadRecord> { it.poolPosition ?: Int.MAX_VALUE }.thenBy { it.createdAt },
            ) }
    }
    val poolGroups = remember(pools, filter) {
        pools.mapNotNull { (poolId, records) ->
            val matches = if (filter.active) records.filter(filter::matches) else records
            val start = matches.firstOrNull { it.state == DownloadState.DONE } ?: matches.firstOrNull()
                ?: return@mapNotNull null
            DownloadPoolGroup(
                site = site,
                poolId = poolId,
                name = records.firstNotNullOfOrNull { it.poolName?.takeIf(String::isNotBlank) },
                records = records,
                startPostId = start.postId,
                matchCount = matches.size,
            )
        }
    }
    val openFailed = stringResource(R.string.download_open_failed)
    var deleteTarget by remember { mutableStateOf<DownloadRecord?>(null) }
    var deletePoolTarget by remember { mutableStateOf<DownloadPoolGroup?>(null) }
    var pendingRetry by remember { mutableStateOf<DownloadKey?>(null) }
    var viewingRecord by remember { mutableStateOf<DownloadRecord?>(null) }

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

    fun mediaAllowed(record: DownloadRecord): Boolean = record.passesContentFilter(safeOnly, rules)

    fun openExternal(record: DownloadRecord) {
        if (!mediaAllowed(record)) return
        if (!Downloads.open(context, record)) {
            scope.launch { snackbar.showSnackbar(openFailed) }
        }
    }

    fun open(record: DownloadRecord) {
        if (!mediaAllowed(record)) return
        if (record.state == DownloadState.DONE && record.isImage && !record.localUri.isNullOrBlank()) {
            viewingRecord = record
        } else {
            openExternal(record)
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Downloads.sync(context) }
    }

    if (singles.isEmpty() && poolGroups.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    null,
                    Modifier.size(52.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(if (filter.active) R.string.download_no_matches else R.string.download_empty_title),
                    style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(if (filter.active) R.string.download_change_filters else R.string.download_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    } else {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val sections = listOf(
                (setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING)) to R.string.download_section_active,
                setOf(DownloadState.DONE) to R.string.download_section_done,
                setOf(DownloadState.FAILED) to R.string.download_section_failed,
            )
            if (poolGroups.isNotEmpty()) {
                item(key = "header_pools") {
                    Text(
                        stringResource(R.string.download_pools),
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(poolGroups, key = { "pool_${it.site.id}_${it.poolId}" }) { group ->
                    DownloadPoolRow(
                        group = group,
                        speed = group.records.sumOf { speeds[it.key] ?: 0L },
                        onOpen = { onOpenPool(group.poolId, group.startPostId) },
                        onDelete = { deletePoolTarget = group },
                    )
                }
            }
            for ((states, title) in sections) {
                val section = singles.filter { it.state in states }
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
                        mediaAllowed = mediaAllowed(record),
                        speed = speeds[record.key] ?: 0L,
                        onDetails = { onOpenDetails(record) },
                        onCancel = { scope.launch(Dispatchers.IO) { Downloads.cancel(context, record.key) } },
                        onRetry = { retry(record) },
                        onRemove = { scope.launch(Dispatchers.IO) { Downloads.delete(context, record.key) } },
                        onOpen = { open(record) },
                        onOpenExternal = { openExternal(record) },
                        onDelete = { deleteTarget = record },
                    )
                }
            }
        }
    }

    viewingRecord?.takeIf { mediaAllowed(it) }?.let { record ->
        val viewerPost = remember(record) { record.toViewerPost() }
        Dialog(
            onDismissRequest = { viewingRecord = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            ImageViewer(
                post = viewerPost,
                quality = ImageQuality.ORIGINAL,
                localUri = Downloads.displayUri(context, record),
                close = { viewingRecord = null },
            )
        }
    }

    deletePoolTarget?.let { target ->
        val title = target.name?.replace('_', ' ') ?: stringResource(R.string.artwork_pool_id, target.poolId)
        AlertDialog(
            onDismissRequest = { deletePoolTarget = null },
            title = { Text(stringResource(R.string.download_delete_title)) },
            text = { Text(stringResource(R.string.download_delete_pool_message, title)) },
            confirmButton = {
                TextButton({
                    deletePoolTarget = null
                    scope.launch(Dispatchers.IO) {
                        Downloads.deletePool(context, DownloadPoolKey(target.site, target.poolId))
                    }
                }) { Text(stringResource(R.string.download_delete)) }
            },
            dismissButton = {
                TextButton({ deletePoolTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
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
private fun DownloadPoolRow(group: DownloadPoolGroup, speed: Long, onOpen: () -> Unit, onDelete: () -> Unit) {
    val title = group.name?.replace('_', ' ') ?: stringResource(R.string.artwork_pool_id, group.poolId)
    val done = group.records.count { it.state == DownloadState.DONE }
    val summary = if (group.matchCount < group.records.size) {
        stringResource(R.string.download_pool_matches, group.matchCount, group.records.size)
    } else stringResource(R.string.download_pool_summary, done, group.records.size)
    val speedLabel = downloadSpeedLabel(speed)
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (speedLabel != null) "$summary · $speedLabel" else summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.more_actions))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.download_view)) },
                        onClick = {
                            menuOpen = false
                            onOpen()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.download_delete)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    record: DownloadRecord,
    mediaAllowed: Boolean,
    speed: Long,
    onDetails: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
    onOpenExternal: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val title = record.artists.joinToString(", ").ifBlank { stringResource(R.string.post, record.postId) }
    val speedLabel = downloadSpeedLabel(speed)
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .combinedClickable(onClick = onDetails, onLongClick = { menuOpen = true })
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DownloadThumbnail(record, mediaAllowed, Modifier.size(60.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                val text = stringResource(R.string.downloading_percent, (progress * 100).toInt())
                                Text(
                                    if (speedLabel != null) "$text · $speedLabel" else text,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 3.dp))
                                val text = stringResource(R.string.downloading)
                                Text(
                                    if (speedLabel != null) "$text · $speedLabel" else text,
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
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.more_actions))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        when (record.state) {
                            DownloadState.DONE -> {
                                if (mediaAllowed) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_view)) },
                                        onClick = {
                                            menuOpen = false
                                            onOpen()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_open_external)) },
                                        onClick = {
                                            menuOpen = false
                                            onOpenExternal()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.download_view_details)) },
                                    onClick = {
                                        menuOpen = false
                                        onDetails()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.download_delete)) },
                                    onClick = {
                                        menuOpen = false
                                        onDelete()
                                    },
                                )
                            }
                            DownloadState.FAILED -> {
                                if (record.sourceUrl.isNotBlank()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_retry)) },
                                        onClick = {
                                            menuOpen = false
                                            onRetry()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.download_view_details)) },
                                    onClick = {
                                        menuOpen = false
                                        onDetails()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.download_remove)) },
                                    onClick = {
                                        menuOpen = false
                                        onRemove()
                                    },
                                )
                            }
                            DownloadState.QUEUED, DownloadState.DOWNLOADING -> {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.download_view_details)) },
                                    onClick = {
                                        menuOpen = false
                                        onDetails()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.cancel)) },
                                    onClick = {
                                        menuOpen = false
                                        onCancel()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun downloadSpeedLabel(speed: Long): String? {
    if (speed <= 0L) return null
    val context = LocalContext.current
    val formatted = remember(context, speed) { Formatter.formatShortFileSize(context, speed) }
    return stringResource(R.string.download_speed, formatted)
}

@Composable
private fun DownloadThumbnail(record: DownloadRecord, mediaAllowed: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val localUri = if (mediaAllowed) Downloads.displayUri(context, record) else null
    val shape = MaterialTheme.shapes.small
    if (mediaAllowed && record.state == DownloadState.DONE && localUri != null) {
        when {
            record.isImage -> AsyncImage(
                model = localUri,
                contentDescription = null,
                modifier = modifier.clip(shape),
                contentScale = ContentScale.Crop,
            )
            record.isVideo -> VideoThumbnail(localUri, modifier.clip(shape))
            else -> DownloadThumbnailPlaceholder(record, modifier.clip(shape))
        }
    } else {
        DownloadThumbnailPlaceholder(record, modifier.clip(shape))
    }
}

@Composable
private fun VideoThumbnail(localUri: String, modifier: Modifier) {
    val context = LocalContext.current
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, localUri) {
        value = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                val uri = Uri.parse(localUri)
                if (uri.scheme.equals("file", ignoreCase = true)) {
                    retriever.setDataSource(uri.path)
                } else {
                    retriever.setDataSource(context, uri)
                }
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.asImageBitmap()
            } catch (_: Exception) {
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }
    }
    val frame = thumbnail
    if (frame != null) {
        Image(
            bitmap = frame,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DownloadThumbnailPlaceholder(record: DownloadRecord, modifier: Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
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

private fun DownloadRecord.toViewerPost(): Post = Post(
    id = postId,
    preview = "",
    sample = "",
    original = "",
    video = "",
    ext = ext,
    width = 0,
    height = 0,
    score = 0,
    favorites = 0,
    rating = rating?.trim().orEmpty(),
    artists = artists,
    tags = tags,
    description = "",
    favorited = false,
    site = siteValue,
)

private fun stateOrder(state: DownloadState): Int = when (state) {
    DownloadState.DOWNLOADING -> 0
    DownloadState.QUEUED -> 1
    DownloadState.FAILED -> 2
    DownloadState.DONE -> 3
}
