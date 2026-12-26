package net.exyz.app.data

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import net.exyz.app.EXYZ_USER_AGENT
import net.exyz.app.model.DownloadLocation

internal enum class DownloadTransferStatus { SUCCESSFUL, FAILED, ACTIVE }

internal enum class DownloadPauseReason {
    WAITING_TO_RETRY,
    WAITING_FOR_NETWORK,
    QUEUED_FOR_WIFI,
    PAUSED,
}

internal fun downloadPauseReason(status: Int, reason: Int): DownloadPauseReason? {
    if (status != DownloadManager.STATUS_PAUSED) return null
    return when (reason) {
        DownloadManager.PAUSED_WAITING_TO_RETRY -> DownloadPauseReason.WAITING_TO_RETRY
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> DownloadPauseReason.WAITING_FOR_NETWORK
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> DownloadPauseReason.QUEUED_FOR_WIFI
        else -> DownloadPauseReason.PAUSED
    }
}

internal data class DownloadTransferRequest(
    val sourceUrl: String,
    val relativePath: String,
    val filename: String,
    val mime: String,
    val location: DownloadLocation,
    val wifiOnly: Boolean,
    val showNotification: Boolean,
)

internal data class DownloadTransferSnapshot(
    val id: Long,
    val status: DownloadTransferStatus,
    val title: String?,
    val mime: String?,
    val uri: String?,
    val localUri: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val progress: Float?,
    val pauseReason: DownloadPauseReason? = null,
)

internal interface DownloadTransfer {
    fun enqueue(request: DownloadTransferRequest): Long?

    fun remove(id: Long)

    fun query(ids: LongArray): Map<Long, DownloadTransferSnapshot>

    fun downloadedUri(id: Long): String?
}

internal class AndroidDownloadTransfer(
    context: Context,
) : DownloadTransfer {
    private val app = context.applicationContext

    override fun enqueue(request: DownloadTransferRequest): Long? {
        val manager = app.getSystemService(DownloadManager::class.java) ?: return null
        val relativePath = "${DownloadPaths.ROOT}/${request.relativePath}"
        val download = DownloadManager.Request(request.sourceUrl.toUri())
            .setTitle(request.filename)
            .setDescription("Exyz")
            .setMimeType(request.mime)
            .addRequestHeader("User-Agent", EXYZ_USER_AGENT)
            .setAllowedOverMetered(!request.wifiOnly)
            .setAllowedOverRoaming(!request.wifiOnly)
            .setNotificationVisibility(
                if (request.showNotification) DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                else DownloadManager.Request.VISIBILITY_HIDDEN,
            )
        val publicDirectory = request.location.publicDirectory
        if (publicDirectory == null) {
            download.setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, relativePath)
        } else {
            download.setDestinationInExternalPublicDir(publicDirectory, relativePath)
        }
        return manager.enqueue(download)
    }

    override fun remove(id: Long) {
        try {
            app.getSystemService(DownloadManager::class.java)?.remove(id)
        } catch (_: Exception) {
            // The system already removed the task.
        }
    }

    override fun query(ids: LongArray): Map<Long, DownloadTransferSnapshot> {
        if (ids.isEmpty()) return emptyMap()
        val manager = app.getSystemService(DownloadManager::class.java) ?: return emptyMap()
        val cursor = try {
            manager.query(DownloadManager.Query().setFilterById(*ids))
        } catch (_: Exception) {
            return emptyMap()
        }
        val result = HashMap<Long, DownloadTransferSnapshot>(ids.size)
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.longOrZero(DownloadManager.COLUMN_ID)
                if (id <= 0) continue
                val total = c.longOrZero(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val bytes = c.longOrZero(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val dmStatus = c.intOrZero(DownloadManager.COLUMN_STATUS)
                val status = when (dmStatus) {
                    DownloadManager.STATUS_SUCCESSFUL -> DownloadTransferStatus.SUCCESSFUL
                    DownloadManager.STATUS_FAILED -> DownloadTransferStatus.FAILED
                    else -> DownloadTransferStatus.ACTIVE
                }
                val pauseReason = downloadPauseReason(dmStatus, c.intOrZero(DownloadManager.COLUMN_REASON))
                result[id] = DownloadTransferSnapshot(
                    id = id,
                    status = status,
                    title = c.stringOrNull(DownloadManager.COLUMN_TITLE),
                    mime = c.stringOrNull("mime_type"),
                    uri = c.stringOrNull(DownloadManager.COLUMN_URI),
                    localUri = c.stringOrNull(DownloadManager.COLUMN_LOCAL_URI),
                    bytesDownloaded = bytes,
                    totalBytes = if (total > 0) total else -1L,
                    progress = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null,
                    pauseReason = pauseReason,
                )
            }
        }
        return result
    }

    override fun downloadedUri(id: Long): String? {
        return try {
            app.getSystemService(DownloadManager::class.java)
                ?.getUriForDownloadedFile(id)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun android.database.Cursor.stringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index) else null
    }

    private fun android.database.Cursor.longOrZero(column: String): Long {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getLong(index) else 0L
    }

    private fun android.database.Cursor.intOrZero(column: String): Int {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getInt(index) else 0
    }
}
