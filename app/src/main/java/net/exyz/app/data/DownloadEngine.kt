package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale

internal sealed interface DownloadExportResult {
    data class Copies(val exported: Int, val failed: Int, val unavailable: Int = 0) : DownloadExportResult
    data object PermissionDenied : DownloadExportResult
}

internal data class DownloadDrainSnapshot(
    val activeCount: Int,
    val remainingCount: Int,
    val progressPercent: Int?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
)

internal sealed interface DownloadDrainResult {
    data object Completed : DownloadDrainResult
    data class Retry(val backoffMs: Long, val wifiOnly: Boolean) : DownloadDrainResult
    data class Paused(val reason: DownloadPauseReason, val wifiOnly: Boolean) : DownloadDrainResult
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
    private val scheduler: DownloadScheduler = NoOpDownloadScheduler,
    private val legacyCleanup: LegacyDownloadCleanup = NoOpLegacyDownloadCleanup,
    private val onDownloadCompleted: (DownloadRecord) -> Unit = {},
    private val _records: MutableStateFlow<Map<DownloadKey, DownloadRecord>> = MutableStateFlow(emptyMap()),
    private val _speeds: MutableStateFlow<Map<DownloadKey, Long>> = MutableStateFlow(emptyMap()),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val permissionRequired: (DownloadLocation) -> Boolean = { false },
    private val maxAutoRetries: Int = DEFAULT_MAX_AUTO_RETRIES,
) {
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = _records.asStateFlow()
    val speeds: StateFlow<Map<DownloadKey, Long>> = _speeds.asStateFlow()

    private val mutex = Mutex()
    private val activeJobs = mutableMapOf<DownloadKey, Job>()
    private val retryCounts = mutableMapOf<DownloadKey, Int>()
    private val cancelledKeys = mutableSetOf<DownloadKey>()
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

    suspend fun currentWifiOnly(): Boolean = mutex.withLock {
        ensureLoaded()
        preferences.wifiOnly
    }

    suspend fun hasPendingWork(): Boolean = mutex.withLock {
        ensureLoaded()
        _records.value.values.any { it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING }
    }

    suspend fun initialize() {
        var shouldScheduleWifi: Boolean? = null
        mutex.withLock {
            ensureLoaded()
            val updated = LinkedHashMap(_records.value)
            var changed = false
            val now = clock()
            for ((key, record) in _records.value) {
                var next = record
                val legacyId = record.downloadId
                if (legacyId != null) {
                    next = when (record.state) {
                        DownloadState.DOWNLOADING, DownloadState.QUEUED -> {
                            legacyCleanup.cancel(legacyId)
                            record.copy(
                                state = DownloadState.QUEUED,
                                downloadId = null,
                                localUri = null,
                                pauseReason = null,
                                updatedAt = now,
                            )
                        }
                        DownloadState.DONE -> if (storage.isReadable(record.localUri)) {
                            record.copy(downloadId = null, pauseReason = null)
                        } else {
                            record.copy(state = DownloadState.FAILED, downloadId = null, localUri = null, updatedAt = now)
                        }
                        DownloadState.FAILED -> record.copy(downloadId = null, pauseReason = null)
                    }
                } else if (record.state == DownloadState.DOWNLOADING && key !in activeJobs) {
                    next = record.copy(
                        state = DownloadState.QUEUED,
                        pauseReason = null,
                        updatedAt = now,
                    )
                } else if (record.state == DownloadState.DONE && !storage.isReadable(record.localUri)) {
                    storage.deleteUri(record.localUri)
                    next = record.copy(state = DownloadState.FAILED, localUri = null, updatedAt = now)
                }
                if (next != record) {
                    updated[key] = next
                    changed = true
                }
            }
            storage.cleanupLegacyStaging()
            if (changed) save(updated)
            if (updated.values.any { it.state == DownloadState.QUEUED }) {
                shouldScheduleWifi = preferences.wifiOnly
            }
        }
        shouldScheduleWifi?.let(scheduler::schedule)
    }

    suspend fun sync(activeOnly: Boolean = false) {
        var shouldScheduleWifi: Boolean? = null
        mutex.withLock {
            ensureLoaded()
            if (!activeOnly) {
                val updated = LinkedHashMap(_records.value)
                var changed = false
                val now = clock()
                for ((key, record) in _records.value) {
                    if (record.state == DownloadState.DONE && !storage.isReadable(record.localUri)) {
                        storage.deleteUri(record.localUri)
                        updated[key] = record.copy(state = DownloadState.FAILED, localUri = null, updatedAt = now)
                        changed = true
                    }
                }
                if (changed) save(updated)
            }
            if (_records.value.values.any { it.state == DownloadState.QUEUED } && activeJobs.isEmpty()) {
                shouldScheduleWifi = preferences.wifiOnly
            }
        }
        shouldScheduleWifi?.let(scheduler::schedule)
    }

    suspend fun updateSettings(preferences: DownloadPreferences) {
        var scheduleWifi: Boolean? = null
        var reschedule = false
        mutex.withLock {
            ensureLoaded()
            val normalized = preferences.copy(maxConcurrent = preferences.maxConcurrent.coerceAtLeast(1))
            val wifiChanged = this.preferences.wifiOnly != normalized.wifiOnly
            store.savePreferences(normalized)
            this.preferences = normalized
            val hasWork = _records.value.values.any {
                it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING
            }
            if (hasWork) {
                scheduleWifi = normalized.wifiOnly
                reschedule = wifiChanged
            }
        }
        val wifiOnly = scheduleWifi ?: return
        if (reschedule) scheduler.reschedule(wifiOnly) else scheduler.schedule(wifiOnly)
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

    suspend fun start(post: Post): Boolean {
        var scheduleWifi: Boolean? = null
        val started = mutex.withLock {
            ensureLoaded()
            val source = downloadSource(post) ?: return@withLock false
            val key = key(post)
            val current = _records.value[key]
            if (current?.state == DownloadState.DOWNLOADING || current?.state == DownloadState.QUEUED) return@withLock false
            if (current?.state == DownloadState.DONE && storage.isReadable(current.localUri)) return@withLock false
            val now = clock()
            val location = current?.location ?: preferences.location
            val plan = planForPostStart(post, source, current, _records.value.values)
            if (permissionRequired(location)) {
                val failed = recordFrom(
                    post, source, current, DownloadState.FAILED, plan,
                    permissionDenied = true, now = now,
                )
                save(_records.value + (key to failed))
                return@withLock false
            }
            current?.downloadId?.let(legacyCleanup::cancel)
            cancelledKeys.remove(key)
            retryCounts.remove(key)
            val updated = LinkedHashMap(_records.value)
            updated[key] = recordFrom(post, source, current, DownloadState.QUEUED, plan, now = now)
            save(updated)
            scheduleWifi = preferences.wifiOnly
            true
        }
        scheduleWifi?.let(scheduler::schedule)
        return started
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
    ): Int {
        var scheduleWifi: Boolean? = null
        val queued = mutex.withLock {
            ensureLoaded()
            if (posts.isEmpty()) return@withLock 0
            val now = clock()
            val updated = LinkedHashMap(_records.value)
            val poolNameValue = poolName.ifBlank { null }
            val positions = poolPostIds.distinct().withIndex().associate { (index, id) -> id to index }
            val poolPostCount = positions.size
            val indexWidth = DownloadPaths.indexWidth(poolPostCount)
            var count = 0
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
                current?.downloadId?.let(legacyCleanup::cancel)
                cancelledKeys.remove(key)
                retryCounts.remove(key)
                updated[key] = recordFrom(
                    post, source, current, DownloadState.QUEUED, plan, now = now,
                    poolId = poolId, poolName = poolNameValue, poolPosition = position, poolPostCount = poolPostCount,
                )
                count++
            }
            save(updated)
            if (count > 0) scheduleWifi = preferences.wifiOnly
            count
        }
        scheduleWifi?.let(scheduler::schedule)
        return queued
    }

    suspend fun retry(key: DownloadKey): Boolean {
        var scheduleWifi: Boolean? = null
        val retried = mutex.withLock {
            ensureLoaded()
            val current = _records.value[key] ?: return@withLock false
            if (current.state == DownloadState.QUEUED || current.state == DownloadState.DOWNLOADING) {
                return@withLock false
            }
            if (!current.sourceUrl.startsWith("https://", ignoreCase = true)) return@withLock false
            val now = clock()
            if (permissionRequired(current.location)) {
                save(
                    _records.value + (
                        key to current.copy(
                            state = DownloadState.FAILED,
                            permissionDenied = true,
                            pauseReason = null,
                            updatedAt = now,
                        )
                        ),
                )
                return@withLock false
            }
            cancelledKeys.remove(key)
            retryCounts.remove(key)
            val updated = LinkedHashMap(_records.value)
            updated[key] = requeueRecord(current, updated.values, now)
            save(updated)
            scheduleWifi = preferences.wifiOnly
            true
        }
        scheduleWifi?.let(scheduler::schedule)
        return retried
    }

    suspend fun retryPoolFailed(site: Site, poolId: Long): Int {
        var scheduleWifi: Boolean? = null
        val requeued = mutex.withLock {
            ensureLoaded()
            val now = clock()
            val current = _records.value
            val updated = LinkedHashMap(current)
            var changed = false
            var count = 0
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
                        pauseReason = null,
                        updatedAt = now,
                    )
                    changed = true
                    continue
                }
                cancelledKeys.remove(key)
                retryCounts.remove(key)
                updated[key] = requeueRecord(record, current.values, now)
                changed = true
                count++
            }
            if (changed) save(updated)
            if (count > 0) scheduleWifi = preferences.wifiOnly
            count
        }
        scheduleWifi?.let(scheduler::schedule)
        return requeued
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
            save(
                _records.value + (
                    key to recordFrom(
                        post, source, current, DownloadState.FAILED, plan,
                        permissionDenied = true, now = now,
                    )
                    ),
            )
        }
    }

    suspend fun permissionDenied(key: DownloadKey) = mutex.withLock {
        ensureLoaded()
        val current = _records.value[key] ?: return@withLock
        save(
            _records.value + (
                key to current.copy(
                    state = DownloadState.FAILED,
                    permissionDenied = true,
                    pauseReason = null,
                    updatedAt = clock(),
                )
                ),
        )
    }

    suspend fun cancel(key: DownloadKey): Boolean = delete(key)

    suspend fun delete(key: DownloadKey): Boolean {
        val jobToCancel: Job?
        val current: DownloadRecord
        mutex.withLock {
            ensureLoaded()
            current = _records.value[key] ?: return false
            cancelledKeys.add(key)
            retryCounts.remove(key)
            jobToCancel = activeJobs.remove(key)
            val updated = LinkedHashMap(_records.value)
            updated.remove(key)
            clearSpeedLocked(key)
            save(updated, removedNotes = listOf(key))
        }
        jobToCancel?.cancel()
        removeRecord(current)
        return true
    }

    suspend fun deletePool(pool: DownloadPoolKey): Int {
        val targets: List<DownloadRecord>
        val jobsToCancel: List<Job>
        mutex.withLock {
            ensureLoaded()
            val updated = LinkedHashMap(_records.value)
            targets = updated.values.filter { it.site == pool.site.id && it.poolId == pool.poolId }
            if (targets.isEmpty()) return 0
            jobsToCancel = targets.mapNotNull { record ->
                cancelledKeys.add(record.key)
                retryCounts.remove(record.key)
                clearSpeedLocked(record.key)
                updated.remove(record.key)
                activeJobs.remove(record.key)
            }
            save(updated, removedNotes = targets.map { it.key })
        }
        jobsToCancel.forEach { it.cancel() }
        val directories = linkedSetOf<File>()
        for (current in targets) {
            removeLegacyId(current)
            deletePartForRecord(current)
            storage.deleteUri(current.localUri)
            val destination = deleteDestinationFile(current)
            if (current.relativePath?.startsWith("${DownloadPaths.POOLS}/") == true) {
                destination?.parentFile?.let(directories::add)
            }
        }
        for (directory in directories) storage.deleteEmptyDirectory(directory)
        return targets.size
    }

    /**
     * Drains QUEUED items concurrently up to `preferences.maxConcurrent`.
     * Designed to run inside a single unique `WorkManager` drain worker.
     */
    suspend fun drainQueue(
        onProgress: (DownloadDrainSnapshot) -> Unit = {},
        networkAllowed: () -> Boolean = { true },
    ): DownloadDrainResult {
        val deferredRetries = linkedMapOf<DownloadKey, Long>()
        var pausedResult: DownloadDrainResult.Paused? = null
        val completionSignal = Channel<Unit>(Channel.UNLIMITED)

        try {
            coroutineScope {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val claimed = mutableListOf<Pair<DownloadRecord, File>>()
                    val shouldCancelActive: List<Job>
                    var wifiOnlyNow = false
                    var persistClaimed = false
                    mutex.withLock {
                        ensureLoaded()
                        wifiOnlyNow = preferences.wifiOnly
                        if (!networkAllowed()) {
                            val reason = if (wifiOnlyNow) {
                                DownloadPauseReason.QUEUED_FOR_WIFI
                            } else {
                                DownloadPauseReason.WAITING_FOR_NETWORK
                            }
                            val updated = LinkedHashMap(_records.value)
                            var changed = false
                            for ((k, r) in _records.value) {
                                if (r.state == DownloadState.QUEUED && r.pauseReason != reason) {
                                    updated[k] = r.copy(pauseReason = reason)
                                    changed = true
                                }
                            }
                            if (changed) _records.value = updated
                            pausedResult = DownloadDrainResult.Paused(reason, wifiOnlyNow)
                            shouldCancelActive = activeJobs.values.toList()
                        } else {
                            shouldCancelActive = emptyList()
                            val limit = preferences.maxConcurrent.coerceAtLeast(1)
                            val slots = (limit - activeJobs.size).coerceAtLeast(0)
                            if (slots > 0) {
                                val nextItems = _records.value.values
                                    .filter {
                                        it.state == DownloadState.QUEUED &&
                                            it.key !in activeJobs &&
                                            it.key !in deferredRetries
                                    }
                                    .sortedBy { it.createdAt }
                                    .take(slots)
                                if (nextItems.isNotEmpty()) {
                                    val updated = LinkedHashMap(_records.value)
                                    val now = clock()
                                    for (item in nextItems) {
                                        val planned = if (item.relativePath.isNullOrBlank()) {
                                            val plan = planExistingRecord(item, updated.values)
                                            item.copy(filename = plan.filename, relativePath = plan.relativePath)
                                        } else {
                                            item
                                        }
                                        val relativePath = planned.relativePath?.takeIf { it.isNotBlank() }
                                        val partFile = if (relativePath != null) {
                                            try {
                                                storage.partFileFor(planned.location, relativePath)
                                            } catch (_: IOException) {
                                                null
                                            } catch (_: SecurityException) {
                                                null
                                            }
                                        } else {
                                            null
                                        }
                                        if (partFile == null) {
                                            updated[item.key] = planned.copy(
                                                state = DownloadState.FAILED,
                                                progress = null,
                                                pauseReason = null,
                                                updatedAt = now,
                                            )
                                            persistClaimed = true
                                            continue
                                        }
                                        val downloading = planned.copy(
                                            state = DownloadState.DOWNLOADING,
                                            downloadId = null,
                                            pauseReason = null,
                                            permissionDenied = false,
                                            updatedAt = now,
                                        )
                                        updated[item.key] = downloading
                                        claimed += downloading to partFile
                                        persistClaimed = true
                                    }
                                    if (persistClaimed) save(updated)
                                }
                            }
                        }
                    }

                    if (pausedResult != null) {
                        shouldCancelActive.forEach { it.cancel() }
                        break
                    }

                    for ((record, partFile) in claimed) {
                        val job = launch(start = CoroutineStart.LAZY) {
                            try {
                                runSingleTransfer(record, partFile, deferredRetries, onProgress)
                            } finally {
                                mutex.withLock {
                                    activeJobs.remove(record.key)
                                }
                                completionSignal.trySend(Unit)
                            }
                        }
                        val started = mutex.withLock {
                            if (record.key !in cancelledKeys) {
                                activeJobs[record.key] = job
                                true
                            } else {
                                false
                            }
                        }
                        if (started) job.start() else job.cancel()
                    }

                    val snapshot = mutex.withLock {
                        if (activeJobs.isEmpty()) null else buildDrainSnapshotLocked()
                    } ?: break
                    onProgress(snapshot)
                    completionSignal.receive()
                }
            }
        } finally {
            completionSignal.close()
        }

        val paused = pausedResult
        if (paused != null) return paused
        val wifiOnly = currentWifiOnly()
        return if (deferredRetries.isNotEmpty()) {
            DownloadDrainResult.Retry(deferredRetries.values.minOrNull() ?: BASE_RETRY_BACKOFF_MS, wifiOnly)
        } else {
            DownloadDrainResult.Completed
        }
    }

    private suspend fun runSingleTransfer(
        record: DownloadRecord,
        partFile: File,
        deferredRetries: MutableMap<DownloadKey, Long>,
        onProgress: (DownloadDrainSnapshot) -> Unit,
    ) {
        val key = record.key
        val request = DownloadTransferRequest(
            sourceUrl = record.sourceUrl,
            filename = record.filename,
            mime = record.mime,
        )
        try {
            val outcome = transfer.download(
                request = request,
                partFile = partFile,
                metaFile = partMetaFile(partFile),
                isValidHeader = { file -> storage.hasValidMediaHeader(storage.uriForFile(file)) },
                onProgress = { progress ->
                    var updated = false
                    _records.update { map ->
                        val current = map[key] ?: return@update map
                        if (current.state != DownloadState.DOWNLOADING) return@update map
                        updated = true
                        map + (
                            key to current.copy(
                                bytesDownloaded = progress.bytesDownloaded,
                                totalBytes = progress.totalBytes,
                                progress = progress.progress,
                                pauseReason = null,
                            )
                            )
                    }
                    if (!updated) return@download
                    _speeds.update { map ->
                        if (progress.speedBytesPerSec > 0L) map + (key to progress.speedBytesPerSec)
                        else if (key in map) map - key else map
                    }
                    onProgress(buildDrainSnapshot(_records.value.values))
                },
            )
            currentCoroutineContext().ensureActive()

            when (outcome) {
                is DownloadTransferOutcome.Completed -> {
                    val committed = commitCompleted(record, outcome)
                    if (committed != null) onDownloadCompleted(committed)
                }
                is DownloadTransferOutcome.Failed -> {
                    handleFailure(key, partFile, outcome, deferredRetries)
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                mutex.withLock {
                    val current = _records.value[key]
                    if (current != null && key !in cancelledKeys && current.state == DownloadState.DOWNLOADING) {
                        clearSpeedLocked(key)
                        val requeued = current.copy(
                            state = DownloadState.QUEUED,
                            pauseReason = null,
                            updatedAt = clock(),
                        )
                        save(LinkedHashMap(_records.value).apply { this[key] = requeued })
                    }
                }
            }
            throw cancelled
        }
    }

    private suspend fun commitCompleted(
        initial: DownloadRecord,
        outcome: DownloadTransferOutcome.Completed,
    ): DownloadRecord? {
        val key = initial.key
        val latest = mutex.withLock { _records.value[key] } ?: run {
            deletePartWithMeta(outcome.partFile)
            return null
        }
        val all = mutex.withLock { _records.value.values.toList() }
        val plan = completionPlan(latest, all)
        val committedUri = try {
            if (!storage.hasValidMediaHeader(storage.uriForFile(outcome.partFile))) {
                deletePartWithMeta(outcome.partFile)
                mutex.withLock {
                    val current = _records.value[key] ?: return@withLock
                    clearSpeedLocked(key)
                    retryCounts.remove(key)
                    val failed = current.copy(
                        state = DownloadState.FAILED,
                        progress = null,
                        localUri = null,
                        downloadId = null,
                        pauseReason = null,
                        updatedAt = clock(),
                    )
                    save(LinkedHashMap(_records.value).apply { this[key] = failed })
                }
                return null
            }
            if (latest.location == DownloadLocation.PRIVATE) {
                storage.commitPrivatePart(outcome.partFile, plan.relativePath)
            } else {
                storage.commitPublicPart(
                    partFile = outcome.partFile,
                    location = latest.location,
                    relativePath = plan.relativePath,
                    filename = plan.filename,
                    mime = latest.mime,
                )
            }
        } catch (_: SecurityException) {
            deletePartWithMeta(outcome.partFile)
            mutex.withLock {
                val current = _records.value[key] ?: return@withLock
                clearSpeedLocked(key)
                retryCounts.remove(key)
                val failed = current.copy(
                    state = DownloadState.FAILED,
                    progress = null,
                    localUri = null,
                    downloadId = null,
                    permissionDenied = permissionRequired(current.location),
                    pauseReason = null,
                    updatedAt = clock(),
                )
                save(LinkedHashMap(_records.value).apply { this[key] = failed })
            }
            return null
        } catch (_: IOException) {
            mutex.withLock {
                val current = _records.value[key] ?: return@withLock
                clearSpeedLocked(key)
                val failed = current.copy(
                    state = DownloadState.FAILED,
                    progress = null,
                    localUri = null,
                    downloadId = null,
                    pauseReason = null,
                    updatedAt = clock(),
                )
                save(LinkedHashMap(_records.value).apply { this[key] = failed })
            }
            return null
        }

        val completed = mutex.withLock {
            val current = _records.value[key]
            if (current == null || key in cancelledKeys) {
                storage.deleteUri(committedUri)
                return@withLock null
            }
            retryCounts.remove(key)
            clearSpeedLocked(key)
            val done = current.copy(
                filename = plan.filename,
                relativePath = plan.relativePath,
                state = DownloadState.DONE,
                progress = 1f,
                bytesDownloaded = outcome.bytesDownloaded,
                totalBytes = outcome.totalBytes,
                downloadId = null,
                localUri = committedUri,
                permissionDenied = false,
                pauseReason = null,
                updatedAt = clock(),
            )
            save(LinkedHashMap(_records.value).apply { this[key] = done })
            done
        }
        return completed?.takeIf { preferences.saveNotes && it.isCompletedImage }
    }

    private suspend fun handleFailure(
        key: DownloadKey,
        partFile: File,
        outcome: DownloadTransferOutcome.Failed,
        deferredRetries: MutableMap<DownloadKey, Long>,
    ) {
        mutex.withLock {
            val current = _records.value[key]
            if (current == null || key in cancelledKeys) {
                deletePartWithMeta(partFile)
                return@withLock
            }
            clearSpeedLocked(key)
            val error = outcome.error
            if (error.kind == DownloadFailureKind.RETRYABLE) {
                val attempt = (retryCounts[key] ?: 0) + 1
                if (attempt <= maxAutoRetries) {
                    retryCounts[key] = attempt
                    val backoffMs = error.retryAfterMs
                        ?: (BASE_RETRY_BACKOFF_MS * (1L shl (attempt - 1))).coerceAtMost(MAX_RETRY_BACKOFF_MS)
                    deferredRetries[key] = backoffMs
                    val requeued = current.copy(
                        state = DownloadState.QUEUED,
                        pauseReason = DownloadPauseReason.WAITING_TO_RETRY,
                        bytesDownloaded = outcome.bytesDownloaded,
                        totalBytes = outcome.totalBytes,
                        downloadId = null,
                        updatedAt = clock(),
                    )
                    save(LinkedHashMap(_records.value).apply { this[key] = requeued })
                } else {
                    retryCounts.remove(key)
                    val failed = current.copy(
                        state = DownloadState.FAILED,
                        progress = null,
                        localUri = null,
                        downloadId = null,
                        pauseReason = null,
                        bytesDownloaded = outcome.bytesDownloaded,
                        totalBytes = outcome.totalBytes,
                        updatedAt = clock(),
                    )
                    save(LinkedHashMap(_records.value).apply { this[key] = failed })
                }
            } else {
                retryCounts.remove(key)
                deletePartWithMeta(partFile)
                val failed = current.copy(
                    state = DownloadState.FAILED,
                    progress = null,
                    localUri = null,
                    downloadId = null,
                    pauseReason = null,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    updatedAt = clock(),
                )
                save(LinkedHashMap(_records.value).apply { this[key] = failed })
            }
        }
    }

    private fun buildDrainSnapshotLocked(): DownloadDrainSnapshot = buildDrainSnapshot(_records.value.values)

    private fun buildDrainSnapshot(all: Collection<DownloadRecord>): DownloadDrainSnapshot {
        val active = all.filter { it.state == DownloadState.DOWNLOADING }
        val queued = all.count { it.state == DownloadState.QUEUED }
        val remaining = active.size + queued
        val total = active.sumOf { if (it.totalBytes > 0L) it.totalBytes else 0L }
        val downloaded = active.sumOf { it.bytesDownloaded.coerceAtLeast(0L) }
        val allKnown = active.isNotEmpty() && active.all { it.totalBytes > 0L }
        val percent = if (allKnown && total > 0L) {
            ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
        } else {
            null
        }
        return DownloadDrainSnapshot(
            activeCount = active.size,
            remainingCount = remaining,
            progressPercent = percent,
            bytesDownloaded = downloaded,
            totalBytes = total,
        )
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

    private suspend fun ensureLoaded() {
        if (loaded) return
        preferences = store.loadPreferences()
        val loadedRecords = LinkedHashMap<DownloadKey, DownloadRecord>()
        for (record in store.load()) loadedRecords[record.key] = record
        _records.value = loadedRecords
        loaded = true
    }

    private fun clearSpeedLocked(key: DownloadKey) {
        if (key in _speeds.value) _speeds.value = _speeds.value - key
    }

    private fun requeueRecord(record: DownloadRecord, all: Collection<DownloadRecord>, now: Long): DownloadRecord {
        removeLegacyId(record)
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

    private fun completionPlan(record: DownloadRecord, all: Collection<DownloadRecord>): DownloadPaths.Plan =
        if (record.poolId != null && record.relativePath?.startsWith("${DownloadPaths.SINGLES}/") == true) {
            planExistingRecord(record, all)
        } else {
            DownloadPaths.Plan(record.filename, record.relativePath ?: record.filename)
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
            ?: return DownloadPaths.singlePlan(post.site.id, post.id, source.artists.firstOrNull(), source.ext)
        val position = existing.poolPosition ?: 0
        val lastPosition = all.asSequence()
            .filter { it.site == post.site.id && it.poolId == poolId }
            .maxOfOrNull { it.poolPosition ?: 0 } ?: position
        val directory = DownloadPaths.poolDirectory(post.site.id, poolId, existing.poolName)
        val existingWidth = if (existing.relativePath?.substringBeforeLast('/') == directory) {
            existing.filename.takeWhile(Char::isDigit).length
        } else 0
        val width = maxOf(existingWidth, DownloadPaths.indexWidth(maxOf(existing.poolPostCount ?: 0, lastPosition + 1)))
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
        if (!samePath) removeLegacyId(current)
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

    private fun deletePartForRecord(record: DownloadRecord) {
        val relativePath = record.relativePath?.takeIf { it.isNotBlank() } ?: return
        try {
            val part = storage.existingPartFileFor(record.location, relativePath)
            if (part.exists() || partMetaFile(part).exists()) {
                deletePartWithMeta(part)
            }
        } catch (_: Exception) {
            // Best-effort cleanup.
        }
    }

    private fun removeLegacyId(record: DownloadRecord) {
        record.downloadId?.let(legacyCleanup::cancel)
    }

    private fun removeRecord(record: DownloadRecord) {
        removeLegacyId(record)
        deletePartForRecord(record)
        storage.deleteUri(record.localUri)
        deleteDestinationFile(record)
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

    companion object {
        const val DEFAULT_MAX_AUTO_RETRIES = 3
        const val BASE_RETRY_BACKOFF_MS = 2_000L
        const val MAX_RETRY_BACKOFF_MS = 60_000L
    }
}
