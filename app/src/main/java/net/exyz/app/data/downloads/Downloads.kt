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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.exyz.app.NativeClient
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal data class DownloadKey(val site: String, val postId: Long)

internal data class DownloadPoolKey(val site: Site, val poolId: Long)

internal sealed interface DownloadSelection {
    val key: DownloadKey
    data class Single(override val key: DownloadKey) : DownloadSelection
    data class Pool(override val key: DownloadKey, val poolId: Long) : DownloadSelection
}

internal fun DownloadRecord.selection(): DownloadSelection = poolId?.let { DownloadSelection.Pool(key, it) }
    ?: DownloadSelection.Single(key)

internal enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED }

internal data class PoolMembership(
    val poolId: Long,
    val poolName: String?,
    val poolPosition: Int?,
    val poolPostCount: Int?,
)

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
    val standalone: Boolean = poolId == null,
    val memberships: List<PoolMembership> = poolId?.let {
        listOf(PoolMembership(it, poolName, poolPosition, poolPostCount))
    } ?: emptyList(),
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

internal fun DownloadRecord.inPool(poolId: Long): DownloadRecord? {
    val membership = memberships.firstOrNull { it.poolId == poolId } ?: return null
    return copy(
        poolId = membership.poolId,
        poolName = membership.poolName,
        poolPosition = membership.poolPosition,
        poolPostCount = membership.poolPostCount,
    )
}

internal fun DownloadRecord.asSingle(): DownloadRecord? = if (standalone) {
    copy(poolId = null, poolName = null, poolPosition = null, poolPostCount = null)
} else {
    null
}

internal fun DownloadRecord.withSelections(
    standalone: Boolean,
    memberships: List<PoolMembership>,
): DownloadRecord {
    val membership = if (standalone) null else memberships.firstOrNull()
    return copy(
        standalone = standalone,
        memberships = memberships,
        poolId = membership?.poolId,
        poolName = membership?.poolName,
        poolPosition = membership?.poolPosition,
        poolPostCount = membership?.poolPostCount,
    )
}

internal fun Collection<DownloadRecord>.downloadedPoolRecords(site: String, poolId: Long): List<DownloadRecord> =
    mapNotNull { if (it.site == site) it.inPool(poolId) else null }.inPoolOrder()

internal fun List<DownloadRecord>.inPoolOrder(): List<DownloadRecord> =
    sortedWith(compareBy<DownloadRecord> { it.poolPosition ?: Int.MAX_VALUE }.thenBy { it.createdAt })

internal fun List<DownloadRecord>.poolPositions(): Map<Long, Int> =
    mapIndexed { index, record -> record.postId to (record.poolPosition ?: index) }.toMap()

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

internal fun downloadKey(postId: Long, site: Site): DownloadKey = DownloadKey(site.id, postId)

internal fun downloadKey(post: Post): DownloadKey = DownloadKey(post.site.id, post.id)

internal class DownloadCoordinator(
    private val app: Context,
    private val database: AppDatabase,
    private val settingsRepository: SettingsRepository,
    private val httpClient: OkHttpClient,
    private val nativeClient: NativeClient,
    private val applicationScope: CoroutineScope,
    val needsStoragePermission: (DownloadLocation) -> Boolean = { location ->
        requiresLegacyStoragePermission(location, Build.VERSION.SDK_INT) {
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    },
) {
    private val recordFlow = MutableStateFlow<Map<DownloadKey, DownloadRecord>>(emptyMap())
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = recordFlow.asStateFlow()
    private val speedFlow = MutableStateFlow<Map<DownloadKey, Long>>(emptyMap())
    val speeds: StateFlow<Map<DownloadKey, Long>> = speedFlow.asStateFlow()

    private val storage by lazy { AndroidDownloadStorage(app) }
    private val transfer by lazy { OkHttpDownloadTransfer(httpClient) }
    private val scheduler by lazy { WorkManagerDownloadScheduler(app) }
    private val legacyCleanup by lazy { AndroidLegacyDownloadCleanup(app) }
    private val offlineNoteCoordinators = mutableMapOf<Site, OfflineNotesCoordinator>()
    private val engine by lazy {
        val store = AndroidDownloadStore(app, database, settingsRepository)
        DownloadEngine(
            store = store,
            storage = storage,
            transfer = transfer,
            scheduler = scheduler,
            legacyCleanup = legacyCleanup,
            onDownloadCompleted = { completed ->
                offlineNotesCoordinatorFor(completed.siteValue).syncCompleted(completed)
            },
            _records = recordFlow,
            _speeds = speedFlow,
            permissionRequired = needsStoragePermission,
        )
    }

    private fun offlineNotesCoordinatorFor(site: Site): OfflineNotesCoordinator = synchronized(offlineNoteCoordinators) {
        offlineNoteCoordinators.getOrPut(site) {
            val gateway = GalleryGateway(site, nativeClient)
            val credentials = CredentialStore(app, site)
            val repository = OfflineNotesRepository(RoomOfflineNotesStore(database.offlineNoteDao()), site)
            OfflineNotesCoordinator(
                site = site,
                repository = repository,
                scope = applicationScope,
                loadNotes = { post ->
                    gateway.notes(post.id, credentials.load() ?: Credentials.ANONYMOUS)
                },
                loadPostMetadata = { postId ->
                    try {
                        gateway.post(postId, credentials.load() ?: Credentials.ANONYMOUS).takeIf { it.site == site }
                    } catch (_: Exception) {
                        null
                    }
                },
                records = { recordFlow.value.values.filter { it.site == site.id } },
                updateRecordMetadata = { postId, metadata ->
                    updatePostMetadata(DownloadKey(site.id, postId), metadata)
                },
                saveNotesEnabled = { settingsRepository.currentSettings().downloadPreferences.saveNotes },
            )
        }
    }

    fun record(postId: Long, site: Site): DownloadRecord? =
        recordFlow.value[DownloadKey(site.id, postId)]

    fun record(post: Post): DownloadRecord? = recordFlow.value[downloadKey(post)]

    fun localRecord(postId: Long, site: Site): DownloadRecord? =
        recordFlow.value[DownloadKey(site.id, postId)]?.takeIf {
            it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
        }

    fun localRecord(post: Post): DownloadRecord? = localRecord(post.id, post.site)

    suspend fun initialize() = engine.initialize()

    suspend fun loadRecord(postId: Long, site: Site): DownloadRecord? = withContext(Dispatchers.IO) {
        engine.loadRecord(postId, site)
    }

    suspend fun sync(activeOnly: Boolean = false) = engine.sync(activeOnly)

    suspend fun hasPendingWork(): Boolean = engine.hasPendingWork()

    suspend fun drainQueue(
        onProgress: (DownloadDrainSnapshot) -> Unit = {},
        networkAllowed: () -> Boolean = { true },
    ): DownloadDrainResult = engine.drainQueue(onProgress, networkAllowed)

    suspend fun updateSettings(preferences: DownloadPreferences) = engine.updateSettings(preferences)

    suspend fun reloadSettings(): DownloadSettingsReload = engine.reloadSettings()

    suspend fun updatePostMetadata(key: DownloadKey, metadata: PostNoteMetadata): Boolean =
        engine.updatePostMetadata(key, metadata)

    suspend fun refreshOfflineNotesSingle(site: Site, postId: Long): OfflineNotesRefreshResult =
        offlineNotesCoordinatorFor(site).refreshSingle(postId)

    suspend fun refreshOfflineNotesPool(site: Site, poolId: Long): OfflineNotesRefreshResult =
        offlineNotesCoordinatorFor(site).refreshPool(poolId)

    suspend fun start(post: Post): Boolean = engine.start(post)

    suspend fun poolNeedsStoragePermission(posts: List<Post>): Boolean =
        engine.poolNeedsStoragePermission(posts)

    suspend fun startPool(
        poolId: Long,
        poolName: String,
        posts: List<Post>,
        poolPostIds: List<Long>,
    ): PoolStartResult = engine.startPool(poolId, poolName, posts, poolPostIds)

    suspend fun retry(key: DownloadKey): Boolean = engine.retry(key)

    suspend fun retryPoolFailed(site: Site, poolId: Long): Int = engine.retryPoolFailed(site, poolId)

    suspend fun permissionDenied(post: Post) = engine.permissionDenied(post)

    suspend fun permissionDenied(key: DownloadKey) = engine.permissionDenied(key)

    suspend fun cancel(selection: DownloadSelection): Boolean = engine.cancel(selection)

    suspend fun delete(selection: DownloadSelection): Boolean = engine.delete(selection)

    suspend fun deletePool(pool: DownloadPoolKey): Int = engine.deletePool(pool)

    suspend fun exportDownload(selection: DownloadSelection, allowed: (DownloadRecord) -> Boolean): DownloadExportResult =
        withContext(Dispatchers.IO) { engine.exportDownload(selection, allowed) }

    suspend fun exportPool(pool: DownloadPoolKey, allowed: (DownloadRecord) -> Boolean): DownloadExportResult =
        withContext(Dispatchers.IO) { engine.exportPool(pool, allowed) }

    suspend fun open(record: DownloadRecord, accessCurrent: () -> Boolean = { true }): Boolean {
        val uri = withContext(Dispatchers.IO) { externalUri(record) } ?: return false
        if (!accessCurrent()) return false
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mime.ifBlank { "*/*" })
            grantMediaReadAccess(uri)
        }
        return launchExternal(intent)
    }

    suspend fun share(record: DownloadRecord, accessCurrent: () -> Boolean): Boolean {
        val uri = withContext(Dispatchers.IO) { externalUri(record) } ?: return false
        if (!accessCurrent()) return false
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = record.mime.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            grantMediaReadAccess(uri)
        }
        return launchExternal(Intent.createChooser(intent, null))
    }

    private fun externalUri(record: DownloadRecord): Uri? {
        val uri = displayUri(record)?.let(Uri::parse) ?: return null
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            ContentResolver.SCHEME_CONTENT -> uri
            ContentResolver.SCHEME_FILE -> {
                val file = uri.path?.let(::File) ?: return null
                try {
                    FileProvider.getUriForFile(app, "${app.packageName}.downloads", file)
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

    private fun launchExternal(intent: Intent): Boolean = try {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    fun displayUri(record: DownloadRecord): String? {
        if (record.state != DownloadState.DONE) return null
        val raw = record.localUri?.takeIf { it.isNotBlank() } ?: return null
        val parsed = try {
            raw.toUri()
        } catch (_: Exception) {
            return null
        }
        if (!parsed.scheme.equals("file", ignoreCase = true)) {
            return raw.takeIf { storage.isReadable(it) }
        }
        return raw.takeIf { storage.isReadable(it) }
    }
}

internal inline fun requiresLegacyStoragePermission(
    location: DownloadLocation,
    sdkInt: Int,
    permissionGranted: () -> Boolean,
): Boolean = location != DownloadLocation.PRIVATE && sdkInt <= Build.VERSION_CODES.P && !permissionGranted()

internal class AndroidDownloadStore(
    private val app: Context,
    private val database: AppDatabase,
    private val settingsRepository: SettingsRepository,
) : DownloadStore {
    override suspend fun load(): List<DownloadRecord> {
        val downloadDao = database.downloadDao()
        val loaded = downloadDao.loadSnapshot().toRecords()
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
        if (!migrated || persist(downloadDao, loaded.values)) retireLegacy()
        return loaded.values.toList()
    }

    override suspend fun save(records: List<DownloadRecord>, removedNotes: Collection<DownloadKey>): Boolean {
        val saved = persist(database.downloadDao(), records, removedNotes)
        if (saved) retireLegacy()
        return saved
    }

    private fun retireLegacy() {
        dataFile().delete()
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            prefs.all.keys.filter { it.startsWith(LEGACY_KEY_PREFIX) }.forEach { remove(it) }
        }
    }

    override suspend fun loadPreferences(): DownloadPreferences = settingsRepository.readDownloadPreferences()

    override suspend fun savePreferences(preferences: DownloadPreferences) {
        settingsRepository.saveDownloadPreferences(preferences)
    }

    private suspend fun persist(
        downloadDao: DownloadDao,
        records: Collection<DownloadRecord>,
        removedNotes: Collection<DownloadKey> = emptyList(),
    ): Boolean =
        try {
            downloadDao.replaceAll(
                items = records.sortedBy { it.createdAt }.map { it.toEntity() },
                pools = buildList {
                    for (record in records) {
                        for (membership in record.memberships) {
                            add(DownloadPoolEntity(record.site, record.postId, membership))
                        }
                    }
                },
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
        val now = System.currentTimeMillis()
        val migrated = LinkedHashMap<DownloadKey, DownloadRecord>()
        for ((prefKey, value) in entries) {
            val postId = prefKey.removePrefix(LEGACY_KEY_PREFIX).toLongOrNull() ?: continue
            val downloadId = (value as? Long)?.takeIf { it > 0 } ?: continue
            val record = DownloadRecord(
                site = Site.E621.id,
                postId = postId,
                filename = "exyz_$postId",
                mime = "application/octet-stream",
                sourceUrl = "",
                ext = "",
                state = DownloadState.FAILED,
                downloadId = downloadId,
                localUri = null,
                permissionDenied = false,
                createdAt = now,
                updatedAt = now,
            )
            migrated[record.key] = record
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
            poolPostCount = nullableInt("poolPostCount"),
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
