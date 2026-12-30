package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val UPDATE_STORAGE_HEADROOM_BYTES: Long = 16L * 1024L * 1024L
internal const val UPDATE_CACHE_DIR_NAME: String = "updates"
private const val DEFAULT_PROGRESS_THROTTLE_MS: Long = 150L
private const val DOWNLOAD_BUFFER_BYTES: Int = 16 * 1024

internal data class UpdateDownloadProgress(
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
)

internal sealed interface UpdateDownloadResult {
    data class Ready(val file: File) : UpdateDownloadResult
    data object AlreadyRunning : UpdateDownloadResult
    data object Cancelled : UpdateDownloadResult
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : UpdateDownloadResult
    data class IntegrityFailed(val reason: String) : UpdateDownloadResult
    data class Failed(val message: String, val httpCode: Int? = null) : UpdateDownloadResult
}

internal class AppUpdateDownloader(
    httpClient: OkHttpClient,
    cacheDir: File,
    private val inspector: ApkInspector,
    private val clock: () -> Long = System::currentTimeMillis,
    private val freeSpaceBytes: (File) -> Long = { it.usableSpace },
    private val progressThrottleMs: Long = DEFAULT_PROGRESS_THROTTLE_MS,
    private val allowCleartextForTesting: Boolean = false,
) {
    private val updatesDir = File(cacheDir, UPDATE_CACHE_DIR_NAME)

    private val client = httpClient.forUpdates()
    private val idleProgress = UpdateDownloadProgress()
    private val _progress = MutableStateFlow(idleProgress)
    val progress: StateFlow<UpdateDownloadProgress> = _progress.asStateFlow()

    private val inFlight = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)
    private val activePartFile = AtomicReference<File?>(null)
    private val finalizedFile = AtomicReference<File?>(null)

    /** Keep the renamed file out of stale cleanup until its pending record is written. */
    fun releaseFinalizedFile(file: File) {
        finalizedFile.compareAndSet(file, null)
    }

    fun cancel() {
        cancelRequested.set(true)
        activeCall.get()?.cancel()
        _progress.value = idleProgress
    }

    /** A tag selects only its finalized file. Without metadata, any candidate warrants a check. */
    @Synchronized
    fun findCandidateApk(tag: String?): File? {
        val entries = updatesDir.listFiles() ?: return null
        val expected = tag?.let(::apkFileName)
        return entries.firstOrNull { entry ->
            entry.isFile && entry.name.endsWith(".apk") &&
                (expected == null || entry.name == expected) && !java.nio.file.Files.isSymbolicLink(entry.toPath())
        }
    }

    /** Removes leftover non-APK files such as `.part` downloads while preserving candidate APKs. */
    @Synchronized
    fun cleanupPartFiles() {
        val entries = updatesDir.listFiles() ?: return
        val activePart = activePartFile.get()
        val finalized = finalizedFile.get()
        for (entry in entries) {
            if (entry == activePart || entry == finalized || !entry.isFile) continue
            if (!entry.name.endsWith(".apk")) entry.delete()
        }
    }

    /** Removes leftover `.part` files and APKs that are not strictly newer or do not match [targetTagName]. */
    @Synchronized
    fun cleanupStaleFiles(targetTagName: String? = null) {
        val entries = updatesDir.listFiles() ?: return
        val expectedName = targetTagName?.let(::apkFileName)
        for (entry in entries) {
            if (entry == activePartFile.get() || entry == finalizedFile.get() || !entry.isFile) continue
            if (!entry.name.endsWith(".apk")) {
                entry.delete()
                continue
            }
            if (expectedName != null && entry.name != expectedName) {
                entry.delete()
                continue
            }
            inspector.verify(entry, targetTagName)
        }
    }

    suspend fun verifyCachedApk(
        apkFile: File,
        expectedBytes: Long,
        expectedSha256: String,
        tagName: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val valid = try {
            apkFile.isFile && expectedBytes > 0 && apkFile.length() == expectedBytes &&
                HEX_SHA256_PATTERN.matches(expectedSha256) && apkFile.inputStream().use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > expectedBytes) return@use false
                        digest.update(buffer, 0, count)
                    }
                    total == expectedBytes && digest.matchesSha256(expectedSha256)
                }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!valid) {
            apkFile.delete()
            return@withContext false
        }
        // ApkInspector also deletes a file that fails its package or signing checks.
        inspector.verify(apkFile, tagName)
    }

    suspend fun download(
        downloadUrl: String,
        expectedBytes: Long,
        expectedSha256: String,
        tagName: String,
        onVerifying: () -> Unit = {},
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        if (!inFlight.compareAndSet(false, true)) {
            return@withContext UpdateDownloadResult.AlreadyRunning
        }
        cancelRequested.set(false)
        _progress.value = idleProgress
        try {
            val url = releaseUrl(downloadUrl.trim(), allowCleartextForTesting)
                ?: return@withContext UpdateDownloadResult.Failed("Invalid update URL")
            if (ReleaseVersion.parseStrictTag(tagName) == null || !HEX_SHA256_PATTERN.matches(expectedSha256) ||
                expectedBytes <= 0L || expectedBytes > Long.MAX_VALUE - UPDATE_STORAGE_HEADROOM_BYTES
            ) {
                return@withContext UpdateDownloadResult.IntegrityFailed("Invalid update integrity metadata")
            }
            val requiredBytes = expectedBytes + UPDATE_STORAGE_HEADROOM_BYTES
            if (!updatesDir.isDirectory && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
                return@withContext storageFailure(requiredBytes)
            }
            val availableBytes = freeSpaceBytes(updatesDir)
            if (availableBytes < requiredBytes) {
                return@withContext UpdateDownloadResult.InsufficientStorage(requiredBytes, availableBytes)
            }

            val target = File(updatesDir, apkFileName(tagName))
            val part = File(updatesDir, "${target.name}.part")
            activePartFile.set(part)
            _progress.value = UpdateDownloadProgress(totalBytes = expectedBytes)
            val call = client.newCall(Request.Builder().url(url).build())
            activeCall.set(call)
            if (cancelRequested.get()) return@withContext UpdateDownloadResult.Cancelled

            val digest = MessageDigest.getInstance("SHA-256")
            val failure = call.executeCancellable { response ->
                streamApk(response, part, expectedBytes, digest, call)
            }
            if (cancelRequested.get()) return@withContext UpdateDownloadResult.Cancelled
            if (failure != null) return@withContext failure
            onVerifying()
            if (!digest.matchesSha256(expectedSha256)) {
                return@withContext UpdateDownloadResult.IntegrityFailed("SHA-256 mismatch")
            }
            currentCoroutineContext().ensureActive()
            if (!finalizeFile(part, target)) return@withContext storageFailure(requiredBytes)
            if (!inspector.verify(target, tagName)) {
                releaseFinalizedFile(target)
                return@withContext UpdateDownloadResult.IntegrityFailed("Package verification failed")
            }
            UpdateDownloadResult.Ready(target)
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            if (cancelRequested.get()) UpdateDownloadResult.Cancelled
            else UpdateDownloadResult.Failed(io.message ?: "Network error")
        } finally {
            activeCall.set(null)
            activePartFile.getAndSet(null)?.delete()
            _progress.value = idleProgress
            inFlight.set(false)
        }
    }

    @Synchronized
    private fun finalizeFile(part: File, target: File): Boolean {
        if (target.exists() && !target.delete()) return false
        if (!part.renameTo(target)) return false
        finalizedFile.set(target)
        activePartFile.set(null)
        return true
    }

    private fun storageFailure(requiredBytes: Long) =
        UpdateDownloadResult.InsufficientStorage(requiredBytes, freeSpaceBytes(updatesDir))

    /** Returns a failure, or null after the expected number of bytes has been written. */
    private fun streamApk(
        response: Response,
        part: File,
        expectedBytes: Long,
        digest: MessageDigest,
        call: Call,
    ): UpdateDownloadResult? {
        if (!response.isSuccessful) return UpdateDownloadResult.Failed("HTTP ${response.code}", response.code)
        val body = response.body ?: return UpdateDownloadResult.Failed("Empty response body")
        val contentLength = body.contentLength()
        if (contentLength >= 0L && contentLength != expectedBytes) {
            return UpdateDownloadResult.IntegrityFailed("Content length mismatch")
        }
        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
        var written = 0L
        var lastEmitAt: Long? = null
        val input = body.byteStream()
        try {
            FileOutputStream(part).use { output ->
                while (true) {
                    if (call.isCanceled()) return UpdateDownloadResult.Cancelled
                    val read = try {
                        input.read(buffer)
                    } catch (io: IOException) {
                        return UpdateDownloadResult.Failed(io.message ?: "Network error")
                    }
                    if (read < 0) break
                    written += read
                    if (written > expectedBytes) {
                        return UpdateDownloadResult.IntegrityFailed("Downloaded size exceeds expected size")
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    val now = clock()
                    if (written < expectedBytes && (lastEmitAt == null || now - lastEmitAt >= progressThrottleMs)) {
                        lastEmitAt = now
                        _progress.value = UpdateDownloadProgress(written, expectedBytes)
                    }
                }
            }
        } catch (_: IOException) {
            return storageFailure(expectedBytes + UPDATE_STORAGE_HEADROOM_BYTES)
        }
        if (written != expectedBytes) return UpdateDownloadResult.IntegrityFailed("Downloaded size mismatch")
        return null
    }
}

// The cancellation handler must stay registered during both execute() and blocking body reads.
private suspend inline fun <T> Call.executeCancellable(crossinline consume: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resume(execute().use { consume(it) })
    }

private fun ByteArray.toHexLower(): String {
    val chars = CharArray(size * 2)
    val hex = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
}

private fun MessageDigest.matchesSha256(expected: String): Boolean = MessageDigest.isEqual(
    digest().toHexLower().toByteArray(Charsets.US_ASCII),
    expected.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
)
