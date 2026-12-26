package net.exyz.app.data

import android.Manifest
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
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
    val relativePath: String? = null,
    val permissionDenied: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val poolId: Long? = null,
    val poolName: String? = null,
    val poolPosition: Int? = null,
    val poolPostCount: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val hasNotes: Boolean? = null,
    val pauseReason: DownloadPauseReason? = null,
) {
    val key: DownloadKey get() = DownloadKey(site, postId)
    val siteValue: Site get() = Site.fromId(site) ?: Site.E621
    val poolKey: DownloadPoolKey? get() = poolId?.let { DownloadPoolKey(siteValue, it) }
    val isCompletedPrivate: Boolean
        get() = state == DownloadState.DONE && location == DownloadLocation.PRIVATE
    val isVideo: Boolean
        get() = mime.startsWith("video/", ignoreCase = true) ||
            ext.lowercase(Locale.ROOT) in VIDEO_EXTS
    val isImage: Boolean
        get() = mime.startsWith("image/", ignoreCase = true) ||
            ext.lowercase(Locale.ROOT) in IMAGE_EXTS
    val isCompletedImage: Boolean
        get() = state == DownloadState.DONE && isImage
    val hasNoteProjectionMetadata: Boolean
        get() = (width ?: 0) > 0 && (height ?: 0) > 0 && hasNotes != null
}

/** Post projection metadata persisted with a download for offline Notes. */
internal data class PostNoteMetadata(
    val width: Int,
    val height: Int,
    val hasNotes: Boolean,
)

/** Minimal Post reconstructed from stored download metadata for offline reading. */
internal fun DownloadRecord.toLocalPost(): Post = Post(
    id = postId,
    preview = "",
    sample = "",
    original = sourceUrl,
    video = "",
    ext = ext,
    width = (width ?: 0).coerceAtLeast(0),
    height = (height ?: 0).coerceAtLeast(0),
    score = 0,
    favorites = 0,
    rating = rating?.trim().orEmpty(),
    artists = artists,
    tags = tags,
    description = "",
    favorited = false,
    site = siteValue,
    hasNotes = hasNotes ?: false,
)

internal val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
internal val VIDEO_EXTS = setOf("mp4", "webm")
internal val ALLOWED_EXTS = IMAGE_EXTS + VIDEO_EXTS
internal val MIME_TYPES = mapOf(
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "png" to "image/png",
    "webp" to "image/webp",
    "gif" to "image/gif",
    "avif" to "image/avif",
    "mp4" to "video/mp4",
    "webm" to "video/webm",
)

internal data class DownloadSource(
    val url: String,
    val filename: String,
    val mime: String,
    val ext: String,
    val artists: List<String>,
)

private const val PREFS_NAME = "exyz_downloads"
private const val LEGACY_KEY_PREFIX = "post_"
private const val DATA_FILE = "downloads.json"

internal object Downloads {
    const val FOLDER = DownloadPaths.ROOT

    private val recordFlow = MutableStateFlow<Map<DownloadKey, DownloadRecord>>(emptyMap())
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = recordFlow.asStateFlow()
    private val speedFlow = MutableStateFlow<Map<DownloadKey, Long>>(emptyMap())
    val speeds: StateFlow<Map<DownloadKey, Long>> = speedFlow.asStateFlow()

    @Volatile
    private var adapters: AndroidAdapters? = null

    private class AndroidAdapters(
        val storage: AndroidDownloadStorage,
        val transfer: AndroidDownloadTransfer,
        val engine: DownloadEngine,
    )

    private fun adapters(context: Context): AndroidAdapters {
        adapters?.let { return it }
        return synchronized(this) {
            adapters ?: run {
                val app = context.applicationContext
                val storage = AndroidDownloadStorage(app)
                val transfer = AndroidDownloadTransfer(app)
                val store = AndroidDownloadStore(app, transfer)
                val engine = DownloadEngine(
                    store = store,
                    storage = storage,
                    transfer = transfer,
                    _records = recordFlow,
                    _speeds = speedFlow,
                    permissionRequired = { location -> needsStoragePermission(app, location) },
                )
                AndroidAdapters(storage, transfer, engine).also { adapters = it }
            }
        }
    }

    private fun engine(context: Context): DownloadEngine = adapters(context).engine

    fun key(postId: Long, site: Site): DownloadKey = DownloadKey(site.id, postId)

    fun key(post: Post): DownloadKey = DownloadKey(post.site.id, post.id)

    fun record(postId: Long, site: Site): DownloadRecord? =
        recordFlow.value[DownloadKey(site.id, postId)]

    fun record(post: Post): DownloadRecord? = recordFlow.value[key(post)]

    fun localRecord(postId: Long, site: Site): DownloadRecord? =
        recordFlow.value[DownloadKey(site.id, postId)]?.takeIf {
            it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
        }

    fun localRecord(post: Post): DownloadRecord? = localRecord(post.id, post.site)

    fun source(post: Post): DownloadSource? = downloadSource(post)

    fun needsStoragePermission(
        context: Context,
        location: DownloadLocation = SettingsRepository.get(context).settings.value.downloadPreferences.location,
    ): Boolean = requiresLegacyStoragePermission(location, Build.VERSION.SDK_INT) {
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun initialize(context: Context) = engine(context).initialize()

    suspend fun sync(context: Context, activeOnly: Boolean = false) = engine(context).sync(activeOnly)

    suspend fun updateSettings(context: Context, preferences: DownloadPreferences) =
        engine(context).updateSettings(preferences)

    suspend fun updatePostMetadata(
        context: Context,
        key: DownloadKey,
        metadata: PostNoteMetadata,
    ): Boolean = engine(context).updatePostMetadata(key, metadata)

    suspend fun start(context: Context, post: Post): Boolean = engine(context).start(post)

    suspend fun poolNeedsStoragePermission(context: Context, posts: List<Post>): Boolean =
        engine(context).poolNeedsStoragePermission(posts)

    suspend fun startPool(
        context: Context,
        poolId: Long,
        poolName: String,
        posts: List<Post>,
        poolPostIds: List<Long>,
    ): Int = engine(context).startPool(poolId, poolName, posts, poolPostIds)

    suspend fun retry(context: Context, key: DownloadKey): Boolean = engine(context).retry(key)

    suspend fun retryPoolFailed(context: Context, site: Site, poolId: Long): Int =
        engine(context).retryPoolFailed(site, poolId)

    suspend fun permissionDenied(context: Context, post: Post) =
        engine(context).permissionDenied(post)

    suspend fun permissionDenied(context: Context, key: DownloadKey) =
        engine(context).permissionDenied(key)

    suspend fun cancel(context: Context, key: DownloadKey): Boolean = engine(context).cancel(key)

    suspend fun delete(context: Context, key: DownloadKey): Boolean = engine(context).delete(key)

    suspend fun deletePool(context: Context, pool: DownloadPoolKey): Int =
        engine(context).deletePool(pool)

    suspend fun exportDownload(context: Context, key: DownloadKey): DownloadExportResult =
        withContext(Dispatchers.IO) { engine(context).exportDownload(key) }

    suspend fun exportPool(context: Context, pool: DownloadPoolKey): DownloadExportResult =
        withContext(Dispatchers.IO) { engine(context).exportPool(pool) }

    fun open(context: Context, record: DownloadRecord): Boolean {
        val uri = externalUri(context, record) ?: return false
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mime.ifBlank { "*/*" })
            grantMediaReadAccess(uri)
        }
        return launchExternal(context, intent)
    }

    suspend fun share(context: Context, record: DownloadRecord): Boolean {
        val uri = withContext(Dispatchers.IO) { externalUri(context, record) } ?: return false
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = record.mime.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            grantMediaReadAccess(uri)
        }
        return launchExternal(context, Intent.createChooser(intent, null))
    }

    private fun externalUri(context: Context, record: DownloadRecord): Uri? {
        val uri = displayUri(context, record)?.let(Uri::parse) ?: return null
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            ContentResolver.SCHEME_CONTENT -> uri
            ContentResolver.SCHEME_FILE -> {
                val file = uri.path?.let(::File) ?: return null
                try {
                    FileProvider.getUriForFile(context, "${context.packageName}.downloads", file)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            else -> null
        }
    }

    private fun Intent.grantMediaReadAccess(uri: Uri) {
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun launchExternal(context: Context, intent: Intent): Boolean = try {
        context.applicationContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    fun displayUri(context: Context, record: DownloadRecord): String? {
        if (record.state != DownloadState.DONE) return null
        val raw = record.localUri?.takeIf { it.isNotBlank() } ?: return null
        val parsed = try {
            raw.toUri()
        } catch (_: Exception) {
            return null
        }
        val androidAdapters = adapters(context)
        if (!parsed.scheme.equals("file", ignoreCase = true)) {
            return raw.takeIf { androidAdapters.storage.isReadable(it) }
        }
        if (androidAdapters.storage.isReadable(raw)) return raw
        val downloadUri = record.downloadId?.let { id ->
            try {
                androidAdapters.transfer.downloadedUri(id)
            } catch (_: Exception) {
                null
            }
        }
        return downloadUri?.takeIf { androidAdapters.storage.isReadable(it) }
    }
}

internal inline fun requiresLegacyStoragePermission(
    location: DownloadLocation,
    sdkInt: Int,
    permissionGranted: () -> Boolean,
): Boolean = location != DownloadLocation.PRIVATE && sdkInt <= Build.VERSION_CODES.P && !permissionGranted()

private class AndroidDownloadStore(
    private val app: Context,
    private val transfer: DownloadTransfer,
) : DownloadStore {
    override suspend fun load(): List<DownloadRecord> {
        val downloadDao = AppDatabase.get(app).downloadDao()
        val loaded = LinkedHashMap<DownloadKey, DownloadRecord>()
        for (entity in downloadDao.loadAll()) {
            entity.toRecord()?.let { loaded[it.key] = it }
        }
        var migrated = false
        for (record in readRecords()) {
            if (loaded[record.key] == null) {
                loaded[record.key] = record
                migrated = true
            }
        }
        for ((key, record) in migrateLegacy()) {
            if (loaded[key] == null) {
                loaded[key] = record
                migrated = true
            }
        }
        if (migrated) {
            if (persist(downloadDao, loaded.values)) dataFile().delete()
        } else {
            dataFile().delete()
        }
        return loaded.values.toList()
    }

    override suspend fun save(records: List<DownloadRecord>, removedNotes: Collection<DownloadKey>): Boolean =
        persist(AppDatabase.get(app).downloadDao(), records, removedNotes)

    override suspend fun loadPreferences(): DownloadPreferences =
        SettingsRepository.get(app).currentSettings().downloadPreferences

    override suspend fun savePreferences(preferences: DownloadPreferences) {
        SettingsRepository.get(app).edit { it.copy(downloadPreferences = preferences) }
    }

    private suspend fun persist(
        downloadDao: DownloadDao,
        records: Collection<DownloadRecord>,
        removedNotes: Collection<DownloadKey> = emptyList(),
    ): Boolean =
        try {
            downloadDao.replaceAll(
                items = records.sortedBy { it.createdAt }.map { it.toEntity() },
                removedOfflineNotes = removedNotes.distinct(),
            )
            true
        } catch (_: Exception) {
            false
        }

    private fun migrateLegacy(): Map<DownloadKey, DownloadRecord> {
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = prefs.all.filterKeys { it.startsWith(LEGACY_KEY_PREFIX) }
        if (entries.isEmpty()) return emptyMap()
        val ids = entries.values.mapNotNull { (it as? Long)?.takeIf { id -> id > 0 } }.distinct()
        val snapshots = transfer.query(ids.toLongArray())
        val now = System.currentTimeMillis()
        val migrated = LinkedHashMap<DownloadKey, DownloadRecord>()
        for ((prefKey, value) in entries) {
            val postId = prefKey.removePrefix(LEGACY_KEY_PREFIX).toLongOrNull() ?: continue
            val downloadId = (value as? Long)?.takeIf { it > 0 } ?: continue
            val snapshot = snapshots[downloadId] ?: continue
            val title = snapshot.title?.takeIf { it.isNotBlank() } ?: "exyz_$postId"
            val mime = snapshot.mime?.takeIf { it.isNotBlank() }
                ?: MIME_TYPES[title.substringAfterLast('.', "").lowercase(Locale.ROOT)]
                ?: "application/octet-stream"
            val state = when (snapshot.status) {
                DownloadTransferStatus.SUCCESSFUL -> DownloadState.DONE
                DownloadTransferStatus.FAILED -> DownloadState.FAILED
                DownloadTransferStatus.ACTIVE -> DownloadState.DOWNLOADING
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
        prefs.edit {
            entries.keys.forEach { remove(it) }
        }
        return migrated
    }

    private fun readRecords(): List<DownloadRecord> {
        val file = dataFile()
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

    private fun dataFile(): File = File(app.applicationContext.filesDir, DATA_FILE)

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
            relativePath = nullableString("relativePath"),
            permissionDenied = optBoolean("permissionDenied", false),
            createdAt = optLong("createdAt", 0L),
            updatedAt = optLong("updatedAt", 0L),
            poolId = nullableLong("poolId"),
            poolName = nullableString("poolName"),
            poolPosition = if (has("poolPosition") && !isNull("poolPosition")) optInt("poolPosition") else null,
            width = nullableInt("width"),
            height = nullableInt("height"),
            hasNotes = if (has("hasNotes") && !isNull("hasNotes")) optBoolean("hasNotes") else null,
        )
    }

    private fun JSONObject.stringOrEmpty(key: String): String =
        if (!has(key) || isNull(key)) "" else optString(key, "")

    private fun JSONObject.nullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key, "").takeIf { it.isNotBlank() }

    private fun JSONObject.nullableLong(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key, 0L).takeIf { it > 0L }

    private fun JSONObject.nullableInt(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key, 0).takeIf { it > 0 }
}
