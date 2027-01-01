package net.exyz.app.ui.downloads

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadExportResult
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadPoolKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.asSingle
import net.exyz.app.data.inPool
import net.exyz.app.data.passesContentFilter
import net.exyz.app.data.DownloadSelection
import net.exyz.app.data.selection
import net.exyz.app.data.loadStoredOfflineNotes
import net.exyz.app.data.runOfflineNotesRefresh
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.Note
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.data.inPoolOrder
import net.exyz.app.ui.pools.isReadablePoolPage
import net.exyz.app.ui.pools.resolveDownloadedPoolPost
import net.exyz.app.state.DownloadFilter
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import net.exyz.app.ui.media.ImageViewer

internal data class DownloadPoolGroup(
    val site: Site,
    val poolId: Long,
    val name: String?,
    val records: List<DownloadRecord>,
    val matchCount: Int,
)

internal data class DownloadNoteActions(
    val refreshPost: suspend (DownloadRecord) -> OfflineNotesRefreshResult = {
        OfflineNotesRefreshResult()
    },
    val refreshPool: suspend (DownloadPoolKey) -> OfflineNotesRefreshResult = {
        OfflineNotesRefreshResult()
    },
    val loadOfflineNotes: (suspend (Long) -> List<Note>?)? = null,
    val showNotes: Boolean? = null,
    val onToggleShowNotes: ((Boolean) -> Unit)? = null,
)

private sealed interface ExportTarget {
    data class File(val selection: DownloadSelection) : ExportTarget
    data class Pool(val key: DownloadPoolKey) : ExportTarget
}

@Composable
internal fun DownloadsScreen(
    site: Site,
    downloadCoordinator: DownloadCoordinator,
    filter: DownloadFilter,
    policy: PoolReadingPolicy,
    snackbar: SnackbarHostState,
    onOpenDetails: (DownloadRecord) -> Unit,
    onOpenPool: (Long, Long) -> Unit,
    readingProgress: Map<Long, ReadingProgress> = emptyMap(),
    noteActions: DownloadNoteActions = DownloadNoteActions(),
    accessCurrent: () -> Boolean = { !policy.siteAccessDenied },
    preferenceStatus: (@Composable () -> Unit)? = null,
) {
    val records by downloadCoordinator.records.collectAsStateWithLifecycle()
    val speeds = if (policy.siteAccessDenied) emptyMap() else {
        LaunchedEffect(downloadCoordinator) { withContext(Dispatchers.IO) { downloadCoordinator.sync() } }
        downloadCoordinator.speeds.collectAsStateWithLifecycle().value
    }
    DownloadsScreenContent(
        site,
        filter,
        policy,
        snackbar,
        onOpenDetails,
        onOpenPool,
        readingProgress,
        records,
        speeds,
        downloadCoordinator = downloadCoordinator,
        noteActions = noteActions,
        accessCurrent = accessCurrent,
        preferenceStatus = preferenceStatus,
    )
}

@Composable
internal fun DownloadsScreenContent(
    site: Site,
    filter: DownloadFilter,
    policy: PoolReadingPolicy,
    snackbar: SnackbarHostState,
    onOpenDetails: (DownloadRecord) -> Unit,
    onOpenPool: (Long, Long) -> Unit,
    readingProgress: Map<Long, ReadingProgress>,
    allRecords: Map<DownloadKey, DownloadRecord>,
    speeds: Map<DownloadKey, Long>,
    downloadCoordinator: DownloadCoordinator? = null,
    noteActions: DownloadNoteActions = DownloadNoteActions(),
    displayUri: ((DownloadRecord) -> String?)? = null,
    accessCurrent: () -> Boolean = { !policy.siteAccessDenied },
    preferenceStatus: (@Composable () -> Unit)? = null,
) {
    if (policy.siteAccessDenied) {
        RedactedDownloads(site, allRecords, downloadCoordinator, snackbar, preferenceStatus)
        return
    }
    val onRefreshNotes = noteActions.refreshPost
    val onRefreshPoolNotes = noteActions.refreshPool
    val loadOfflineNotes = noteActions.loadOfflineNotes
    val showNotes = noteActions.showNotes
    val onToggleShowNotes = noteActions.onToggleShowNotes
    val context = LocalContext.current
    val resolveDisplayUri: (DownloadRecord) -> String? = remember(downloadCoordinator, displayUri) {
        displayUri ?: downloadCoordinator?.let { it::displayUri } ?: DownloadRecord::localUri
    }
    val resources = LocalResources.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val siteRecords = remember(allRecords, site) {
        allRecords.values.filter { it.site == site.id }
    }
    val list = rememberLazyListState()
    LaunchedEffect(filter) { list.scrollToItem(0) }
    val singles = remember(siteRecords, filter) {
        siteRecords.mapNotNull { it.asSingle() }.filter(filter::matches)
            .sortedWith(compareBy<DownloadRecord> { stateOrder(it.state) }.thenByDescending { it.updatedAt })
    }
    val pools = remember(siteRecords) {
        siteRecords.flatMap { record -> record.memberships.mapNotNull { record.inPool(it.poolId) } }
            .groupBy { it.poolId!! }.toSortedMap()
            .mapValues { (_, items) -> items.inPoolOrder() }
    }
    val poolGroups = remember(pools, filter) {
        pools.mapNotNull { (poolId, records) ->
            val matches = if (filter.active) records.filter(filter::matches) else records
            if (matches.isEmpty()) return@mapNotNull null
            DownloadPoolGroup(
                site = site,
                poolId = poolId,
                name = records.firstNotNullOfOrNull { it.poolName?.takeIf(String::isNotBlank) },
                records = records,
                matchCount = matches.size,
            )
        }
    }
    val openFailed = stringResource(R.string.download_open_failed)
    var deleteTarget by remember { mutableStateOf<DownloadRecord?>(null) }
    var deletePoolTarget by remember { mutableStateOf<DownloadPoolGroup?>(null) }
    var pendingRetry by remember(policy) { mutableStateOf<DownloadKey?>(null) }
    var pendingPoolRetry by remember(policy) { mutableStateOf<DownloadPoolKey?>(null) }
    var detailsPoolId by rememberSaveable(site.id) { mutableStateOf<Long?>(null) }
    var requestedPool by remember(pools, filter, policy) {
        mutableStateOf<Long?>(null)
    }
    fun selectPoolPost(poolId: Long): Long? {
        val records = pools[poolId].orEmpty()
        return resolveDownloadedPoolPost(
            if (filter.active) records.filter(filter::matches) else records,
            readingProgress[poolId].takeUnless { filter.active },
            policy,
            fileReadable = { resolveDisplayUri(it) != null },
        )
    }
    LaunchedEffect(requestedPool, resolveDisplayUri) {
        val poolId = requestedPool ?: return@LaunchedEffect
        val start = withContext(Dispatchers.IO) { selectPoolPost(poolId) }
        requestedPool = null
        if (!accessCurrent()) return@LaunchedEffect
        if (start != null) onOpenPool(poolId, start) else detailsPoolId = poolId
    }
    var viewingRecord by remember { mutableStateOf<DownloadRecord?>(null) }
    var pendingExport by remember(policy) { mutableStateOf<ExportTarget?>(null) }
    var showExportPermissionRationale by remember(policy) { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val exportEnabled = !exporting && pendingExport == null
    val storagePermission = Manifest.permission.WRITE_EXTERNAL_STORAGE

    fun showExportPermissionDenied(showSettings: Boolean = false) {
        scope.launch {
            val result = snackbar.showSnackbar(
                message = resources.getString(R.string.download_export_permission_denied),
                actionLabel = if (showSettings) resources.getString(R.string.settings) else null,
                withDismissAction = showSettings,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                activity?.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            }
        }
    }

    fun mediaAllowed(record: DownloadRecord): Boolean = !policy.siteAccessDenied &&
        record.postId !in policy.revokedIds && record.postId !in policy.deniedIds &&
        record.passesContentFilter(policy.safe, policy.rules, policy.blockAuthors)

    fun export(target: ExportTarget, onPermissionRequired: () -> Unit) {
        if (exporting || !accessCurrent()) return
        if (target is ExportTarget.File) {
            val selection = target.selection
            val record = allRecords[selection.key] ?: return
            if (!mediaAllowed(record)) return
            if (selection is DownloadSelection.Single && !record.standalone ||
                selection is DownloadSelection.Pool && record.inPool(selection.poolId) == null) return
        }
        val coordinator = downloadCoordinator ?: return
        exporting = true
        scope.launch {
            val result = try {
                when (target) {
                    is ExportTarget.File -> coordinator.exportDownload(target.selection) { accessCurrent() && mediaAllowed(it) }
                    is ExportTarget.Pool -> coordinator.exportPool(target.key) { accessCurrent() && mediaAllowed(it) }
                }
            } finally {
                exporting = false
            }
            if (!accessCurrent()) return@launch
            when (result) {
                DownloadExportResult.PermissionDenied -> onPermissionRequired()
                is DownloadExportResult.Copies -> snackbar.showSnackbar(result.message(context))
            }
        }
    }

    val exportPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = pendingExport
        pendingExport = null
        if (target != null && accessCurrent()) {
            if (granted) {
                export(target) { showExportPermissionDenied() }
            } else {
                showExportPermissionDenied(activity?.shouldShowRequestPermissionRationale(storagePermission) == false)
            }
        }
    }

    fun requestExport(target: ExportTarget) {
        if (pendingExport != null) return
        export(target) {
            pendingExport = target
            if (activity?.shouldShowRequestPermissionRationale(storagePermission) == true) {
                showExportPermissionRationale = true
            } else {
                exportPermissionLauncher.launch(storagePermission)
            }
        }
    }

    fun exportFile(record: DownloadRecord) = requestExport(ExportTarget.File(record.selection()))

    fun exportPool(site: Site, poolId: Long) = requestExport(ExportTarget.Pool(DownloadPoolKey(site, poolId)))

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val key = pendingRetry
        val pool = pendingPoolRetry
        pendingRetry = null
        pendingPoolRetry = null
        val coordinator = downloadCoordinator ?: return@rememberLauncherForActivityResult
        if (!accessCurrent()) return@rememberLauncherForActivityResult
        if (pool != null) scope.launch(Dispatchers.IO) {
            // Missing permission is recorded as permission-denied by the engine.
            if (accessCurrent()) coordinator.retryPoolFailed(pool.site, pool.poolId)
        } else if (key != null) scope.launch(Dispatchers.IO) {
            if (!accessCurrent()) return@launch
            if (granted) coordinator.retry(key) else coordinator.permissionDenied(key)
        }
    }

    fun retry(record: DownloadRecord) {
        if (!accessCurrent()) return
        val coordinator = downloadCoordinator ?: return
        if (coordinator.needsStoragePermission(record.location)) {
            pendingRetry = record.key
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch(Dispatchers.IO) { if (accessCurrent()) coordinator.retry(record.key) }
        }
    }

    fun retryPoolFailed(site: Site, poolId: Long, records: List<DownloadRecord>) {
        if (!accessCurrent()) return
        val coordinator = downloadCoordinator ?: return
        val needsPermission = records.any { record ->
            record.state == DownloadState.FAILED &&
                record.sourceUrl.startsWith("https://", ignoreCase = true) &&
                coordinator.needsStoragePermission(record.location)
        }
        if (needsPermission) {
            pendingPoolRetry = DownloadPoolKey(site, poolId)
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch(Dispatchers.IO) { if (accessCurrent()) coordinator.retryPoolFailed(site, poolId) }
        }
    }

    fun openExternal(record: DownloadRecord) {
        if (!accessCurrent() || !mediaAllowed(record)) return
        scope.launch {
            if (downloadCoordinator?.open(record, accessCurrent) != true && accessCurrent()) snackbar.showSnackbar(openFailed)
        }
    }

    fun share(record: DownloadRecord) {
        if (!accessCurrent() || !mediaAllowed(record)) return
        scope.launch {
            if (downloadCoordinator?.share(record, accessCurrent) != true && accessCurrent()) {
                snackbar.showSnackbar(resources.getString(R.string.download_share_failed))
            }
        }
    }

    fun refreshNotes(action: suspend () -> OfflineNotesRefreshResult) {
        scope.launch {
            if (!accessCurrent()) return@launch
            val result = runOfflineNotesRefresh(action)
            if (accessCurrent()) snackbar.showSnackbar(result.message(context))
        }
    }

    fun open(record: DownloadRecord) {
        if (!accessCurrent() || !mediaAllowed(record)) return
        if (record.isCompletedImage && !record.localUri.isNullOrBlank()) {
            viewingRecord = record
        } else {
            openExternal(record)
        }
    }

    val detailsId = detailsPoolId
    val detailsRecords = detailsId?.let { pools[it] }.orEmpty()
    LaunchedEffect(detailsId, detailsRecords.isEmpty()) {
        if (detailsId != null && detailsRecords.isEmpty()) detailsPoolId = null
    }

    if (detailsId != null && detailsRecords.isNotEmpty()) {
        val detailsTitle = detailsRecords.firstNotNullOfOrNull { it.poolName?.takeIf(String::isNotBlank) }
            ?.replace('_', ' ')
            ?: stringResource(R.string.artwork_pool_id, detailsId)
        val startPostId by key(detailsRecords, filter, policy, readingProgress) {
            produceState<Long?>(null, resolveDisplayUri) {
                value = withContext(Dispatchers.IO) { selectPoolPost(detailsId) }
            }
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = { detailsPoolId = null },
        )
        PoolDownloadDetailsView(
            title = detailsTitle,
            records = detailsRecords,
            speeds = speeds,
            mediaAllowed = ::mediaAllowed,
            onBack = { detailsPoolId = null },
            onReadPool = startPostId?.let { { requestedPool = detailsId } },
            onRetryAllFailed = { retryPoolFailed(site, detailsId, detailsRecords) },
            onExportPool = { exportPool(site, detailsId) },
            onExport = ::exportFile,
            exportEnabled = exportEnabled,
            onShare = ::share,
            onRetry = ::retry,
            onCancel = { record ->
                downloadCoordinator?.let { coordinator -> scope.launch(Dispatchers.IO) { coordinator.cancel(DownloadSelection.Pool(record.key, detailsId)) } }
            },
            onOpen = ::open,
            onOpenExternal = ::openExternal,
            onDetails = { if (accessCurrent()) onOpenDetails(it) },
            onDelete = { deleteTarget = it },
            onRefreshNotes = { record -> refreshNotes { onRefreshNotes(record) } },
            onRefreshPoolNotes = { refreshNotes { onRefreshPoolNotes(DownloadPoolKey(site, detailsId)) } },
            resolveDisplayUri = resolveDisplayUri,
        )
    } else if (singles.isEmpty() && poolGroups.isEmpty()) {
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
                    // Ignore progress ticks on unfinished downloads. Opening still rechecks file access.
                    val completed = group.records.filter { it.state == DownloadState.DONE }
                    val canRead by key(completed, filter, policy, resolveDisplayUri) {
                        produceState<Boolean?>(null) {
                            value = withContext(Dispatchers.IO) {
                                completed.any {
                                    (!filter.active || filter.matches(it)) && it.isReadablePoolPage(policy) &&
                                        resolveDisplayUri(it) != null
                                }
                            }
                        }
                    }
                    DownloadPoolRow(
                        group = group,
                        canRead = canRead,
                        speed = group.records.sumOf { speeds[it.key] ?: 0L },
                        onOpen = { requestedPool = group.poolId },
                        onRetryFailed = { retryPoolFailed(group.site, group.poolId, group.records) },
                        onViewDetails = { detailsPoolId = group.poolId },
                        onExport = { exportPool(group.site, group.poolId) },
                        exportEnabled = exportEnabled,
                        mediaAllowed = ::mediaAllowed,
                        onDelete = { deletePoolTarget = group },
                        onRefreshNotes = {
                            refreshNotes { onRefreshPoolNotes(DownloadPoolKey(group.site, group.poolId)) }
                        },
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
                        onDetails = { if (accessCurrent()) onOpenDetails(record) },
                        onCancel = { downloadCoordinator?.let { coordinator -> scope.launch(Dispatchers.IO) { coordinator.cancel(DownloadSelection.Single(record.key)) } } },
                        onRetry = { retry(record) },
                        onRemove = { downloadCoordinator?.let { coordinator -> scope.launch(Dispatchers.IO) { coordinator.delete(DownloadSelection.Single(record.key)) } } },
                        onOpen = { open(record) },
                        onOpenExternal = { openExternal(record) },
                        onShare = { share(record) },
                        onExport = { exportFile(record) },
                        exportEnabled = exportEnabled,
                        onDelete = { deleteTarget = record },
                        onRefreshNotes = { refreshNotes { onRefreshNotes(record) } },
                        resolveDisplayUri = resolveDisplayUri,
                    )
                }
            }
        }
    }

    if (showExportPermissionRationale) {
        val dismissRationale = {
            showExportPermissionRationale = false
            pendingExport = null
        }
        AlertDialog(
            onDismissRequest = dismissRationale,
            title = { Text(stringResource(R.string.download_export)) },
            text = { Text(stringResource(R.string.download_export_permission_rationale)) },
            confirmButton = {
                TextButton(onClick = {
                    showExportPermissionRationale = false
                    if (accessCurrent()) exportPermissionLauncher.launch(storagePermission) else pendingExport = null
                }) { Text(stringResource(R.string.download_export_permission_continue)) }
            },
            dismissButton = {
                TextButton(onClick = dismissRationale) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    viewingRecord?.let { initial ->
        val record = allRecords[initial.key]
        if (record == null || !mediaAllowed(record)) {
            SideEffect { viewingRecord = null }
        } else {
            DownloadedImageViewer(
                record = record,
                resolveDisplayUri = resolveDisplayUri,
                loadOfflineNotes = loadOfflineNotes ?: { null },
                refreshNotes = { onRefreshNotes(record) },
                showNotesOverride = showNotes,
                onToggleShowNotes = onToggleShowNotes,
                onClose = { viewingRecord = null },
            )
        }
    }

    deletePoolTarget?.let { target ->
        val title = target.name?.replace('_', ' ') ?: stringResource(R.string.artwork_pool_id, target.poolId)
        val retained = target.records.filter { record ->
            record.standalone || record.memberships.any { it.poolId != target.poolId }
        }.joinToString(", ") { it.filename }
        AlertDialog(
            onDismissRequest = { deletePoolTarget = null },
            title = { Text(stringResource(R.string.download_delete_title)) },
            text = {
                val message = stringResource(R.string.download_delete_pool_message, title)
                Text(if (retained.isEmpty()) message else "$message\n\n${stringResource(R.string.download_delete_pool_retained, retained)}")
            },
            confirmButton = {
                TextButton({
                    deletePoolTarget = null
                    downloadCoordinator?.let { coordinator ->
                        scope.launch(Dispatchers.IO) {
                            coordinator.deletePool(DownloadPoolKey(target.site, target.poolId))
                        }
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
                    downloadCoordinator?.let { coordinator ->
                        scope.launch(Dispatchers.IO) { coordinator.delete(target.selection()) }
                    }
                }) { Text(stringResource(R.string.download_delete)) }
            },
            dismissButton = {
                TextButton({ deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

internal fun OfflineNotesRefreshResult.message(context: Context): String = when {
    updated > 0 && failed > 0 -> context.resources.getQuantityString(
        R.plurals.download_notes_refresh_partial,
        total,
        updated,
        total,
    )
    updated > 0 -> context.resources.getQuantityString(
        R.plurals.download_notes_refreshed,
        updated,
        updated,
    )
    failed > 0 -> context.getString(R.string.download_notes_refresh_failed)
    else -> context.getString(R.string.download_notes_refresh_none)
}

private fun DownloadExportResult.Copies.message(context: Context): String = when {
    exported == 0 && failed > 0 -> context.getString(R.string.download_export_failed)
    exported == 0 -> context.getString(R.string.download_export_empty)
    failed > 0 || unavailable > 0 -> {
        val total = exported + failed + unavailable
        context.resources.getQuantityString(R.plurals.download_export_partial, total, exported, total)
    }
    else -> context.resources.getQuantityString(R.plurals.download_export_success, exported, exported)
}

private fun List<DownloadRecord>.canExportPool(mediaAllowed: (DownloadRecord) -> Boolean): Boolean =
    any { it.isCompletedPrivate && mediaAllowed(it) }

@Composable
internal fun DownloadPoolRow(
    group: DownloadPoolGroup,
    speed: Long,
    canRead: Boolean?,
    onOpen: () -> Unit,
    onViewDetails: () -> Unit,
    onRetryFailed: () -> Unit,
    onExport: () -> Unit,
    exportEnabled: Boolean,
    onDelete: () -> Unit,
    mediaAllowed: (DownloadRecord) -> Boolean,
    onRefreshNotes: () -> Unit = {},
) {
    val action = stringResource(when (canRead) {
        true -> R.string.open_reader
        false -> R.string.download_view_details
        null -> R.string.download_open
    })
    val title = group.name?.replace('_', ' ') ?: stringResource(R.string.artwork_pool_id, group.poolId)
    val done = group.records.count { it.state == DownloadState.DONE }
    val failed = group.records.count { it.state == DownloadState.FAILED }
    val total = group.records.size
    val summary = when {
        failed > 0 -> pluralStringResource(R.plurals.download_pool_summary_failed, failed, done, total, failed)
        group.matchCount < total -> pluralStringResource(R.plurals.download_pool_matches, total, group.matchCount, total)
        else -> pluralStringResource(R.plurals.download_pool_summary, done, done, total)
    }
    val speedLabel = downloadSpeedLabel(speed)
    val pausedReason = remember(group.records) {
        val active = group.records.filter { it.state == DownloadState.DOWNLOADING }
        if (active.isNotEmpty() && active.all { it.pauseReason != null }) {
            active.firstNotNullOfOrNull { it.pauseReason }
        } else {
            null
        }
    }
    val pausedLabel = pausedReason?.let { downloadPauseLabel(it) }
    val statusLine = when {
        speedLabel != null -> "$summary · $speedLabel"
        pausedLabel != null -> "$summary · $pausedLabel"
        else -> summary
    }
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = action, role = Role.Button, onClick = onOpen)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        statusLine,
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
                        if (failed > 0) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_pool_retry_failed_action)) },
                                onClick = {
                                    menuOpen = false
                                    onRetryFailed()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.download_view_details)) },
                            onClick = {
                                menuOpen = false
                                onViewDetails()
                            },
                        )
                        if (group.records.any(DownloadRecord::isCompletedImage)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_refresh_notes)) },
                                onClick = {
                                    menuOpen = false
                                    onRefreshNotes()
                                },
                            )
                        }
                        if (group.records.canExportPool(mediaAllowed)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_export)) },
                                enabled = exportEnabled,
                                onClick = {
                                    menuOpen = false
                                    onExport()
                                },
                            )
                        }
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
            if (failed > 0) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onRetryFailed) {
                        Text(stringResource(R.string.download_pool_retry_failed, failed))
                    }
                    TextButton(onClick = onViewDetails) {
                        Text(stringResource(R.string.download_view_details))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PoolDownloadDetailsView(
    title: String,
    records: List<DownloadRecord>,
    speeds: Map<DownloadKey, Long>,
    mediaAllowed: (DownloadRecord) -> Boolean,
    onBack: () -> Unit,
    onReadPool: (() -> Unit)?,
    onRetryAllFailed: () -> Unit,
    onExportPool: () -> Unit,
    onExport: (DownloadRecord) -> Unit,
    exportEnabled: Boolean,
    onShare: (DownloadRecord) -> Unit,
    onRetry: (DownloadRecord) -> Unit,
    onCancel: (DownloadRecord) -> Unit,
    onOpen: (DownloadRecord) -> Unit,
    onOpenExternal: (DownloadRecord) -> Unit,
    onDetails: (DownloadRecord) -> Unit,
    onDelete: (DownloadRecord) -> Unit,
    onRefreshNotes: (DownloadRecord) -> Unit = {},
    onRefreshPoolNotes: () -> Unit = {},
    resolveDisplayUri: (DownloadRecord) -> String? = { it.localUri },
) {
    val failed = records.count { it.state == DownloadState.FAILED }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.download_pool_details_title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(onClick = { onReadPool?.invoke() }, enabled = onReadPool != null) {
                Text(stringResource(R.string.download_pool_read))
            }
            if (failed > 0) {
                TextButton(onClick = onRetryAllFailed) {
                    Text(stringResource(R.string.download_pool_retry_all_failed))
                }
            }
            if (records.any(DownloadRecord::isCompletedImage)) {
                TextButton(onClick = onRefreshPoolNotes) {
                    Text(stringResource(R.string.download_refresh_notes))
                }
            }
            if (records.canExportPool(mediaAllowed)) {
                TextButton(onClick = onExportPool, enabled = exportEnabled) {
                    Text(stringResource(R.string.download_export))
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(records, key = { "${it.site}_${it.postId}" }) { record ->
                DownloadRow(
                    record = record,
                    mediaAllowed = mediaAllowed(record),
                    speed = speeds[record.key] ?: 0L,
                    onDetails = { onDetails(record) },
                    onCancel = { onCancel(record) },
                    onRetry = { onRetry(record) },
                    onRemove = { onDelete(record) },
                    onOpen = { onOpen(record) },
                    onOpenExternal = { onOpenExternal(record) },
                    onShare = { onShare(record) },
                    onExport = { onExport(record) },
                    exportEnabled = exportEnabled,
                    onDelete = { onDelete(record) },
                    onRefreshNotes = { onRefreshNotes(record) },
                    resolveDisplayUri = resolveDisplayUri,
                )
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
    onShare: () -> Unit,
    onExport: () -> Unit,
    exportEnabled: Boolean,
    onDelete: () -> Unit,
    onRefreshNotes: () -> Unit = {},
    resolveDisplayUri: (DownloadRecord) -> String? = { it.localUri },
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
                DownloadThumbnail(record, mediaAllowed, resolveDisplayUri, Modifier.size(60.dp))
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
                            val pauseReason = record.pauseReason
                            if (pauseReason != null) {
                                if (progress != null) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                    )
                                }
                                val pauseText = downloadPauseLabel(pauseReason)
                                Text(
                                    if (progress != null) "$pauseText · ${(progress * 100).toInt()}%" else pauseText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (progress != null) {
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
                            Text(
                                if (size > 0) {
                                    stringResource(
                                        R.string.download_status_done_with_size,
                                        Formatter.formatShortFileSize(context, size),
                                    )
                                } else {
                                    stringResource(R.string.download_status_done)
                                },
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
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_share_file)) },
                                        onClick = {
                                            menuOpen = false
                                            onShare()
                                        },
                                    )
                                }
                                if (mediaAllowed && record.isCompletedPrivate) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_export)) },
                                        enabled = exportEnabled,
                                        onClick = {
                                            menuOpen = false
                                            onExport()
                                        },
                                    )
                                }
                                if (record.isImage) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_refresh_notes)) },
                                        onClick = {
                                            menuOpen = false
                                            onRefreshNotes()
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
private fun DownloadedImageViewer(
    record: DownloadRecord,
    resolveDisplayUri: (DownloadRecord) -> String?,
    loadOfflineNotes: suspend (Long) -> List<Note>?,
    refreshNotes: suspend () -> OfflineNotesRefreshResult,
    showNotesOverride: Boolean?,
    onToggleShowNotes: ((Boolean) -> Unit)?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val showNotes = showNotesOverride ?: true
    val toggleShowNotes: (Boolean) -> Unit = onToggleShowNotes ?: {}
    val scope = rememberCoroutineScope()
    val dialogSnackbar = remember { SnackbarHostState() }
    val post = remember(record) { record.toLocalPost().copy(original = "") }
    var localUri by remember(record) { mutableStateOf<String?>(null) }
    var notes by remember(record.site, record.postId) { mutableStateOf<List<Note>?>(null) }
    var notesError by remember(record.site, record.postId) { mutableStateOf(false) }
    var notesVersion by remember(record.site, record.postId) { mutableIntStateOf(0) }
    var refreshing by remember(record.site, record.postId) { mutableStateOf(false) }
    LaunchedEffect(record) {
        localUri = withContext(Dispatchers.IO) { resolveDisplayUri(record) }
    }
    LaunchedEffect(record.site, record.postId, notesVersion) {
        notesError = false
        notes = try {
            loadOfflineNotes(record.postId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notesError = true
            null
        }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize()) {
            ImageViewer(
                post = post,
                quality = ImageQuality.ORIGINAL,
                localUri = localUri,
                notes = notes.orEmpty(),
                showNotes = showNotes,
                onToggleShowNotes = toggleShowNotes,
                noteLoadError = notesError,
                onRetryNotes = { notesVersion++ },
                onRefreshNotes = {
                    if (!refreshing) {
                        refreshing = true
                        scope.launch {
                            val result = try {
                                runOfflineNotesRefresh { refreshNotes() }
                            } finally {
                                refreshing = false
                            }
                            notesVersion++
                            dialogSnackbar.showSnackbar(result.message(context))
                        }
                    }
                },
                close = onClose,
            )
            SnackbarHost(
                hostState = dialogSnackbar,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
            )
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
private fun DownloadThumbnail(
    record: DownloadRecord,
    mediaAllowed: Boolean,
    resolveDisplayUri: (DownloadRecord) -> String?,
    modifier: Modifier,
) {
    val localUriState = key(record, mediaAllowed) {
        produceState<String?>(null, resolveDisplayUri) {
            if (mediaAllowed) value = withContext(Dispatchers.IO) { resolveDisplayUri(record) }
        }
    }
    val localUri = localUriState.value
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
                val uri = localUri.toUri()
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

private fun stateOrder(state: DownloadState): Int = when (state) {
    DownloadState.DOWNLOADING -> 0
    DownloadState.QUEUED -> 1
    DownloadState.FAILED -> 2
    DownloadState.DONE -> 3
}
