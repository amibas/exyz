package net.exyz.app.data

import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal data class DownloadKey(val site: String, val postId: Long)

internal data class DownloadPoolKey(val site: Site, val poolId: Long)

internal enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED }

internal data class DownloadRecord(
    val site: String,
    val postId: Long,
    val filename: String,
    val mime: String,
    val sourceUrl: String,
    val artists: List<String> = emptyList(),
    val rating: String? = null,
    val tags: List<String> = emptyList(),
    val ext: String = "",
    val location: DownloadLocation = DownloadLocation.DOWNLOADS,
    val state: DownloadState = DownloadState.DOWNLOADING,
    val progress: Float? = null,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val downloadId: Long? = null,
    val localUri: String? = null,
    val permissionDenied: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val poolId: Long? = null,
    val poolName: String? = null,
    val poolPosition: Int? = null,
) {
    val key: DownloadKey get() = DownloadKey(site, postId)
    val siteValue: Site get() = Site.fromId(site) ?: Site.E621
    val poolKey: DownloadPoolKey? get() = poolId?.let { DownloadPoolKey(siteValue, it) }
    val isVideo: Boolean
        get() = mime.startsWith("video/", ignoreCase = true) ||
            ext.lowercase(Locale.ROOT) in VIDEO_EXTS
    val isImage: Boolean
        get() = mime.startsWith("image/", ignoreCase = true) ||
            ext.lowercase(Locale.ROOT) in IMAGE_EXTS
}

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
private val VIDEO_EXTS = setOf("mp4", "webm")
private val ALLOWED_EXTS = IMAGE_EXTS + VIDEO_EXTS
private val MIME_TYPES = mapOf(
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "png" to "image/png",
    "webp" to "image/webp",
    "gif" to "image/gif",
    "avif" to "image/avif",
    "mp4" to "video/mp4",
    "webm" to "video/webm",
)
private val NON_ALNUM = Regex("[^a-z0-9]+")

internal data class DownloadSource(
    val url: String,
    val filename: String,
    val mime: String,
    val ext: String,
    val artists: List<String>,
)

private val DownloadLocation.directory: String
    get() = when (this) {
        DownloadLocation.DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
        DownloadLocation.PICTURES -> Environment.DIRECTORY_PICTURES
        DownloadLocation.MOVIES -> Environment.DIRECTORY_MOVIES
    }

internal object Downloads {
    const val USER_AGENT = "Exyz/0.1.0 (native Android client)"
    const val FOLDER = "Exyz"

    private const val PREFS_NAME = "exyz_downloads"
    private const val LEGACY_KEY_PREFIX = "post_"
    private const val DATA_FILE = "downloads.json"

    private val _records = MutableStateFlow<Map<DownloadKey, DownloadRecord>>(emptyMap())
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = _records.asStateFlow()
    private val _speeds = MutableStateFlow<Map<DownloadKey, Long>>(emptyMap())
    val speeds: StateFlow<Map<DownloadKey, Long>> = _speeds.asStateFlow()
    private val speedSamples = mutableMapOf<DownloadKey, Pair<Long, Long>>()
    private val mutex = Mutex()
    private var loaded = false
    private var preferences = DownloadPreferences()
    private var dao: DownloadDao? = null

    fun key(postId: Long, site: Site): DownloadKey = DownloadKey(site.id, postId)

    fun key(post: Post): DownloadKey = DownloadKey(post.site.id, post.id)

    fun record(postId: Long, site: Site): DownloadRecord? =
        _records.value[key(postId, site)]

    fun record(post: Post): DownloadRecord? = _records.value[key(post)]

    fun localRecord(postId: Long, site: Site): DownloadRecord? =
        _records.value[key(postId, site)]?.takeIf {
            it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
        }

    fun localRecord(post: Post): DownloadRecord? = localRecord(post.id, post.site)

    fun source(post: Post): DownloadSource? {
        val raw = post.original.trim()
        if (!raw.startsWith("https://", ignoreCase = true)) return null
        val uri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.path?.contains("/sample/", ignoreCase = true) == true) return null
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
            ?.takeIf { it in ALLOWED_EXTS }
            ?: post.ext.trim().lowercase(Locale.ROOT).takeIf { it in ALLOWED_EXTS }
            ?: return null
        val mime = MIME_TYPES[ext] ?: return null
        val artist = post.artists.firstOrNull()?.let(::slug).orEmpty()
        val base = if (artist.isEmpty()) "exyz_${post.site.id}_${post.id}"
        else "exyz_${post.site.id}_${post.id}_$artist"
        return DownloadSource(raw, "$base.$ext", mime, ext, post.artists)
    }

    fun needsStoragePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    suspend fun initialize(context: Context) = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        syncLocked(app, activeOnly = false)
    }

    suspend fun sync(context: Context, activeOnly: Boolean = false) = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        syncLocked(app, activeOnly)
    }

    suspend fun updateSettings(context: Context, preferences: DownloadPreferences) = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val normalized = preferences.copy(maxConcurrent = preferences.maxConcurrent.coerceAtLeast(1))
        SettingsRepository.get(app).edit { it.copy(downloadPreferences = normalized) }
        this.preferences = normalized
        val updated = LinkedHashMap(_records.value)
        if (drainQueueLocked(app, updated, System.currentTimeMillis())) save(app, updated)
    }

    suspend fun start(context: Context, post: Post): Boolean = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val source = source(post) ?: return false
        val key = key(post)
        syncLocked(app, activeOnly = false)
        val current = _records.value[key]
        if (current?.state == DownloadState.DOWNLOADING || current?.state == DownloadState.QUEUED) return false
        if (current?.state == DownloadState.DONE && isReadable(app, current.localUri)) return false
        val now = System.currentTimeMillis()
        if (needsStoragePermission(app)) {
            val failed = recordFrom(post, source, current, DownloadState.FAILED, permissionDenied = true, now = now)
            save(app, _records.value + (key to failed))
            return false
        }
        current?.downloadId?.let { old -> removeDownload(app, old) }
        val updated = LinkedHashMap(_records.value)
        updated[key] = recordFrom(post, source, current, DownloadState.QUEUED, now = now)
        drainQueueLocked(app, updated, now)
        save(app, updated)
        return updated[key]?.state == DownloadState.DOWNLOADING || updated[key]?.state == DownloadState.QUEUED
    }

    suspend fun startPool(
        context: Context,
        poolId: Long,
        poolName: String,
        posts: List<Post>,
    ): Int = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        if (posts.isEmpty()) return@withLock 0
        syncLocked(app, activeOnly = false)
        val now = System.currentTimeMillis()
        val updated = LinkedHashMap(_records.value)
        val permissionNeeded = needsStoragePermission(app)
        var queued = 0
        for ((position, post) in posts.withIndex()) {
            val source = source(post) ?: continue
            val key = key(post)
            val current = updated[key]
            val pool = { record: DownloadRecord ->
                record.copy(poolId = poolId, poolName = poolName.ifBlank { null }, poolPosition = position, updatedAt = now)
            }
            if (current?.state == DownloadState.DOWNLOADING || current?.state == DownloadState.QUEUED) {
                updated[key] = pool(current)
                continue
            }
            if (current?.state == DownloadState.DONE && isReadable(app, current.localUri)) {
                updated[key] = pool(current)
                continue
            }
            if (permissionNeeded) {
                updated[key] = pool(recordFrom(post, source, current, DownloadState.FAILED, permissionDenied = true, now = now))
                continue
            }
            current?.downloadId?.let { old -> removeDownload(app, old) }
            updated[key] = pool(recordFrom(post, source, current, DownloadState.QUEUED, now = now))
            queued++
        }
        drainQueueLocked(app, updated, now)
        save(app, updated)
        queued
    }

    suspend fun retry(context: Context, key: DownloadKey): Boolean = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val current = _records.value[key] ?: return false
        if (current.state == DownloadState.DOWNLOADING || current.state == DownloadState.QUEUED) return false
        if (!current.sourceUrl.startsWith("https://", ignoreCase = true)) return false
        val now = System.currentTimeMillis()
        if (needsStoragePermission(app)) {
            save(app, _records.value + (key to current.copy(
                state = DownloadState.FAILED, permissionDenied = true, updatedAt = now,
            )))
            return false
        }
        current.downloadId?.let { old -> removeDownload(app, old) }
        val updated = LinkedHashMap(_records.value)
        updated[key] = current.copy(
            state = DownloadState.QUEUED,
            progress = null,
            bytesDownloaded = 0L,
            totalBytes = -1L,
            downloadId = null,
            localUri = null,
            permissionDenied = false,
            updatedAt = now,
        )
        drainQueueLocked(app, updated, now)
        save(app, updated)
        return updated[key]?.state == DownloadState.DOWNLOADING || updated[key]?.state == DownloadState.QUEUED
    }

    suspend fun permissionDenied(context: Context, post: Post) {
        mutex.withLock {
            val app = context.applicationContext
            ensureLoaded(app)
            val source = source(post) ?: return@withLock
            val key = key(post)
            val current = _records.value[key]
            val now = System.currentTimeMillis()
            save(app, _records.value + (key to recordFrom(
                post, source, current, DownloadState.FAILED, permissionDenied = true, now = now,
            )))
        }
    }

    suspend fun permissionDenied(context: Context, key: DownloadKey) = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val current = _records.value[key] ?: return@withLock
        save(app, _records.value + (key to current.copy(
            state = DownloadState.FAILED, permissionDenied = true, updatedAt = System.currentTimeMillis(),
        )))
    }

    suspend fun cancel(context: Context, key: DownloadKey): Boolean = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val current = _records.value[key] ?: return false
        current.downloadId?.let { id -> removeDownload(app, id) }
        deleteLocalFile(app, current.localUri)
        val updated = LinkedHashMap(_records.value)
        updated.remove(key)
        drainQueueLocked(app, updated, System.currentTimeMillis())
        save(app, updated)
        return true
    }

    suspend fun delete(context: Context, key: DownloadKey): Boolean = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val current = _records.value[key] ?: return false
        current.downloadId?.let { id -> removeDownload(app, id) }
        deleteLocalFile(app, current.localUri)
        val updated = LinkedHashMap(_records.value)
        updated.remove(key)
        drainQueueLocked(app, updated, System.currentTimeMillis())
        save(app, updated)
        return true
    }

    suspend fun deletePool(context: Context, pool: DownloadPoolKey): Int = mutex.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val updated = LinkedHashMap(_records.value)
        val targets = updated.values.filter { it.site == pool.site.id && it.poolId == pool.poolId }
        for (current in targets) {
            current.downloadId?.let { id -> removeDownload(app, id) }
            deleteLocalFile(app, current.localUri)
            updated.remove(current.key)
        }
        if (targets.isNotEmpty()) {
            drainQueueLocked(app, updated, System.currentTimeMillis())
            save(app, updated)
        }
        return targets.size
    }

    fun open(context: Context, record: DownloadRecord): Boolean {
        if (record.state != DownloadState.DONE) return false
        val localUri = record.localUri?.takeIf { it.isNotBlank() } ?: return false
        val uri = try {
            val parsed = Uri.parse(localUri)
            val shareUri = if (parsed.scheme.equals("file", ignoreCase = true)) {
                val file = parsed.path?.let(::File) ?: return false
                if (!file.isFile) return false
                if (readableFile(file)) {
                    FileProvider.getUriForFile(
                        context,
                        "${context.applicationContext.packageName}.downloads",
                        file,
                    )
                } else {
                    displayUri(context, record)?.let(Uri::parse)
                }
            } else {
                parsed
            }
            shareUri ?: return false
        } catch (_: Exception) {
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mime.ifBlank { "*/*" })
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.applicationContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun ensureLoaded(app: Context) {
        if (loaded) return
        val downloadDao = AppDatabase.get(app).downloadDao().also { dao = it }
        preferences = SettingsRepository.get(app).settings.value.downloadPreferences
        val loadedRecords = LinkedHashMap<DownloadKey, DownloadRecord>()
        for (entity in downloadDao.loadAll()) {
            entity.toRecord()?.let { loadedRecords[it.key] = it }
        }
        var migrated = false
        for (record in readRecords(app)) {
            if (loadedRecords[record.key] == null) {
                loadedRecords[record.key] = record
                migrated = true
            }
        }
        for ((key, record) in migrateLegacy(app)) {
            if (loadedRecords[key] == null) {
                loadedRecords[key] = record
                migrated = true
            }
        }
        if (migrated) {
            if (persist(app, loadedRecords)) dataFile(app).delete()
        } else {
            dataFile(app).delete()
        }
        _records.value = loadedRecords
        loaded = true
    }

    private suspend fun syncLocked(app: Context, activeOnly: Boolean) {
        val current = _records.value
        if (current.isEmpty()) return
        val candidates = if (activeOnly) {
            current.values.filter { it.state == DownloadState.DOWNLOADING }
        } else {
            current.values.toList()
        }
        val ids = candidates.mapNotNull { it.downloadId }.distinct().toLongArray()
        val snapshots = if (ids.isNotEmpty()) querySnapshots(app, ids) else emptyMap()
        val now = System.currentTimeMillis()
        val updated = LinkedHashMap(current)
        val nextSpeeds = LinkedHashMap<DownloadKey, Long>()
        var changed = false
        var persist = false
        for (record in candidates) {
            val next = reconcile(app, record, record.downloadId?.let(snapshots::get), now)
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
        if (drainQueueLocked(app, updated, now)) {
            changed = true
            persist = true
        }
        if (changed) {
            _records.value = updated
            if (persist) persist(app, updated)
        }
        if (_speeds.value != nextSpeeds) _speeds.value = nextSpeeds
    }

    private fun updateSpeed(key: DownloadKey, record: DownloadRecord, now: Long): Long {
        if (record.state != DownloadState.DOWNLOADING) {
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
        app: Context,
        record: DownloadRecord,
        snapshot: Snapshot?,
        now: Long,
    ): DownloadRecord {
        if (snapshot == null) {
            return when (record.state) {
                DownloadState.DOWNLOADING -> {
                    deleteDestinationFile(record)
                    record.copy(
                        state = DownloadState.FAILED, downloadId = null, progress = null,
                        localUri = null, updatedAt = now,
                    )
                }
                DownloadState.DONE -> if (isReadable(app, record.localUri)) {
                    record
                } else {
                    deleteLocalFile(app, record.localUri)
                    record.copy(state = DownloadState.FAILED, localUri = null, updatedAt = now)
                }
                DownloadState.QUEUED, DownloadState.FAILED -> record
            }
        }
        return when (snapshot.status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                val localUri = snapshot.localUri ?: record.localUri
                val expectedBytes = snapshot.totalBytes.takeIf { it > 0L }
                    ?: snapshot.bytesDownloaded.takeIf { it > 0L }
                    ?: -1L
                if (localUri != null && completedFileValid(app, localUri, expectedBytes)) {
                    record.copy(
                        state = DownloadState.DONE,
                        progress = 1f,
                        bytesDownloaded = snapshot.bytesDownloaded,
                        totalBytes = snapshot.totalBytes,
                        downloadId = snapshot.id,
                        localUri = localUri,
                        permissionDenied = false,
                        updatedAt = if (record.state == DownloadState.DONE) record.updatedAt else now,
                    )
                } else {
                    deleteLocalFile(app, localUri)
                    record.copy(
                        state = DownloadState.FAILED,
                        progress = null,
                        downloadId = snapshot.id,
                        localUri = null,
                        updatedAt = now,
                    )
                }
            }
            DownloadManager.STATUS_FAILED -> {
                deleteLocalFile(app, snapshot.localUri ?: record.localUri)
                deleteDestinationFile(record)
                record.copy(
                    state = DownloadState.FAILED,
                    progress = null,
                    bytesDownloaded = snapshot.bytesDownloaded,
                    totalBytes = snapshot.totalBytes,
                    downloadId = snapshot.id,
                    localUri = null,
                    permissionDenied = false,
                    updatedAt = now,
                )
            }
            else -> record.copy(
                state = DownloadState.DOWNLOADING,
                progress = snapshot.progress,
                bytesDownloaded = snapshot.bytesDownloaded,
                totalBytes = snapshot.totalBytes,
                downloadId = snapshot.id,
                permissionDenied = false,
            )
        }
    }

    private fun migrateLegacy(app: Context): Map<DownloadKey, DownloadRecord> {
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = prefs.all.filterKeys { it.startsWith(LEGACY_KEY_PREFIX) }
        if (entries.isEmpty()) return emptyMap()
        val ids = entries.values.mapNotNull { (it as? Long)?.takeIf { id -> id > 0 } }.distinct()
        val snapshots = querySnapshots(app, ids.toLongArray())
        val now = System.currentTimeMillis()
        val migrated = LinkedHashMap<DownloadKey, DownloadRecord>()
        for ((prefKey, value) in entries) {
            val postId = prefKey.removePrefix(LEGACY_KEY_PREFIX).toLongOrNull() ?: continue
            val downloadId = (value as? Long)?.takeIf { it > 0 } ?: continue
            val snapshot = snapshots[downloadId] ?: continue
            val title = snapshot.title?.takeIf { it.isNotBlank() }
                ?: "exyz_$postId"
            val mime = snapshot.mime?.takeIf { it.isNotBlank() }
                ?: MIME_TYPES[title.substringAfterLast('.', "").lowercase(Locale.ROOT)]
                ?: "application/octet-stream"
            val state = when (snapshot.status) {
                DownloadManager.STATUS_SUCCESSFUL -> DownloadState.DONE
                DownloadManager.STATUS_FAILED -> DownloadState.FAILED
                else -> DownloadState.DOWNLOADING
            }
            val record = DownloadRecord(
                site = Site.E621.id,
                postId = postId,
                filename = title,
                mime = mime,
                sourceUrl = snapshot.uri.orEmpty(),
                ext = title.substringAfterLast('.', "").lowercase(Locale.ROOT),
                state = state,
                progress = snapshot.progress,
                bytesDownloaded = snapshot.bytesDownloaded,
                totalBytes = snapshot.totalBytes,
                downloadId = downloadId,
                localUri = snapshot.localUri,
                permissionDenied = false,
                createdAt = now,
                updatedAt = now,
            )
            migrated[record.key] = record
        }
        prefs.edit().apply {
            entries.keys.forEach { remove(it) }
        }.apply()
        return migrated
    }

    private fun querySnapshots(context: Context, ids: LongArray): Map<Long, Snapshot> {
        if (ids.isEmpty()) return emptyMap()
        val manager = context.getSystemService(DownloadManager::class.java) ?: return emptyMap()
        val cursor = try {
            manager.query(DownloadManager.Query().setFilterById(*ids))
        } catch (_: Exception) {
            return emptyMap()
        }
        val result = HashMap<Long, Snapshot>(ids.size)
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.longOrZero(DownloadManager.COLUMN_ID)
                if (id <= 0) continue
                val total = c.longOrZero(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val bytes = c.longOrZero(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val status = c.intOrZero(DownloadManager.COLUMN_STATUS)
                result[id] = Snapshot(
                    id = id,
                    status = status,
                    title = c.stringOrNull(DownloadManager.COLUMN_TITLE),
                    mime = c.stringOrNull("mime_type"),
                    uri = c.stringOrNull(DownloadManager.COLUMN_URI),
                    localUri = c.stringOrNull(DownloadManager.COLUMN_LOCAL_URI),
                    bytesDownloaded = bytes,
                    totalBytes = if (total > 0) total else -1L,
                    progress = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null,
                )
            }
        }
        return result
    }

    private fun drainQueueLocked(
        app: Context,
        records: MutableMap<DownloadKey, DownloadRecord>,
        now: Long,
    ): Boolean {
        var changed = false
        while (records.values.count { it.state == DownloadState.DOWNLOADING } < preferences.maxConcurrent.coerceAtLeast(1)) {
            val next = records.values.filter { it.state == DownloadState.QUEUED }
                .minByOrNull { it.createdAt } ?: break
            val started = enqueueLocked(app, next, now)
            changed = true
            if (started != null) {
                records[next.key] = started
            } else {
                records[next.key] = next.copy(state = DownloadState.FAILED, updatedAt = now)
            }
        }
        return changed
    }

    private fun enqueueLocked(app: Context, record: DownloadRecord, now: Long): DownloadRecord? {
        val manager = app.getSystemService(DownloadManager::class.java) ?: return null
        return try {
            deleteDestinationFile(record)
            val id = manager.enqueue(newRequest(record))
            record.copy(
                state = DownloadState.DOWNLOADING,
                progress = null,
                bytesDownloaded = 0L,
                totalBytes = -1L,
                downloadId = id,
                localUri = null,
                permissionDenied = false,
                updatedAt = now,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun newRequest(record: DownloadRecord): DownloadManager.Request =
        DownloadManager.Request(Uri.parse(record.sourceUrl))
            .setTitle(record.filename)
            .setDescription("Exyz")
            .setMimeType(record.mime)
            .addRequestHeader("User-Agent", USER_AGENT)
            .setAllowedOverMetered(!preferences.wifiOnly)
            .setAllowedOverRoaming(!preferences.wifiOnly)
            .setNotificationVisibility(
                if (preferences.showNotification) DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                else DownloadManager.Request.VISIBILITY_HIDDEN,
            )
            .setDestinationInExternalPublicDir(record.location.directory, "$FOLDER/${record.filename}")

    private fun recordFrom(
        post: Post,
        source: DownloadSource,
        existing: DownloadRecord?,
        state: DownloadState,
        downloadId: Long? = null,
        permissionDenied: Boolean = false,
        now: Long,
    ): DownloadRecord = DownloadRecord(
        site = post.site.id,
        postId = post.id,
        filename = source.filename,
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
        permissionDenied = permissionDenied,
        createdAt = existing?.createdAt ?: now,
        updatedAt = now,
        poolId = existing?.poolId,
        poolName = existing?.poolName,
        poolPosition = existing?.poolPosition,
    )

    fun displayUri(context: Context, record: DownloadRecord): String? {
        if (record.state != DownloadState.DONE) return null
        val raw = record.localUri?.takeIf { it.isNotBlank() } ?: return null
        val parsed = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return null
        }
        if (!parsed.scheme.equals("file", ignoreCase = true)) {
            return raw.takeIf { isReadable(context, it) }
        }
        val file = parsed.path?.let(::File) ?: return null
        if (!file.isFile) return null
        if (readableFile(file)) return raw
        val downloadUri = record.downloadId?.let { id ->
            try {
                context.getSystemService(DownloadManager::class.java)
                    ?.getUriForDownloadedFile(id)?.toString()
            } catch (_: Exception) {
                null
            }
        }
        return downloadUri?.takeIf { isReadable(context, it) }
    }

    private fun readableFile(file: File): Boolean = try {
        file.inputStream().use { true }
    } catch (_: Exception) {
        false
    }

    private fun deleteDestinationFile(record: DownloadRecord) {
        try {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(record.location.directory)
            File(File(dir, FOLDER), record.filename).delete()
        } catch (_: Exception) {
            // Best-effort cleanup of a partial file from a previous attempt.
        }
    }

    private fun isReadable(context: Context, localUri: String?): Boolean {
        if (localUri.isNullOrBlank()) return false
        val uri = Uri.parse(localUri)
        return try {
            when (uri.scheme?.lowercase(Locale.ROOT)) {
                "file" -> uri.path?.let { readableFile(File(it)) } == true
                else -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun localSize(context: Context, localUri: String): Long? {
        return try {
            val uri = Uri.parse(localUri)
            when (uri.scheme?.lowercase(Locale.ROOT)) {
                "file" -> uri.path?.let { File(it).length() }
                else -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    descriptor.length.takeIf { it >= 0L }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun hasValidMediaHeader(context: Context, localUri: String): Boolean {
        return try {
            val uri = Uri.parse(localUri)
            val stream = when (uri.scheme?.lowercase(Locale.ROOT)) {
                "file" -> uri.path?.let { File(it).inputStream() } ?: return false
                else -> context.contentResolver.openInputStream(uri) ?: return false
            }
            stream.use { input ->
                val header = ByteArray(16)
                var read = 0
                while (read < header.size) {
                    val count = input.read(header, read, header.size - read)
                    if (count <= 0) break
                    read += count
                }
                fun byte(index: Int) = header[index].toInt() and 0xFF
                val jpeg = read >= 3 && byte(0) == 0xFF && byte(1) == 0xD8 && byte(2) == 0xFF
                val png = read >= 8 && byte(0) == 0x89 && byte(1) == 0x50 &&
                    byte(2) == 0x4E && byte(3) == 0x47
                val gif = read >= 4 && byte(0) == 0x47 && byte(1) == 0x49 &&
                    byte(2) == 0x46 && byte(3) == 0x38
                val webp = read >= 12 && byte(0) == 0x52 && byte(1) == 0x49 &&
                    byte(2) == 0x46 && byte(3) == 0x46 &&
                    byte(8) == 0x57 && byte(9) == 0x45 &&
                    byte(10) == 0x42 && byte(11) == 0x50
                val isoBmff = read >= 8 && byte(4) == 0x66 && byte(5) == 0x74 &&
                    byte(6) == 0x79 && byte(7) == 0x70
                val webm = read >= 4 && byte(0) == 0x1A && byte(1) == 0x45 &&
                    byte(2) == 0xDF && byte(3) == 0xA3
                jpeg || png || gif || webp || isoBmff || webm
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun completedFileValid(context: Context, localUri: String, expectedBytes: Long): Boolean {
        if (!isReadable(context, localUri)) return false
        val size = localSize(context, localUri)
        if (size != null && size <= 0L) return false
        if (expectedBytes > 0L && size != null && size < expectedBytes) return false
        return hasValidMediaHeader(context, localUri)
    }

    private fun removeDownload(context: Context, id: Long) {
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(id)
        } catch (_: Exception) {
            // The system already removed the task.
        }
    }

    private fun deleteLocalFile(context: Context, localUri: String?) {
        if (localUri.isNullOrBlank()) return
        val uri = Uri.parse(localUri)
        try {
            when (uri.scheme?.lowercase(Locale.ROOT)) {
                "file" -> uri.path?.let { File(it).delete() }
                else -> context.contentResolver.delete(uri, null, null)
            }
        } catch (_: Exception) {
            // The provider may already have removed the file.
        }
    }

    private suspend fun save(context: Context, updated: Map<DownloadKey, DownloadRecord>) {
        _records.value = updated
        persist(context, updated)
    }

    private suspend fun persist(context: Context, records: Map<DownloadKey, DownloadRecord>): Boolean {
        val downloadDao = dao ?: AppDatabase.get(context).downloadDao().also { dao = it }
        return try {
            downloadDao.replaceAll(records.values.sortedBy { it.createdAt }.map { it.toEntity() })
            true
        } catch (_: Exception) {
            // Keep the in-memory state usable if storage is temporarily unavailable.
            false
        }
    }

    private fun readRecords(context: Context): List<DownloadRecord> {
        val file = dataFile(context)
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    obj.toRecord()?.let(::add)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun dataFile(context: Context): File = File(context.applicationContext.filesDir, DATA_FILE)

    private fun slug(value: String): String =
        value.lowercase(Locale.ROOT).replace(NON_ALNUM, "_").trim('_').take(40).trim('_')

    private fun JSONObject.toRecord(): DownloadRecord? {
        val postId = optLong("postId", 0L)
        if (postId <= 0L) return null
        val filename = stringOrEmpty("filename")
        if (filename.isBlank()) return null
        val state = DownloadState.entries.firstOrNull { it.name == optString("state") }
            ?: DownloadState.FAILED
        val artists = optJSONArray("artists")?.let { array ->
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.opt(index)
                    if (value != null && value !== JSONObject.NULL) add(value.toString())
                }
            }
        }.orEmpty()
        val tags = optJSONArray("tags")?.let { array ->
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.opt(index)
                    if (value != null && value !== JSONObject.NULL) add(value.toString())
                }
            }
        }.orEmpty()
        return DownloadRecord(
            site = optString("site").ifBlank { Site.E621.id },
            postId = postId,
            filename = filename,
            mime = stringOrEmpty("mime"),
            sourceUrl = stringOrEmpty("sourceUrl"),
            artists = artists,
            rating = nullableString("rating"),
            tags = tags,
            ext = stringOrEmpty("ext"),
            location = DownloadLocation.entries.firstOrNull { it.name == optString("location") }
                ?: DownloadLocation.DOWNLOADS,
            state = state,
            progress = if (has("progress") && !isNull("progress")) optDouble("progress").toFloat() else null,
            bytesDownloaded = optLong("bytesDownloaded", 0L),
            totalBytes = optLong("totalBytes", -1L),
            downloadId = nullableLong("downloadId"),
            localUri = nullableString("localUri"),
            permissionDenied = optBoolean("permissionDenied", false),
            createdAt = optLong("createdAt", 0L),
            updatedAt = optLong("updatedAt", 0L),
            poolId = nullableLong("poolId"),
            poolName = nullableString("poolName"),
            poolPosition = if (has("poolPosition") && !isNull("poolPosition")) optInt("poolPosition") else null,
        )
    }

    private fun JSONObject.stringOrEmpty(key: String): String =
        if (!has(key) || isNull(key)) "" else optString(key, "")

    private fun JSONObject.nullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key, "").takeIf { it.isNotBlank() }

    private fun JSONObject.nullableLong(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key, 0L).takeIf { it > 0L }

    private fun Cursor.stringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index) else null
    }

    private fun Cursor.longOrZero(column: String): Long {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getLong(index) else 0L
    }

    private fun Cursor.intOrZero(column: String): Int {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getInt(index) else 0
    }

    private data class Snapshot(
        val id: Long,
        val status: Int,
        val title: String?,
        val mime: String?,
        val uri: String?,
        val localUri: String?,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val progress: Float?,
    )
}
