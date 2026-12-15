package net.exyz.app.data

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.exyz.app.model.Post
import java.util.Locale

internal object OriginalDownloads {
    const val USER_AGENT = "Exyz/0.1.0 (native Android client)"
    const val FOLDER = "Exyz"
    const val FOLDER_HINT = "Downloads/$FOLDER"

    private const val PREFS_NAME = "exyz_downloads"
    private const val KEY_PREFIX = "post_"

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
    private val VIDEO_EXTS = setOf("mp4", "webm")
    private val ALLOWED_EXTS = IMAGE_EXTS + VIDEO_EXTS
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    sealed interface Status {
        data object Idle : Status
        data class Downloading(val progress: Float?) : Status
        data object Done : Status
        data class Failed(val permissionDenied: Boolean = false) : Status
    }

    data class Source(val url: String, val filename: String, val mime: String)

    private val _states = MutableStateFlow<Map<Long, Status>>(emptyMap())
    val states: StateFlow<Map<Long, Status>> = _states.asStateFlow()

    fun source(post: Post): Source? {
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
        val mime = when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            else -> return null
        }
        val artist = post.artists.firstOrNull()?.let(::slug).orEmpty()
        val base = if (artist.isEmpty()) "exyz_${post.id}" else "exyz_${post.id}_$artist"
        return Source(raw, "$base.$ext", mime)
    }

    fun needsStoragePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    fun permissionDenied(postId: Long) {
        synchronized(this) {
            val current = _states.value[postId]
            if (current is Status.Downloading || current is Status.Done) return
            set(postId, Status.Failed(permissionDenied = true))
        }
    }

    @Synchronized
    fun start(context: Context, post: Post): Boolean {
        val source = source(post) ?: return false
        val app = context.applicationContext
        refresh(app, post.id)
        run {
            val current = _states.value[post.id]
            if (current is Status.Downloading || current is Status.Done) return false
            if (needsStoragePermission(app)) {
                set(post.id, Status.Failed(permissionDenied = true))
                return false
            }
            set(post.id, Status.Downloading(null))
        }
        return try {
            val request = DownloadManager.Request(Uri.parse(source.url))
                .setTitle(source.filename)
                .setDescription("Exyz")
                .setMimeType(source.mime)
                .addRequestHeader("User-Agent", USER_AGENT)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "$FOLDER/${source.filename}")
            val manager = requireNotNull(app.getSystemService(DownloadManager::class.java))
            val id = manager.enqueue(request)
            prefs(app).edit().putLong(KEY_PREFIX + post.id, id).apply()
            refresh(app, post.id)
            true
        } catch (_: Exception) {
            set(post.id, Status.Failed())
            false
        }
    }

    @Synchronized
    fun refresh(context: Context, postId: Long) {
        val app = context.applicationContext
        val current = _states.value[postId]
        val prefs = prefs(app)
        val downloadId = prefs.getLong(KEY_PREFIX + postId, -1L)
        if (downloadId == -1L) {
            if (current is Status.Downloading) set(postId, Status.Failed())
            return
        }
        var cursor: android.database.Cursor? = null
        try {
            val manager = requireNotNull(app.getSystemService(DownloadManager::class.java))
            cursor = manager.query(DownloadManager.Query().setFilterById(downloadId))
            if (cursor == null || !cursor.moveToFirst()) {
                prefs.edit().remove(KEY_PREFIX + postId).apply()
                set(postId, Status.Idle)
                return
            }
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> set(postId, Status.Done)
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove(KEY_PREFIX + postId).apply()
                    set(postId, Status.Failed())
                }
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> {
                    val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val soFar = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val progress = if (total > 0) (soFar.toFloat() / total).coerceIn(0f, 1f) else null
                    set(postId, Status.Downloading(progress))
                }
            }
        } catch (_: Exception) {
            if (_states.value[postId] is Status.Downloading) set(postId, Status.Failed())
        } finally {
            cursor?.close()
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun set(postId: Long, status: Status) {
        _states.update { it + (postId to status) }
    }

    private fun slug(value: String): String =
        value.lowercase(Locale.ROOT).replace(NON_ALNUM, "_").trim('_').take(40).trim('_')
}
