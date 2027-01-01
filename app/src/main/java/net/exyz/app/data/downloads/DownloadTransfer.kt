package net.exyz.app.data

import android.app.DownloadManager
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.exyz.app.EXYZ_USER_AGENT
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal enum class DownloadPauseReason {
    WAITING_TO_RETRY,
    WAITING_FOR_NETWORK,
    QUEUED_FOR_WIFI,
    PAUSED,
}

internal enum class DownloadFailureKind { RETRYABLE, PERMANENT }

internal data class DownloadTransferError(
    val kind: DownloadFailureKind,
    val message: String,
    val retryAfterMs: Long? = null,
    val httpCode: Int? = null,
)

internal data class DownloadTransferRequest(
    val sourceUrl: String,
    val filename: String,
    val mime: String,
)

internal data class DownloadTransferProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val progress: Float?,
    val speedBytesPerSec: Long,
)

internal sealed interface DownloadTransferOutcome {
    data class Completed(
        val partFile: File,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : DownloadTransferOutcome

    data class Failed(
        val error: DownloadTransferError,
        val bytesDownloaded: Long = 0L,
        val totalBytes: Long = -1L,
    ) : DownloadTransferOutcome
}

internal data class PartMetadata(
    val etag: String? = null,
    val lastModified: String? = null,
    val totalBytes: Long = -1L,
)

internal fun partMetaFile(partFile: File): File = File(partFile.parentFile, "${partFile.name}.meta")

internal fun readPartMetadata(metaFile: File): PartMetadata {
    if (!metaFile.isFile) return PartMetadata()
    var etag: String? = null
    var lastModified: String? = null
    var totalBytes = -1L
    try {
        metaFile.forEachLine { line ->
            val sep = line.indexOf('=')
            if (sep <= 0) return@forEachLine
            val key = line.substring(0, sep)
            val value = line.substring(sep + 1)
            when (key) {
                "etag" -> etag = value.takeIf { it.isNotBlank() }
                "lastModified" -> lastModified = value.takeIf { it.isNotBlank() }
                "totalBytes" -> totalBytes = value.toLongOrNull() ?: -1L
            }
        }
    } catch (_: IOException) {
        // Treat unreadable metadata as absent and restart cleanly.
    }
    return PartMetadata(etag = etag, lastModified = lastModified, totalBytes = totalBytes)
}

internal fun writePartMetadata(metaFile: File, metadata: PartMetadata) {
    val parent = metaFile.parentFile
    if (parent != null && !parent.isDirectory) parent.mkdirs()
    val content = buildString {
        metadata.etag?.let { append("etag=").append(it).append('\n') }
        metadata.lastModified?.let { append("lastModified=").append(it).append('\n') }
        if (metadata.totalBytes > 0L) append("totalBytes=").append(metadata.totalBytes).append('\n')
    }
    try {
        val temp = File(parent, "${metaFile.name}.tmp")
        temp.writeText(content)
        if (!temp.renameTo(metaFile)) {
            metaFile.writeText(content)
            temp.delete()
        }
    } catch (_: IOException) {
        // Best-effort validator checkpoint.
    }
}

internal fun deletePartWithMeta(partFile: File) {
    partFile.delete()
    partMetaFile(partFile).delete()
}

private const val MAX_RETRY_AFTER_MS = 60_000L

internal fun parseRetryAfterMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val trimmed = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    trimmed.toLongOrNull()?.let { seconds ->
        return (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS)
    }
    return try {
        val targetMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant()
            .toEpochMilli()
        (targetMs - nowMs).coerceIn(0L, MAX_RETRY_AFTER_MS)
    } catch (_: DateTimeParseException) {
        null
    }
}

internal fun classifyHttpFailure(
    code: Int,
    retryAfterHeader: String?,
    nowMs: Long = System.currentTimeMillis(),
): DownloadTransferError {
    val retryAfterMs = parseRetryAfterMs(retryAfterHeader, nowMs)
    val kind = when {
        code == 408 || code == 429 || code in 500..599 -> DownloadFailureKind.RETRYABLE
        else -> DownloadFailureKind.PERMANENT
    }
    return DownloadTransferError(
        kind = kind,
        message = "HTTP $code",
        retryAfterMs = retryAfterMs.takeIf { kind == DownloadFailureKind.RETRYABLE },
        httpCode = code,
    )
}

internal data class ParsedContentRange(val start: Long, val end: Long, val total: Long?)

internal fun parseContentRange(header: String?): ParsedContentRange? {
    val raw = header?.trim() ?: return null
    if (!raw.startsWith("bytes ", ignoreCase = true)) return null
    val spec = raw.substring(6).trim()
    val slash = spec.indexOf('/')
    if (slash < 0) return null
    val rangePart = spec.substring(0, slash).trim()
    val totalPart = spec.substring(slash + 1).trim()
    val total = if (totalPart == "*") null else totalPart.toLongOrNull()?.takeIf { it >= 0L } ?: return null
    val dash = rangePart.indexOf('-')
    if (dash <= 0) return null
    val start = rangePart.substring(0, dash).toLongOrNull()?.takeIf { it >= 0L } ?: return null
    val end = rangePart.substring(dash + 1).toLongOrNull()?.takeIf { it >= start } ?: return null
    return ParsedContentRange(start, end, total)
}

internal interface DownloadTransfer {
    suspend fun download(
        request: DownloadTransferRequest,
        partFile: File,
        metaFile: File = partMetaFile(partFile),
        isValidHeader: (File) -> Boolean,
        onProgress: (DownloadTransferProgress) -> Unit = {},
    ): DownloadTransferOutcome
}

internal class OkHttpDownloadTransfer(
    private val httpClient: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val progressThrottleMs: Long = 150L,
    private val allowCleartextForTesting: Boolean = false,
) : DownloadTransfer {
    override suspend fun download(
        request: DownloadTransferRequest,
        partFile: File,
        metaFile: File,
        isValidHeader: (File) -> Boolean,
        onProgress: (DownloadTransferProgress) -> Unit,
    ): DownloadTransferOutcome = withContext(Dispatchers.IO) {
        val url = request.sourceUrl.trim()
        val schemeAllowed = url.startsWith("https://", ignoreCase = true) ||
            (allowCleartextForTesting && url.startsWith("http://", ignoreCase = true))
        if (!schemeAllowed) {
            return@withContext DownloadTransferOutcome.Failed(
                DownloadTransferError(DownloadFailureKind.PERMANENT, "Unsupported URL scheme"),
            )
        }
        partFile.parentFile?.let { parent ->
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                return@withContext DownloadTransferOutcome.Failed(
                    DownloadTransferError(DownloadFailureKind.RETRYABLE, "Cannot create download directory"),
                )
            }
        }
        val first = executeAttempt(request, url, partFile, metaFile, isValidHeader, onProgress, allowRestart = true)
        if (first != null) return@withContext first
        // First response is fully closed before issuing the restart request.
        executeAttempt(request, url, partFile, metaFile, isValidHeader, onProgress, allowRestart = false)
            ?: DownloadTransferOutcome.Failed(
                DownloadTransferError(DownloadFailureKind.RETRYABLE, "Unexpected restart"),
                bytesDownloaded = if (partFile.isFile) partFile.length() else 0L,
            )
    }

    /** Executes one HTTP attempt; returns `null` to signal a clean restart after the response closes. */
    private suspend fun executeAttempt(
        request: DownloadTransferRequest,
        url: String,
        partFile: File,
        metaFile: File,
        isValidHeader: (File) -> Boolean,
        onProgress: (DownloadTransferProgress) -> Unit,
        allowRestart: Boolean,
    ): DownloadTransferOutcome? {
        val existingBytes = if (partFile.isFile) partFile.length() else 0L
        val existingMeta = if (existingBytes > 0L) readPartMetadata(metaFile) else PartMetadata()
        val httpRequest = Request.Builder()
            .url(url)
            .header("User-Agent", EXYZ_USER_AGENT)
            .apply {
                if (existingBytes > 0L) {
                    header("Range", "bytes=$existingBytes-")
                    val validator = existingMeta.etag ?: existingMeta.lastModified
                    if (validator != null) header("If-Range", validator)
                }
            }
            .build()

        val call = httpClient.newCall(httpRequest)
        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()
                val code = response.code
                if (code == 416 && existingBytes > 0L && allowRestart) {
                    deletePartWithMeta(partFile)
                    return null
                }
                if (!response.isSuccessful) {
                    val error = classifyHttpFailure(code, response.header("Retry-After"), clock())
                    if (error.kind == DownloadFailureKind.PERMANENT) {
                        deletePartWithMeta(partFile)
                    }
                    return DownloadTransferOutcome.Failed(
                        error = error,
                        bytesDownloaded = if (partFile.isFile) partFile.length() else 0L,
                        totalBytes = existingMeta.totalBytes,
                    )
                }

                val append: Boolean
                val startOffset: Long
                val totalBytes: Long
                if (code == 206 && existingBytes > 0L) {
                    val contentRange = parseContentRange(response.header("Content-Range"))
                    if (contentRange == null || contentRange.start != existingBytes) {
                        if (allowRestart) {
                            deletePartWithMeta(partFile)
                            return null
                        }
                        return DownloadTransferOutcome.Failed(
                            DownloadTransferError(DownloadFailureKind.RETRYABLE, "Invalid Content-Range"),
                            bytesDownloaded = existingBytes,
                            totalBytes = existingMeta.totalBytes,
                        )
                    }
                    append = true
                    startOffset = existingBytes
                    totalBytes = contentRange.total ?: existingMeta.totalBytes
                } else {
                    append = false
                    startOffset = 0L
                    val bodyLength = response.body?.contentLength() ?: -1L
                    totalBytes = if (bodyLength > 0L) bodyLength else -1L
                }

                val etag = response.header("ETag")?.takeIf { it.isNotBlank() } ?: existingMeta.etag.takeIf { append }
                val lastModified = response.header("Last-Modified")?.takeIf { it.isNotBlank() }
                    ?: existingMeta.lastModified.takeIf { append }
                writePartMetadata(metaFile, PartMetadata(etag = etag, lastModified = lastModified, totalBytes = totalBytes))

                val body = response.body ?: return DownloadTransferOutcome.Failed(
                    DownloadTransferError(DownloadFailureKind.RETRYABLE, "Empty response body"),
                    bytesDownloaded = if (append) existingBytes else 0L,
                    totalBytes = totalBytes,
                )

                var written = startOffset
                val startedAt = clock()
                var lastEmitAt = startedAt
                var lastSpeedBytes = startOffset
                var lastSpeedAt = startedAt
                var smoothedSpeed = 0L
                val buffer = ByteArray(16 * 1024)

                FileOutputStream(partFile, append).use { output ->
                    body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            written += read
                            val now = clock()
                            val speedElapsed = now - lastSpeedAt
                            if (speedElapsed >= 300L) {
                                val delta = written - lastSpeedBytes
                                if (delta >= 0L) {
                                    val instant = delta * 1000L / speedElapsed
                                    smoothedSpeed = if (smoothedSpeed <= 0L) instant else (smoothedSpeed * 3L + instant * 2L) / 5L
                                }
                                lastSpeedBytes = written
                                lastSpeedAt = now
                            }
                            if (now - lastEmitAt >= progressThrottleMs) {
                                lastEmitAt = now
                                val progress = if (totalBytes > 0L) (written.toFloat() / totalBytes).coerceIn(0f, 1f) else null
                                onProgress(DownloadTransferProgress(written, totalBytes, progress, smoothedSpeed))
                            }
                        }
                    }
                    output.flush()
                }

                if (totalBytes > 0L && written != totalBytes) {
                    return DownloadTransferOutcome.Failed(
                        DownloadTransferError(DownloadFailureKind.RETRYABLE, "Incomplete download ($written / $totalBytes)"),
                        bytesDownloaded = written,
                        totalBytes = totalBytes,
                    )
                }
                if (written <= 0L || !isValidHeader(partFile)) {
                    deletePartWithMeta(partFile)
                    return DownloadTransferOutcome.Failed(
                        DownloadTransferError(DownloadFailureKind.PERMANENT, "Invalid media header"),
                        bytesDownloaded = 0L,
                        totalBytes = -1L,
                    )
                }

                val finalTotal = if (totalBytes > 0L) totalBytes else written
                onProgress(DownloadTransferProgress(written, finalTotal, 1f, smoothedSpeed))
                return DownloadTransferOutcome.Completed(partFile, written, finalTotal)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            return DownloadTransferOutcome.Failed(
                DownloadTransferError(DownloadFailureKind.RETRYABLE, io.message ?: "Network error"),
                bytesDownloaded = if (partFile.isFile) partFile.length() else 0L,
                totalBytes = existingMeta.totalBytes,
            )
        } finally {
            cancelHandle?.dispose()
        }
    }
}

/** One-time cleanup interface for pre-upgrade android.app.DownloadManager active rows. */
internal interface LegacyDownloadCleanup {
    fun cancel(id: Long)
}

internal class AndroidLegacyDownloadCleanup(
    context: Context,
) : LegacyDownloadCleanup {
    private val app = context.applicationContext

    override fun cancel(id: Long) {
        try {
            app.getSystemService(DownloadManager::class.java)?.remove(id)
        } catch (_: Exception) {
            // Legacy task already removed by system.
        }
    }
}

/** Wakes or reschedules the single unique background download drain worker. */
internal interface DownloadScheduler {
    suspend fun schedule(wifiOnly: Boolean)
    suspend fun reschedule(wifiOnly: Boolean)
}

internal object NoOpDownloadScheduler : DownloadScheduler {
    override suspend fun schedule(wifiOnly: Boolean) = Unit
    override suspend fun reschedule(wifiOnly: Boolean) = Unit
}

internal object NoOpLegacyDownloadCleanup : LegacyDownloadCleanup {
    override fun cancel(id: Long) = Unit
}
