package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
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
    private val deleteFile: (File) -> Boolean = File::delete,
) {
    private val updatesDir = File(cacheDir, UPDATE_CACHE_DIR_NAME)
    private val installerDir = File(updatesDir, "installer")

    private val client = httpClient.forUpdates()
    private val idleProgress = UpdateDownloadProgress()
    private val _progress = MutableStateFlow(idleProgress)
    val progress: StateFlow<UpdateDownloadProgress> = _progress.asStateFlow()

    private val inFlight = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)
    private val activePartFile = AtomicReference<File?>(null)
    private val finalizedFile = AtomicReference<File?>(null)
    private val verification = Mutex()
    private var inspecting: File? = null
    @Volatile private var retained: AppRelease? = null

    fun retainRelease(release: AppRelease?) {
        retained = release
    }

    private fun matchesTarget(tag: String, bytes: Long, sha256: String): Boolean {
        val release = retained ?: return true
        return release.tag == tag && release.asset.sizeBytes == bytes &&
            release.asset.sha256.equals(sha256, ignoreCase = true)
    }

    /** Keep the renamed file out of stale cleanup until its pending record is written. */
    fun releaseFinalizedFile(file: File) {
        finalizedFile.compareAndSet(file, null)
    }

    /** ACTION_VIEW can open its URI after a same-tag replacement, even in another app process. */
    fun withInstallerFile(file: File, dispatch: (File) -> UpdateLaunchResult): UpdateLaunchResult {
        val link = try {
            synchronized(this) {
                if (file.parentFile != updatesDir || Files.isSymbolicLink(file.toPath()) ||
                    Files.isSymbolicLink(installerDir.toPath())
                ) return UpdateLaunchResult.Unavailable
                Files.createDirectories(installerDir.toPath())
                val path = installerDir.toPath().resolve("${UUID.randomUUID()}.apk")
                Files.createLink(path, file.toPath()).toFile()
            }
        } catch (_: IOException) {
            return UpdateLaunchResult.Unavailable
        } catch (_: SecurityException) {
            return UpdateLaunchResult.Unavailable
        } catch (_: UnsupportedOperationException) {
            return UpdateLaunchResult.Unavailable
        }
        val result = dispatch(link)
        if (result == UpdateLaunchResult.Unavailable) discard(link)
        return result
    }

    // An unremoved entry is rediscovered and evaluated against fresh metadata on the next sweep.
    private fun discard(file: File) {
        try {
            if (!deleteFile(file)) return
        } catch (_: SecurityException) {
            return
        } catch (_: IOException) {
            return
        }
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
                (expected == null || entry.name == expected) && !Files.isSymbolicLink(entry.toPath())
        }
    }

    /** Without a trusted target, retire only APKs confirmed obsolete by the installed package. */
    @Synchronized
    fun cleanupStaleFiles(targetTagName: String? = null) {
        if (!Files.isSymbolicLink(installerDir.toPath())) {
            for (link in installerDir.listFiles().orEmpty()) {
                if (link.isFile && !Files.isSymbolicLink(link.toPath()) && inspector.isObsolete(link)) discard(link)
            }
        }
        val target = targetTagName?.let(ReleaseVersion::parseStrictTag)
        for (entry in updatesDir.listFiles() ?: return) {
            if (entry == activePartFile.get() || entry == finalizedFile.get() ||
                entry == inspecting || entry.name == retained?.asset?.name || !entry.isFile
            ) continue
            if (!entry.name.endsWith(".apk")) {
                discard(entry)
                continue
            }
            if (Files.isSymbolicLink(entry.toPath())) continue
            val version = ReleaseVersion.parseStrictTag(entry.nameWithoutExtension.removePrefix("Exyz-"))
            if (target != null && version != null) {
                if (version < target) discard(entry)
            } else if (inspector.isObsolete(entry)) {
                discard(entry)
            }
        }
    }

    suspend fun verifyCachedApk(
        apkFile: File,
        expectedBytes: Long,
        expectedSha256: String,
        tagName: String,
    ): Boolean = withContext(Dispatchers.IO) {
        if (apkFile != File(updatesDir, apkFileName(tagName))) return@withContext false
        verification.withLock {
            val original = synchronized(this@AppUpdateDownloader) {
                if (!matchesTarget(tagName, expectedBytes, expectedSha256)) return@withContext false
                val attributes = apkFile.attributes() ?: return@withContext false
                inspecting = apkFile
                attributes
            }
            try {
                val valid = matchesDigest(apkFile, expectedBytes, expectedSha256) && inspector.verify(apkFile, tagName)
                synchronized(this@AppUpdateDownloader) {
                    if (!matchesTarget(tagName, expectedBytes, expectedSha256) || !apkFile.stillMatches(original)) {
                        return@withContext false
                    }
                    if (!valid) discard(apkFile)
                    valid
                }
            } finally {
                synchronized(this@AppUpdateDownloader) { inspecting = null }
            }
        }
    }

    private fun File.attributes(): BasicFileAttributes? = try {
        Files.readAttributes(toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            .takeIf { it.isRegularFile }
    } catch (_: IOException) {
        null
    }

    private fun File.stillMatches(original: BasicFileAttributes): Boolean {
        val current = attributes() ?: return false
        return current.fileKey() == original.fileKey() && current.size() == original.size() &&
            current.lastModifiedTime() == original.lastModifiedTime() && current.creationTime() == original.creationTime()
    }

    private suspend fun matchesDigest(apkFile: File, expectedBytes: Long, expectedSha256: String): Boolean {
        return try {
            expectedBytes > 0 && apkFile.length() == expectedBytes &&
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
    }

    suspend fun download(
        downloadUrl: String,
        expectedBytes: Long,
        expectedSha256: String,
        tagName: String,
        onVerifying: () -> Unit = {},
    ): UpdateDownloadResult {
        val target = File(updatesDir, apkFileName(tagName))
        return try {
            withContext(Dispatchers.IO) {
                transfer(downloadUrl, expectedBytes, expectedSha256, tagName, target, onVerifying)
            }
        } catch (cancelled: CancellationException) {
            // Cancellation can discard Ready on the dispatch back to the caller.
            releaseFinalizedFile(target)
            throw cancelled
        }
    }

    private suspend fun transfer(
        downloadUrl: String,
        expectedBytes: Long,
        expectedSha256: String,
        tagName: String,
        target: File,
        onVerifying: () -> Unit,
    ): UpdateDownloadResult {
        if (!inFlight.compareAndSet(false, true)) return UpdateDownloadResult.AlreadyRunning
        cancelRequested.set(false)
        _progress.value = idleProgress
        return try {
            val url = releaseUrl(downloadUrl.trim(), allowCleartextForTesting)
                ?: return UpdateDownloadResult.Failed("Invalid update URL")
            if (ReleaseVersion.parseStrictTag(tagName) == null || !HEX_SHA256_PATTERN.matches(expectedSha256) ||
                expectedBytes <= 0L || expectedBytes > Long.MAX_VALUE - UPDATE_STORAGE_HEADROOM_BYTES
            ) {
                return UpdateDownloadResult.IntegrityFailed("Invalid update integrity metadata")
            }
            val requiredBytes = expectedBytes + UPDATE_STORAGE_HEADROOM_BYTES
            if (!updatesDir.isDirectory && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
                return storageFailure(requiredBytes)
            }
            val availableBytes = freeSpaceBytes(updatesDir)
            if (availableBytes < requiredBytes) {
                return UpdateDownloadResult.InsufficientStorage(requiredBytes, availableBytes)
            }

            val part = File(updatesDir, "${target.name}.part")
            activePartFile.set(part)
            _progress.value = UpdateDownloadProgress(totalBytes = expectedBytes)
            val call = client.newCall(Request.Builder().url(url).build())
            activeCall.set(call)
            if (cancelRequested.get()) return UpdateDownloadResult.Cancelled

            val digest = MessageDigest.getInstance("SHA-256")
            val failure = call.executeCancellable { response ->
                streamApk(response, part, expectedBytes, digest, call)
            }
            if (cancelRequested.get()) return UpdateDownloadResult.Cancelled
            if (failure != null) return failure
            onVerifying()
            if (!digest.matchesSha256(expectedSha256)) {
                return UpdateDownloadResult.IntegrityFailed("SHA-256 mismatch")
            }
            currentCoroutineContext().ensureActive()
            if (!matchesTarget(tagName, expectedBytes, expectedSha256)) return UpdateDownloadResult.Cancelled
            if (!finalizeFile(part, target)) return storageFailure(requiredBytes)
            if (!inspector.verify(target, tagName)) {
                discard(target)
                releaseFinalizedFile(target)
                return UpdateDownloadResult.IntegrityFailed("Package verification failed")
            }
            if (cancelRequested.get()) {
                releaseFinalizedFile(target)
                return UpdateDownloadResult.Cancelled
            }
            currentCoroutineContext().ensureActive()
            UpdateDownloadResult.Ready(target)
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            if (cancelRequested.get()) UpdateDownloadResult.Cancelled
            else UpdateDownloadResult.Failed(io.message ?: "Network error")
        } finally {
            activeCall.set(null)
            activePartFile.getAndSet(null)?.let(::discard)
            _progress.value = idleProgress
            inFlight.set(false)
        }
    }

    @Synchronized
    private fun finalizeFile(part: File, target: File): Boolean {
        if (target == inspecting || target == finalizedFile.get()) return false
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            return false
        }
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
