package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.exyz.app.EXYZ_USER_AGENT
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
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
private val SHA256_HEX_PATTERN = Regex("[0-9a-fA-F]{64}")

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

    private val client: OkHttpClient = httpClient.newBuilder()
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .apply {
            interceptors().clear()
            networkInterceptors().clear()
        }
        .addNetworkInterceptor { chain ->
            val sanitized = chain.request().newBuilder()
                .removeHeader("Authorization")
                .removeHeader("Proxy-Authorization")
                .removeHeader("Cookie")
                .header("User-Agent", EXYZ_USER_AGENT)
                .build()
            chain.proceed(sanitized)
        }
        .build()

    private val _progress = MutableStateFlow(UpdateDownloadProgress())
    val progress: StateFlow<UpdateDownloadProgress> = _progress.asStateFlow()

    private val inFlight = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)
    private val activePartFile = AtomicReference<File?>(null)

    fun cancel() {
        cancelRequested.set(true)
        activeCall.get()?.cancel()
    }

    /** Removes leftover `.part` files and APKs that are not strictly newer or do not match [targetTagName]. */
    fun cleanupStaleFiles(targetTagName: String? = null) {
        val entries = updatesDir.listFiles() ?: return
        val expectedName = targetTagName?.let(::apkFileName)
        val activePart = activePartFile.get()
        for (entry in entries) {
            if (!entry.isFile) continue
            if (entry.name.endsWith(".part")) {
                if (entry != activePart) entry.delete()
                continue
            }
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
        var partFile: File? = null
        var deletePart = false
        try {
            val url = downloadUrl.trim()
            val schemeAllowed = url.startsWith("https://", ignoreCase = true) ||
                (allowCleartextForTesting && url.startsWith("http://", ignoreCase = true))
            if (!schemeAllowed) {
                return@withContext UpdateDownloadResult.Failed("Unsupported update URL scheme")
            }
            val fileName = apkFileName(tagName)
                ?: return@withContext UpdateDownloadResult.IntegrityFailed("Invalid release tag")
            if (expectedBytes <= 0L || !SHA256_HEX_PATTERN.matches(expectedSha256.trim())) {
                return@withContext UpdateDownloadResult.IntegrityFailed("Invalid update integrity metadata")
            }
            val normalizedExpectedSha256 = expectedSha256.trim().lowercase(Locale.ROOT)

            if (!updatesDir.isDirectory && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
                return@withContext UpdateDownloadResult.Failed("Cannot create update cache directory")
            }

            val requiredBytes = try {
                Math.addExact(expectedBytes, UPDATE_STORAGE_HEADROOM_BYTES)
            } catch (_: ArithmeticException) {
                return@withContext UpdateDownloadResult.IntegrityFailed("Invalid expected update size")
            }
            val availableBytes = freeSpaceBytes(updatesDir)
            if (availableBytes < requiredBytes) {
                return@withContext UpdateDownloadResult.InsufficientStorage(requiredBytes, availableBytes)
            }

            val targetFile = File(updatesDir, fileName)
            val tempPart = File(updatesDir, "$fileName.part")
            partFile = tempPart
            activePartFile.set(tempPart)
            tempPart.delete()
            deletePart = true

            _progress.value = UpdateDownloadProgress(bytesRead = 0L, totalBytes = expectedBytes)

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", EXYZ_USER_AGENT)
                .build()
            val call = client.newCall(request)
            activeCall.set(call)
            val job = currentCoroutineContext()[Job]
            val cancelHandle = job?.invokeOnCompletion { cause ->
                if (cause != null) {
                    cancelRequested.set(true)
                    call.cancel()
                }
            }

            try {
                if (cancelRequested.get()) {
                    call.cancel()
                    return@withContext UpdateDownloadResult.Cancelled
                }
                call.execute().use { response ->
                    currentCoroutineContext().ensureActive()
                    if (!response.isSuccessful) {
                        return@withContext UpdateDownloadResult.Failed(
                            message = "HTTP ${response.code}",
                            httpCode = response.code,
                        )
                    }
                    val body = response.body
                        ?: return@withContext UpdateDownloadResult.Failed("Empty response body")
                    val contentLength = body.contentLength()
                    if (contentLength > 0L && contentLength != expectedBytes) {
                        return@withContext UpdateDownloadResult.IntegrityFailed("Content length mismatch")
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var written = 0L
                    var emittedIntermediate = false
                    var lastEmitAt = clock()

                    FileOutputStream(tempPart, false).use { output ->
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (cancelRequested.get()) {
                                    return@withContext UpdateDownloadResult.Cancelled
                                }
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                written += read
                                if (written > expectedBytes) {
                                    return@withContext UpdateDownloadResult.IntegrityFailed("Downloaded size exceeds expected size")
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                                val now = clock()
                                if (written < expectedBytes && (!emittedIntermediate || now - lastEmitAt >= progressThrottleMs)) {
                                    emittedIntermediate = true
                                    lastEmitAt = now
                                    _progress.value = UpdateDownloadProgress(bytesRead = written, totalBytes = expectedBytes)
                                }
                            }
                        }
                        output.flush()
                    }

                    if (written != expectedBytes) {
                        return@withContext UpdateDownloadResult.IntegrityFailed("Downloaded size mismatch")
                    }
                    onVerifying()
                    val actualSha256 = digest.digest().toHexLower()
                    if (!constantTimeEquals(actualSha256, normalizedExpectedSha256)) {
                        return@withContext UpdateDownloadResult.IntegrityFailed("SHA-256 mismatch")
                    }

                    if (targetFile.exists() && !targetFile.delete()) {
                        return@withContext UpdateDownloadResult.Failed("Cannot replace existing update file")
                    }
                    if (!tempPart.renameTo(targetFile)) {
                        return@withContext UpdateDownloadResult.Failed("Cannot finalize update file")
                    }
                    deletePart = false

                    if (!inspector.verify(targetFile, tagName)) {
                        return@withContext UpdateDownloadResult.IntegrityFailed("Package verification failed")
                    }

                    _progress.value = UpdateDownloadProgress(bytesRead = written, totalBytes = expectedBytes)
                    UpdateDownloadResult.Ready(targetFile)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (cancelRequested.get()) {
                    currentCoroutineContext().ensureActive()
                    return@withContext UpdateDownloadResult.Cancelled
                }
                currentCoroutineContext().ensureActive()
                return@withContext UpdateDownloadResult.Failed(io.message ?: "Network error")
            } finally {
                cancelHandle?.dispose()
                activeCall.compareAndSet(call, null)
            }
        } finally {
            if (deletePart) {
                partFile?.delete()
            }
            activePartFile.set(null)
            inFlight.set(false)
        }
    }

    private fun apkFileName(tagName: String): String? {
        val trimmed = tagName.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            return null
        }
        return "Exyz-$trimmed.apk"
    }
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

private fun constantTimeEquals(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII), b.toByteArray(Charsets.US_ASCII))
