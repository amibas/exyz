package net.exyz.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID

private const val PRIVATE_STAGING = "_staging"

internal sealed interface DownloadExportResult {
    data class Copies(val exported: Int, val failed: Int, val unavailable: Int = 0) : DownloadExportResult
    data object PermissionDenied : DownloadExportResult
}

internal interface DownloadStore {
    suspend fun load(): List<DownloadRecord>
    suspend fun save(records: List<DownloadRecord>, removedNotes: Collection<DownloadKey> = emptyList()): Boolean
    suspend fun loadPreferences(): DownloadPreferences
    suspend fun savePreferences(preferences: DownloadPreferences)
}

internal fun downloadSource(post: Post): DownloadSource? {
    val raw = post.original.trim()
    if (!raw.startsWith("https://", ignoreCase = true)) return null
    val afterScheme = raw.substring("https://".length)
    if (afterScheme.isEmpty() || afterScheme.startsWith("/")) return null
    val hostAndPath = afterScheme.substringBefore('?').substringBefore('#')
    val path = hostAndPath.indexOf('/').let { slash ->
        if (slash >= 0) hostAndPath.substring(slash) else ""
    }
    if (path.contains("/sample/", ignoreCase = true)) return null
    val segment = path.substringAfterLast('/')
    val ext = segment.substringAfterLast('.', "").lowercase(Locale.ROOT)
        .takeIf { it in ALLOWED_EXTS }
        ?: post.ext.trim().lowercase(Locale.ROOT).takeIf { it in ALLOWED_EXTS }
        ?: return null
    val mime = MIME_TYPES[ext] ?: return null
    val filename = DownloadPaths.singleFilename(post.site.id, post.id, post.artists.firstOrNull(), ext)
    return DownloadSource(raw, filename, mime, ext, post.artists)
}

internal class DownloadEngine(
    private val store: DownloadStore,
    private val storage: DownloadStorage,
    private val transfer: DownloadTransfer,
    private val _records: MutableStateFlow<Map<DownloadKey, DownloadRecord>> = MutableStateFlow(emptyMap()),
    private val _speeds: MutableStateFlow<Map<DownloadKey, Long>> = MutableStateFlow(emptyMap()),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val permissionRequired: (DownloadLocation) -> Boolean = { false },
) {
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = _records.asStateFlow()
    val speeds: StateFlow<Map<DownloadKey, Long>> = _speeds.asStateFlow()
    private val speedSamples = mutableMapOf<DownloadKey, Pair<Long, Long>>()
    private val mutex = Mutex()
    private var loaded = false
    private var preferences = DownloadPreferences()

    fun record(postId: Long, site: Site): DownloadRecord? =
        _records.value[DownloadKey(site.id, postId)]

    fun record(post: Post): DownloadRecord? = _records.value[key(post)]

    fun localRecord(postId: Long, site: Site): DownloadRecord? =
        _records.value[DownloadKey(site.id, postId)]?.takeIf {
            it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
        }

    fun localRecord(post: Post): DownloadRecord? = localRecord(post.id, post.site)

    suspend fun initialize() = mutex.withLock {
        ensureLoaded()
        syncLocked(activeOnly = false)
    }

    suspend fun sync(activeOnly: Boolean = false) = mutex.withLock {
        ensureLoaded()
        syncLocked(activeOnly)
    }

    suspend fun updateSettings(preferences: DownloadPreferences) = mutex.withLock {
        ensureLoaded()
        val normalized = preferences.copy(maxConcurrent = preferences.maxConcurrent.coerceAtLeast(1))
        store.savePreferences(normalized)
        this.preferences = normalized
        val updated = LinkedHashMap(_records.value)
        if (drainQueueLocked(updated, clock())) save(updated)
    }

    /** Backfills or refreshes Post projection metadata without recreating a deleted record. */
    suspend fun updatePostMetadata(
        key: DownloadKey,
        metadata: PostNoteMetadata,
    ): Boolean = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return@withLock false
        val nextWidth = metadata.width.takeIf { it > 0 } ?: current.width
        val nextHeight = metadata.height.takeIf { it > 0 } ?: current.height
        if (current.width == nextWidth && current.height == nextHeight && current.hasNotes == metadata.hasNotes) {
            return@withLock true
        }
        val next = current.copy(
            width = nextWidth,
            height = nextHeight,
            hasNotes = metadata.hasNotes,
            updatedAt = clock(),
        )
        save(LinkedHashMap(_records.value).apply { this[key] = next })
        true
    }

    suspend fun start(post: Post): Boolean = mutex.withLock {
        ensureLoaded()
        val source = downloadSource(post) ?: return false
        val key = key(post)
        syncLocked(activeOnly = false)
        val current = _records.value[key]
        if (current?.state == DownloadState.DOWNLOADING || current?.state == DownloadState.QUEUED) return false
        if (current?.state == DownloadState.DONE && storage.isReadable(current.localUri)) return false
        val now = clock()
        val location = current?.location ?: preferences.location
        val plan = planForPostStart(post, source, current, _records.value.values)
        if (permissionRequired(location)) {
            val failed = recordFrom(
                post, source, current, DownloadState.FAILED, plan,
                permissionDenied = true, now = now,
            )
            save(_records.value + (key to failed))
            return false
        }
        current?.downloadId?.let { old -> transfer.remove(old) }
        val updated = LinkedHashMap(_records.value)
        updated[key] = recordFrom(post, source, current, DownloadState.QUEUED, plan, now = now)
        drainQueueLocked(updated, now)
        save(updated)
        return updated[key]?.state == DownloadState.DOWNLOADING || updated[key]?.state == DownloadState.QUEUED
    }

    suspend fun poolNeedsStoragePermission(posts: List<Post>): Boolean = mutex.withLock {
        ensureLoaded()
        val records = _records.value
        posts.any { post ->
            val current = records[key(post)]
            when (current?.state) {
                DownloadState.DOWNLOADING, DownloadState.QUEUED -> false
                else -> permissionRequired(current?.location ?: preferences.location) &&
                    (current?.state == DownloadState.DONE || downloadSource(post) != null)
            }
        }
    }

    suspend fun startPool(
        poolId: Long,
        poolName: String,
        posts: List<Post>,
        poolPostIds: List<Long> = posts.map { it.id },
    ): Int = mutex.withLock {
        ensureLoaded()
        if (posts.isEmpty()) return@withLock 0
        syncLocked(activeOnly = false)
        val now = clock()
        val updated = LinkedHashMap(_records.value)
        val poolNameValue = poolName.ifBlank { null }
        val positions = poolPostIds.distinct().withIndex().associate { (index, id) -> id to index }
        val poolPostCount = positions.size
        val indexWidth = DownloadPaths.indexWidth(poolPostCount)
        var queued = 0
        for (post in posts) {
            val position = positions.getValue(post.id)
            val key = key(post)
            val current = updated[key]
            val source = downloadSource(post)
            val ext = current?.ext?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
                ?: source?.ext
                ?: post.ext.trim().lowercase(Locale.ROOT).takeIf { it in ALLOWED_EXTS }
                ?: current?.filename?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
                ?: continue
            val artist = current?.artists?.firstOrNull()
                ?: source?.artists?.firstOrNull()
                ?: post.artists.firstOrNull()
            val plan = DownloadPaths.poolPlan(
                site = post.site.id,
                postId = post.id,
                artist = artist,
                ext = ext,
                poolId = poolId,
                poolName = poolNameValue,
                index = position + 1,
                indexWidth = indexWidth,
            )
            val attachPool: (DownloadRecord) -> DownloadRecord = { record ->
                record.copy(
                    poolId = poolId,
                    poolName = poolNameValue,
                    poolPosition = position,
                    poolPostCount = poolPostCount,
                    updatedAt = now,
                )
            }
            if (current != null &&
                (current.state == DownloadState.DOWNLOADING || current.state == DownloadState.QUEUED)
            ) {
                updated[key] = if (current.state == DownloadState.QUEUED) {
                    attachPool(current).withPostMetadata(post).copy(
                        filename = plan.filename,
                        relativePath = plan.relativePath,
                    )
                } else {
                    attachPool(current).withPostMetadata(post)
                }
                continue
            }
            if (current?.state == DownloadState.DONE && storage.isReadable(current.localUri)) {
                updated[key] = relocateIntoPool(
                    current = current,
                    plan = plan,
                    poolId = poolId,
                    poolName = poolNameValue,
                    position = position,
                    poolPostCount = poolPostCount,
                    now = now,
                ).withPostMetadata(post)
                continue
            }
            if (source == null) continue
            val location = current?.location ?: preferences.location
            if (permissionRequired(location)) {
                updated[key] = recordFrom(
                    post, source, current, DownloadState.FAILED, plan,
                    permissionDenied = true, now = now,
                    poolId = poolId, poolName = poolNameValue, poolPosition = position, poolPostCount = poolPostCount,
                )
                continue
            }
            current?.downloadId?.let { old -> transfer.remove(old) }
            updated[key] = recordFrom(
                post, source, current, DownloadState.QUEUED, plan, now = now,
                poolId = poolId, poolName = poolNameValue, poolPosition = position, poolPostCount = poolPostCount,
            )
            queued++
        }
        drainQueueLocked(updated, now)
        save(updated)
        queued
    }

    suspend fun retry(key: DownloadKey): Boolean = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return false
        if (current.state == DownloadState.QUEUED ||
            (current.state == DownloadState.DOWNLOADING && current.location != DownloadLocation.PRIVATE)
        ) return false
        if (!current.sourceUrl.startsWith("https://", ignoreCase = true)) return false
        val now = clock()
        if (permissionRequired(current.location)) {
            save(_records.value + (key to current.copy(
                state = DownloadState.FAILED, permissionDenied = true, updatedAt = now,
            )))
            return false
        }
        val updated = LinkedHashMap(_records.value)
        updated[key] = requeueRecord(current, updated.values, now)
        drainQueueLocked(updated, now)
        save(updated)
        return updated[key]?.state == DownloadState.DOWNLOADING || updated[key]?.state == DownloadState.QUEUED
    }

    suspend fun retryPoolFailed(site: Site, poolId: Long): Int = mutex.withLock {
        ensureLoaded()
        val now = clock()
        val current = _records.value
        val updated = LinkedHashMap(current)
        var changed = false
        var requeued = 0
        for ((key, record) in current) {
            if (record.site != site.id ||
                record.poolId != poolId ||
                record.state != DownloadState.FAILED
            ) continue
            if (!record.sourceUrl.startsWith("https://", ignoreCase = true)) continue
            if (permissionRequired(record.location)) {
                updated[key] = record.copy(
                    state = DownloadState.FAILED,
                    permissionDenied = true,
                    updatedAt = now,
                )
                changed = true
                continue
            }
            updated[key] = requeueRecord(record, current.values, now)
            changed = true
            requeued++
        }
        if (requeued > 0) drainQueueLocked(updated, now)
        if (changed) save(updated)
        requeued
    }

    private fun requeueRecord(record: DownloadRecord, all: Collection<DownloadRecord>, now: Long): DownloadRecord {
        removeTransfer(record)
        if (record.state == DownloadState.FAILED) deleteDestinationFile(record)
        val plan = if (record.relativePath.isNullOrBlank() ||
            (record.poolId != null && record.relativePath.startsWith("${DownloadPaths.SINGLES}/"))
        ) planExistingRecord(record, all) else null
        return record.copy(
            filename = plan?.filename ?: record.filename,
            relativePath = plan?.relativePath ?: record.relativePath,
            state = DownloadState.QUEUED,
            progress = null,
            bytesDownloaded = 0L,
            totalBytes = -1L,
            downloadId = null,
            localUri = null,
            permissionDenied = false,
            pauseReason = null,
            updatedAt = now,
        )
    }

    suspend fun permissionDenied(post: Post) {
        mutex.withLock {
            ensureLoaded()
            val source = downloadSource(post) ?: return@withLock
            val key = key(post)
            val current = _records.value[key]
            val now = clock()
            val plan = if (current != null && !current.relativePath.isNullOrBlank()) {
                DownloadPaths.Plan(current.filename, current.relativePath)
            } else {
                planForPostStart(post, source, current, _records.value.values)
            }
            save(_records.value + (key to recordFrom(
                post, source, current, DownloadState.FAILED, plan,
                permissionDenied = true, now = now,
            )))
        }
    }

    suspend fun permissionDenied(key: DownloadKey) = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return@withLock
        save(_records.value + (key to current.copy(
            state = DownloadState.FAILED, permissionDenied = true, pauseReason = null, updatedAt = clock(),
        )))
    }

    suspend fun cancel(key: DownloadKey): Boolean = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return false
        removeRecord(current)
        val updated = LinkedHashMap(_records.value)
        updated.remove(key)
        drainQueueLocked(updated, clock())
        save(updated, removedNotes = listOf(key))
        return true
    }

    suspend fun exportDownload(key: DownloadKey): DownloadExportResult {
        val records = exportRecordsSnapshot()
        val record = records[key] ?: return DownloadExportResult.Copies(0, 0)
        val poolId = record.poolId ?: return copyExports(listOf(record))
        return copyExports(poolRecords(records.values, record.site, poolId), only = key)
    }

    suspend fun exportPool(pool: DownloadPoolKey): DownloadExportResult =
        copyExports(poolRecords(exportRecordsSnapshot().values, pool.site.id, pool.poolId))

    private suspend fun exportRecordsSnapshot(): Map<DownloadKey, DownloadRecord> = mutex.withLock {
        ensureLoaded()
        _records.value
    }

    private fun poolRecords(records: Collection<DownloadRecord>, site: String, poolId: Long) =
        records.filter { it.site == site && it.poolId == poolId }

    private suspend fun copyExports(records: List<DownloadRecord>, only: DownloadKey? = null): DownloadExportResult {
        val first = records.firstOrNull() ?: return DownloadExportResult.Copies(0, 0)
        val poolId = first.poolId
        val directory = if (poolId == null) DownloadPaths.SINGLES else {
            val name = records.firstNotNullOfOrNull { it.poolName?.takeIf(String::isNotBlank) }
            DownloadPaths.poolDirectory(first.site, poolId, name)
        }
        val indexWidth = if (poolId == null) DownloadPaths.MIN_INDEX_WIDTH else DownloadPaths.indexWidth(
            maxOf(records.size, records.maxOf { maxOf(it.poolPostCount ?: 0, (it.poolPosition ?: 0) + 1) }),
        )
        var checkedPermission = false
        var exported = 0
        var failed = 0
        var unavailable = 0
        for (record in records) {
            if (!record.isCompletedPrivate || (only != null && record.key != only)) continue
            currentCoroutineContext().ensureActive()
            try {
                val source = openExportSource(record.localUri)
                if (source == null) {
                    unavailable++
                    continue
                }
                source.use {
                    if (!checkedPermission) {
                        if (permissionRequired(DownloadLocation.DOWNLOADS)) return DownloadExportResult.PermissionDenied
                        checkedPermission = true
                    }
                    storage.writePublicDownload(directory, exportFilename(record, directory, indexWidth), record.mime, it)
                }
                exported++
            } catch (_: IOException) {
                failed++
            } catch (_: SecurityException) {
                failed++
            } catch (_: IllegalArgumentException) {
                failed++
            }
        }
        return DownloadExportResult.Copies(exported, failed, unavailable)
    }

    private fun exportFilename(record: DownloadRecord, directory: String, indexWidth: Int): String {
        val filename = if (record.poolId == null || record.relativePath == "$directory/${record.filename}") {
            record.filename
        } else {
            DownloadPaths.poolFilename(
                site = record.site,
                postId = record.postId,
                artist = record.artists.firstOrNull(),
                ext = record.ext.ifBlank { record.filename.substringAfterLast('.', "") },
                index = (record.poolPosition ?: 0) + 1,
                indexWidth = indexWidth,
            )
        }
        require(filename.isNotBlank() && filename != "." && filename != ".." && '/' !in filename && '\\' !in filename) {
            "Invalid export filename"
        }
        return filename
    }

    private fun openExportSource(uri: String?): InputStream? {
        if (uri.isNullOrBlank()) return null
        return try {
            storage.openInputStream(uri)
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    suspend fun delete(key: DownloadKey): Boolean = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return false
        removeRecord(current)
        val updated = LinkedHashMap(_records.value)
        updated.remove(key)
        drainQueueLocked(updated, clock())
        save(updated, removedNotes = listOf(key))
        return true
    }

    suspend fun deletePool(pool: DownloadPoolKey): Int = mutex.withLock {
        ensureLoaded()
        val updated = LinkedHashMap(_records.value)
        val targets = updated.values.filter { it.site == pool.site.id && it.poolId == pool.poolId }
        val directories = linkedSetOf<File>()
        for (current in targets) {
            removeTransfer(current)
            storage.deleteUri(current.localUri)
            val destination = deleteDestinationFile(current)
            if (current.relativePath?.startsWith("${DownloadPaths.POOLS}/") == true) {
                destination?.parentFile?.let(directories::add)
            }
            updated.remove(current.key)
        }
        for (directory in directories) storage.deleteEmptyDirectory(directory)
        if (targets.isNotEmpty()) {
            drainQueueLocked(updated, clock())
            save(updated, removedNotes = targets.map { it.key })
        }
        return targets.size
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        preferences = store.loadPreferences()
        val loadedRecords = LinkedHashMap<DownloadKey, DownloadRecord>()
        for (record in store.load()) loadedRecords[record.key] = record
        _records.value = loadedRecords
        loaded = true
    }

    private suspend fun syncLocked(activeOnly: Boolean) {
        val current = _records.value
        if (current.isEmpty()) return
        val candidates = if (activeOnly) {
            current.values.filter { it.state == DownloadState.DOWNLOADING }
        } else {
            current.values.toList()
        }
        val ids = candidates.mapNotNull { it.downloadId }.distinct().toLongArray()
        val snapshots = if (ids.isNotEmpty()) transfer.query(ids) else emptyMap()
        val now = clock()
        val updated = LinkedHashMap(current)
        val nextSpeeds = LinkedHashMap<DownloadKey, Long>()
        var changed = false
        var persist = false
        for (record in candidates) {
            val next = reconcile(record, record.downloadId?.let(snapshots::get), current.values, now)
            val speed = updateSpeed(record.key, next, now)
            if (speed > 0L) nextSpeeds[record.key] = speed
            if (next != record) {
                updated[record.key] = next
                changed = true
                if (next.state != DownloadState.DOWNLOADING ||
                    next.downloadId != record.downloadId ||
                    next.localUri != record.localUri ||
                    next.permissionDenied != record.permissionDenied
                ) {
                    persist = true
                }
            }
        }
        if (drainQueueLocked(updated, now)) {
            changed = true
            persist = true
        }
        if (changed) {
            _records.value = updated
            if (persist) persist(updated)
        }
        if (_speeds.value != nextSpeeds) _speeds.value = nextSpeeds
    }

    private fun updateSpeed(key: DownloadKey, record: DownloadRecord, now: Long): Long {
        if (record.state != DownloadState.DOWNLOADING || record.pauseReason != null) {
            speedSamples.remove(key)
            return 0L
        }
        val bytes = record.bytesDownloaded
        val previous = speedSamples[key]
        if (previous == null) {
            speedSamples[key] = bytes to now
            return _speeds.value[key] ?: 0L
        }
        val elapsed = now - previous.second
        if (elapsed < 300L) return _speeds.value[key] ?: 0L
        val delta = bytes - previous.first
        speedSamples[key] = bytes to now
        if (delta < 0L) return 0L
        val instant = delta * 1000L / elapsed
        val previousSpeed = _speeds.value[key] ?: 0L
        return if (previousSpeed <= 0L) instant else (previousSpeed * 3L + instant * 2L) / 5L
    }

    private fun reconcile(
        record: DownloadRecord,
        snapshot: DownloadTransferSnapshot?,
        all: Collection<DownloadRecord>,
        now: Long,
    ): DownloadRecord {
        if (record.state == DownloadState.FAILED) return record
        if (snapshot == null) {
            return when (record.state) {
                DownloadState.DOWNLOADING -> {
                    if (record.location == DownloadLocation.PRIVATE && record.localUri != null) {
                        // The file may have been finalized just before the previous process exited.
                        val staged = storage.fileFromUri(record.localUri)
                        if (staged != null && !staged.exists()) {
                            val plan = completionPlan(record, all)
                            val finalUri = destinationUri(record.location, plan.relativePath)
                            if (finalUri != null && completedFileValid(finalUri, record.totalBytes)) {
                                return completedRecord(record, plan, finalUri, null, now)
                            }
                        }
                        removeTransfer(record)
                    } else {
                        deleteDestinationFile(record)
                    }
                    record.copy(
                        state = DownloadState.FAILED, downloadId = null, progress = null,
                        localUri = null, pauseReason = null, updatedAt = now,
                    )
                }
                DownloadState.DONE -> if (storage.isReadable(record.localUri)) {
                    record
                } else {
                    storage.deleteUri(record.localUri)
                    record.copy(state = DownloadState.FAILED, localUri = null, updatedAt = now)
                }
                DownloadState.QUEUED, DownloadState.FAILED -> record
            }
        }
        return when (snapshot.status) {
            DownloadTransferStatus.SUCCESSFUL -> reconcileCompletedTransfer(record, snapshot, all, now)
            DownloadTransferStatus.FAILED -> failTransfer(record, snapshot, now)
            DownloadTransferStatus.ACTIVE -> record.copy(
                state = DownloadState.DOWNLOADING,
                progress = snapshot.progress,
                bytesDownloaded = snapshot.bytesDownloaded,
                totalBytes = snapshot.totalBytes,
                downloadId = snapshot.id,
                permissionDenied = false,
                pauseReason = snapshot.pauseReason,
            )
        }
    }

    private fun reconcileCompletedTransfer(
        record: DownloadRecord,
        snapshot: DownloadTransferSnapshot,
        all: Collection<DownloadRecord>,
        now: Long,
    ): DownloadRecord {
        val expectedBytes = snapshot.totalBytes.takeIf { it > 0L } ?: snapshot.bytesDownloaded
        val downloaded = record.copy(bytesDownloaded = snapshot.bytesDownloaded, totalBytes = snapshot.totalBytes)
        val plan = completionPlan(record, all)
        val localUri = snapshot.localUri ?: record.localUri
            ?: destinationUri(record.location, record.relativePath ?: record.filename)
        val isPrivate = record.location == DownloadLocation.PRIVATE
        val needsFinalPlacement = isPrivate || (record.state == DownloadState.DOWNLOADING && record.poolId != null)
        val publicContentUriInPlace = !isPrivate && record.relativePath == plan.relativePath &&
            storage.fileFromUri(localUri) == null
        if (!needsFinalPlacement || publicContentUriInPlace) {
            if (localUri != null && completedFileValid(localUri, expectedBytes)) {
                return completedRecord(downloaded, plan, localUri, snapshot.id, now)
            }
            return failTransfer(record, snapshot, now)
        }

        val target = try {
            storage.prepareDestination(record.location, plan.relativePath)
        } catch (_: IOException) {
            return failTransfer(record, snapshot, now, discardDestination = false)
        } catch (_: SecurityException) {
            return failTransfer(record, snapshot, now, discardDestination = false)
        }
        val targetUri = storage.uriForFile(target)
        val reportedFile = storage.fileFromUri(localUri)
        val source = readableTransferFile(localUri, expectedBytes)
            ?: record.localUri?.takeIf { it != localUri }?.let { readableTransferFile(it, expectedBytes) }
            ?: if (!isPrivate && reportedFile == null && record.relativePath != null) {
                readableTransferFile(destinationUri(record.location, record.relativePath), expectedBytes)
            } else null
        if (source == null) {
            // Recover if a previous reconciliation moved the source before saving its new path.
            if (reportedFile != null && !reportedFile.exists() && completedFileValid(targetUri, expectedBytes)) {
                return detachCompletedRecord(downloaded, snapshot.id, plan, targetUri, now)
            }
            return failTransfer(record, snapshot, now, discardDestination = isPrivate)
        }
        if (storage.sameFile(source, target)) {
            if (!isPrivate) return completedRecord(downloaded, plan, targetUri, snapshot.id, now)
            // Older Private Storage downloads registered the final filename directly.
            // Move the file out of DownloadManager's reach while removing its row.
            val holding = try {
                storage.prepareDestination(record.location, "$PRIVATE_STAGING/legacy-${snapshot.id}.part")
            } catch (_: IOException) {
                return failTransfer(record, snapshot, now, discardDestination = false)
            } catch (_: SecurityException) {
                return failTransfer(record, snapshot, now, discardDestination = false)
            }
            if (!storage.relocate(source, holding)) {
                return failTransfer(record, snapshot, now, discardDestination = false)
            }
            transfer.remove(snapshot.id)
            if (!storage.relocate(holding, target)) {
                return failTransfer(record.copy(downloadId = null), snapshot, now, discardDestination = false)
            }
            return completedRecord(downloaded, plan, targetUri, null, now)
        }
        if (!storage.relocate(source, target)) {
            return failTransfer(record, snapshot, now, discardDestination = false)
        }
        return detachCompletedRecord(downloaded, snapshot.id, plan, targetUri, now)
    }

    private fun completionPlan(record: DownloadRecord, all: Collection<DownloadRecord>): DownloadPaths.Plan =
        if (record.state == DownloadState.DOWNLOADING &&
            (record.poolId != null || (record.location == DownloadLocation.PRIVATE && record.relativePath == null))
        ) {
            planExistingRecord(record, all)
        } else {
            DownloadPaths.Plan(record.filename, record.relativePath ?: record.filename)
        }

    private fun completedRecord(
        record: DownloadRecord,
        plan: DownloadPaths.Plan,
        localUri: String,
        downloadId: Long?,
        now: Long,
    ): DownloadRecord = record.copy(
        filename = plan.filename,
        relativePath = if (record.state == DownloadState.DONE || (record.relativePath == null &&
                record.location != DownloadLocation.PRIVATE && record.poolId == null)
        ) record.relativePath else plan.relativePath,
        state = DownloadState.DONE,
        progress = 1f,
        downloadId = downloadId,
        localUri = localUri,
        permissionDenied = false,
        pauseReason = null,
        updatedAt = if (record.state == DownloadState.DONE) record.updatedAt else now,
    )

    private fun detachCompletedRecord(
        record: DownloadRecord,
        id: Long,
        plan: DownloadPaths.Plan,
        localUri: String,
        now: Long,
    ): DownloadRecord {
        transfer.remove(id)
        if (record.location == DownloadLocation.PRIVATE && record.localUri != localUri) {
            storage.deleteUri(record.localUri)
        }
        return completedRecord(record, plan, localUri, null, now)
    }

    private fun failTransfer(
        record: DownloadRecord,
        snapshot: DownloadTransferSnapshot,
        now: Long,
        discardDestination: Boolean = true,
    ): DownloadRecord {
        val isPrivate = record.location == DownloadLocation.PRIVATE
        if (isPrivate) removeTransfer(record)
        if (discardDestination) {
            storage.deleteUri(snapshot.localUri ?: record.localUri)
            if (!isPrivate) deleteDestinationFile(record)
        }
        return record.copy(
            state = DownloadState.FAILED,
            progress = null,
            bytesDownloaded = snapshot.bytesDownloaded,
            totalBytes = snapshot.totalBytes,
            downloadId = if (isPrivate) null else snapshot.id,
            localUri = null,
            permissionDenied = false,
            pauseReason = null,
            updatedAt = now,
        )
    }

    private fun readableTransferFile(uri: String?, expectedBytes: Long): File? =
        uri?.let { storage.fileFromUri(it)?.takeIf { completedFileValid(uri, expectedBytes) } }

    private fun destinationUri(location: DownloadLocation, relativePath: String): String? = try {
        storage.uriForFile(storage.resolve(location, relativePath))
    } catch (_: IOException) {
        null
    }

    private fun drainQueueLocked(
        records: MutableMap<DownloadKey, DownloadRecord>,
        now: Long,
    ): Boolean {
        var changed = false
        while (records.values.count { it.state == DownloadState.DOWNLOADING } <
            preferences.maxConcurrent.coerceAtLeast(1)
        ) {
            val next = records.values.filter { it.state == DownloadState.QUEUED }
                .minByOrNull { it.createdAt } ?: break
            val planned = if (next.relativePath.isNullOrBlank()) {
                val plan = planExistingRecord(next, records.values)
                next.copy(filename = plan.filename, relativePath = plan.relativePath)
            } else {
                next
            }
            val started = enqueueLocked(planned, now)
            changed = true
            records[next.key] = started ?: planned.copy(state = DownloadState.FAILED, updatedAt = now)
        }
        return changed
    }

    private fun enqueueLocked(record: DownloadRecord, now: Long): DownloadRecord? {
        val relativePath = record.relativePath?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val isPrivate = record.location == DownloadLocation.PRIVATE
            val transferPath = if (isPrivate) "$PRIVATE_STAGING/${UUID.randomUUID()}.part" else relativePath
            val destination = storage.prepareDestination(record.location, transferPath)
            deleteDestinationFile(record)
            val id = transfer.enqueue(
                DownloadTransferRequest(
                    sourceUrl = record.sourceUrl,
                    relativePath = transferPath,
                    filename = record.filename,
                    mime = record.mime,
                    location = record.location,
                    wifiOnly = preferences.wifiOnly,
                    showNotification = preferences.showNotification,
                ),
            ) ?: return null
            record.copy(
                state = DownloadState.DOWNLOADING,
                progress = null,
                bytesDownloaded = 0L,
                totalBytes = -1L,
                downloadId = id,
                localUri = if (isPrivate) storage.uriForFile(destination) else null,
                permissionDenied = false,
                pauseReason = null,
                updatedAt = now,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun recordFrom(
        post: Post,
        source: DownloadSource,
        existing: DownloadRecord?,
        state: DownloadState,
        plan: DownloadPaths.Plan,
        downloadId: Long? = null,
        permissionDenied: Boolean = false,
        now: Long,
        poolId: Long? = existing?.poolId,
        poolName: String? = existing?.poolName,
        poolPosition: Int? = existing?.poolPosition,
        poolPostCount: Int? = existing?.poolPostCount,
    ): DownloadRecord = DownloadRecord(
        site = post.site.id,
        postId = post.id,
        filename = plan.filename,
        mime = source.mime,
        sourceUrl = source.url,
        artists = source.artists,
        rating = post.rating.trim().takeIf { it.isNotEmpty() },
        tags = post.tags,
        ext = source.ext,
        location = existing?.location ?: preferences.location,
        state = state,
        progress = null,
        bytesDownloaded = 0L,
        totalBytes = -1L,
        downloadId = downloadId,
        localUri = null,
        relativePath = plan.relativePath,
        permissionDenied = permissionDenied,
        createdAt = existing?.createdAt ?: now,
        updatedAt = now,
        poolId = poolId,
        poolName = poolName,
        poolPosition = poolPosition,
        poolPostCount = poolPostCount,
        width = post.width.takeIf { it > 0 } ?: existing?.width,
        height = post.height.takeIf { it > 0 } ?: existing?.height,
        hasNotes = post.hasNotes,
    )

    private fun DownloadRecord.withPostMetadata(post: Post): DownloadRecord = copy(
        width = post.width.takeIf { it > 0 } ?: width,
        height = post.height.takeIf { it > 0 } ?: height,
        hasNotes = post.hasNotes,
    )

    private fun planForPostStart(
        post: Post,
        source: DownloadSource,
        existing: DownloadRecord?,
        all: Collection<DownloadRecord>,
    ): DownloadPaths.Plan {
        val poolId = existing?.poolId
        if (poolId == null) {
            return DownloadPaths.singlePlan(
                site = post.site.id,
                postId = post.id,
                artist = source.artists.firstOrNull(),
                ext = source.ext,
            )
        }
        val position = existing.poolPosition ?: 0
        val poolCount = all.count { it.site == post.site.id && it.poolId == poolId }
        val width = DownloadPaths.indexWidth(maxOf(existing.poolPostCount ?: 0, poolCount, position + 1))
        return DownloadPaths.poolPlan(
            site = post.site.id,
            postId = post.id,
            artist = source.artists.firstOrNull(),
            ext = source.ext,
            poolId = poolId,
            poolName = existing.poolName,
            index = position + 1,
            indexWidth = width,
        )
    }

    private fun planExistingRecord(
        record: DownloadRecord,
        all: Collection<DownloadRecord>,
    ): DownloadPaths.Plan {
        val ext = record.ext.trim().lowercase(Locale.ROOT).takeIf { it.isNotBlank() }
            ?: record.filename.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.isNotBlank() }
            ?: "bin"
        val artist = record.artists.firstOrNull()
        val poolId = record.poolId
        if (poolId == null) {
            return DownloadPaths.singlePlan(record.site, record.postId, artist, ext)
        }
        val position = record.poolPosition ?: 0
        val lastPosition = all.asSequence()
            .filter { it.site == record.site && it.poolId == poolId }
            .maxOfOrNull { it.poolPosition ?: 0 } ?: position
        val directory = DownloadPaths.poolDirectory(record.site, poolId, record.poolName)
        val existingWidth = if (record.relativePath?.substringBeforeLast('/') == directory) {
            record.filename.takeWhile(Char::isDigit).length
        } else 0
        val width = maxOf(existingWidth, DownloadPaths.indexWidth(maxOf(record.poolPostCount ?: 0, lastPosition + 1)))
        return DownloadPaths.poolPlan(
            site = record.site,
            postId = record.postId,
            artist = artist,
            ext = ext,
            poolId = poolId,
            poolName = record.poolName,
            index = position + 1,
            indexWidth = width,
        )
    }

    private fun relocateIntoPool(
        current: DownloadRecord,
        plan: DownloadPaths.Plan,
        poolId: Long,
        poolName: String?,
        position: Int,
        poolPostCount: Int,
        now: Long,
    ): DownloadRecord {
        val base = current.copy(
            poolId = poolId,
            poolName = poolName,
            poolPosition = position,
            poolPostCount = poolPostCount,
            updatedAt = now,
        )
        if (current.relativePath == plan.relativePath && storage.isReadable(current.localUri)) {
            return base.copy(filename = plan.filename)
        }
        val sourceFile = storage.fileFromUri(current.localUri)
        if (sourceFile == null || permissionRequired(current.location) || !storage.isReadable(current.localUri)) {
            return base
        }
        val target = try {
            storage.prepareDestination(current.location, plan.relativePath)
        } catch (_: IOException) {
            return base
        }
        if (!storage.relocate(sourceFile, target)) return base
        val samePath = storage.sameFile(sourceFile, target)
        if (!samePath) current.downloadId?.let(transfer::remove)
        return base.copy(
            filename = plan.filename,
            relativePath = plan.relativePath,
            downloadId = current.downloadId.takeIf { samePath },
            localUri = storage.uriForFile(target),
        )
    }

    private fun deleteDestinationFile(record: DownloadRecord): File? {
        val relativePath = record.relativePath?.takeIf { it.isNotBlank() } ?: record.filename
        if (relativePath.isBlank()) return null
        return try {
            storage.resolve(record.location, relativePath).also { storage.deleteFile(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun removeTransfer(record: DownloadRecord) {
        record.downloadId?.let(transfer::remove)
        if (record.location == DownloadLocation.PRIVATE && record.state == DownloadState.DOWNLOADING) {
            storage.deleteUri(record.localUri)
        }
    }

    private fun removeRecord(record: DownloadRecord) {
        removeTransfer(record)
        storage.deleteUri(record.localUri)
        deleteDestinationFile(record)
    }

    private fun completedFileValid(localUri: String, expectedBytes: Long): Boolean {
        if (!storage.isReadable(localUri)) return false
        val size = storage.localSize(localUri)
        if (size != null && size <= 0L) return false
        if (expectedBytes > 0L && size != null && size < expectedBytes) return false
        return storage.hasValidMediaHeader(localUri)
    }

    private suspend fun save(
        updated: Map<DownloadKey, DownloadRecord>,
        removedNotes: Collection<DownloadKey> = emptyList(),
    ) {
        _records.value = updated
        persist(updated, removedNotes)
    }

    private suspend fun persist(
        records: Map<DownloadKey, DownloadRecord>,
        removedNotes: Collection<DownloadKey> = emptyList(),
    ) {
        try {
            store.save(records.values.toList(), removedNotes)
        } catch (_: Exception) {
            // Keep the in-memory state usable if storage is temporarily unavailable.
        }
    }

    private fun key(post: Post): DownloadKey = DownloadKey(post.site.id, post.id)
}
