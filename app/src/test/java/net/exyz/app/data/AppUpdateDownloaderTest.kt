package net.exyz.app.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.BuildConfig
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateDownloaderTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val url = "http://127.0.0.1:${server.address.port}/update"
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        chain.proceed(chain.request().newBuilder().header("Authorization", "private").build())
    }.build()
    private val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
    private var candidate = installed.copy(versionName = "1.1.0", versionCode = 2L)
    private val inspector = ApkInspector({ installed }, { candidate })
    private val directory get() = File(temp.root, "updates")
    private val payload = ByteArray(1_000_000) { 'a'.code.toByte() }
    private val digest = "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"
    private val requests = AtomicInteger()

    private fun downloader() = AppUpdateDownloader(
        client, temp.root, inspector, clock = { 0L }, allowCleartextForTesting = true,
    )

    @After
    fun close() {
        server.stop(0)
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun streamsWithoutCredentialsOrRangesAndThrottlesByteProgress() = runBlocking {
        server.createContext("/update") { exchange ->
            val headers = exchange.requestHeaders
            val forbidden = listOf("Authorization", "Cookie", "Range", "If-Range").any(headers::containsKey)
            exchange.sendResponseHeaders(if (forbidden) 403 else 200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val downloader = downloader()
        val progress = mutableListOf<Long>()
        val collector = launch(Dispatchers.Unconfined) {
            downloader.progress.collect { progress += it.bytesRead }
        }
        val result = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")
        collector.cancelAndJoin()

        val apk = (result as UpdateDownloadResult.Ready).file
        assertEquals(directory, apk.parentFile)
        assertTrue(apk.name.startsWith("Exyz-v1.1.0-") && apk.name.endsWith(".apk"))
        assertTrue(apk.name != "Exyz-v1.1.0.apk")
        assertArrayEquals(payload, apk.readBytes())
        assertFalse(directory.listFiles().orEmpty().any { it.extension == "part" })
        assertTrue(progress.any { it in 1 until payload.size.toLong() })
        assertEquals(1, progress.count { it in 1 until payload.size.toLong() })
        assertEquals(UpdateDownloadProgress(), downloader.progress.value)

        downloader.cleanupStaleFiles("v1.2.0")
        assertTrue(apk.isFile)
        downloader.releaseFinalizedFile(apk)
        downloader.cleanupStaleFiles("v1.2.0")
        assertFalse(apk.exists())
    }

    @Test
    fun deduplicatesConcurrentDownloadsIntoSingleFlight() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        server.createContext("/update") { exchange ->
            requests.incrementAndGet()
            started.complete(Unit)
            runBlocking { gate.await() }
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val downloader = downloader()

        val first = launch(Dispatchers.IO) {
            val result = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")
            assertTrue(result is UpdateDownloadResult.Ready)
        }
        try {
            withTimeout(5_000L) { started.await() }
            val second = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")
            assertEquals(UpdateDownloadResult.AlreadyRunning, second)
        } finally {
            gate.complete(Unit)
        }
        withTimeout(5_000L) { first.join() }

        assertEquals(1, requests.get())
    }

    @Test
    fun deletesPartImmediatelyOnCoroutineCancellationAndExplicitCancel() = runBlocking {
        val executor = Executors.newCachedThreadPool { r ->
            Thread(r).apply { isDaemon = true }
        }
        server.executor = executor
        val wrotePrefix1 = CompletableDeferred<Unit>()
        val release1 = CompletableDeferred<Unit>()
        val wrotePrefix2 = CompletableDeferred<Unit>()
        val release2 = CompletableDeferred<Unit>()
        server.createContext("/cancel-job") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            try {
                exchange.responseBody.use { out ->
                    out.write(payload, 0, 32_768)
                    out.flush()
                    wrotePrefix1.complete(Unit)
                    runBlocking { release1.await() }
                }
            } catch (_: Exception) {
                // Expected when client cancels mid-stream.
            }
        }
        server.createContext("/cancel-call") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            try {
                exchange.responseBody.use { out ->
                    out.write(payload, 0, 32_768)
                    out.flush()
                    wrotePrefix2.complete(Unit)
                    runBlocking { release2.await() }
                }
            } catch (_: Exception) {
                // Expected when client cancels mid-stream.
            }
        }
        server.start()
        val downloader = downloader()
        val partFile = File(directory, "Exyz-v1.1.0.apk.part")

        try {
            val job = launch(Dispatchers.IO) {
                downloader.download(
                    "http://127.0.0.1:${server.address.port}/cancel-job",
                    payload.size.toLong(),
                    digest,
                    "v1.1.0",
                )
            }
            withTimeout(5_000L) {
                wrotePrefix1.await()
                downloader.progress.first { it.bytesRead > 0L }
            }
            downloader.cleanupStaleFiles("v1.2.0")
            assertTrue(partFile.isFile)
            withTimeout(2_000L) { job.cancelAndJoin() }
            assertEquals(UpdateDownloadProgress(), downloader.progress.value)
            release1.complete(Unit)
            assertFalse(partFile.exists())
            assertFalse(File(directory, "Exyz-v1.1.0.apk").exists())

            val deferredResult = launch(Dispatchers.IO) {
                val result = downloader.download(
                    "http://127.0.0.1:${server.address.port}/cancel-call",
                    payload.size.toLong(),
                    digest,
                    "v1.1.0",
                )
                assertEquals(UpdateDownloadResult.Cancelled, result)
            }
            withTimeout(5_000L) {
                wrotePrefix2.await()
                downloader.progress.first { it.bytesRead > 0L }
            }
            downloader.cancel()
            withTimeout(2_000L) { deferredResult.join() }
            assertEquals(UpdateDownloadProgress(), downloader.progress.value)
            assertFalse(partFile.exists())
        } finally {
            release1.complete(Unit)
            release2.complete(Unit)
            executor.shutdownNow()
        }
    }

    @Test
    fun cachedApkRequiresExactSizeDigestAndPackageEvenWhenTheSignerStillMatches() = runBlocking {
        val downloader = downloader()
        directory.mkdirs()
        val apk = File(directory, "Exyz-v1.1.0.apk")
        suspend fun verify() = downloader.verifyCachedApk(apk, payload.size.toLong(), digest, "v1.1.0")
        apk.writeBytes(payload)
        assertTrue(verify())
        apk.appendText("x")
        assertFalse(verify())
        assertFalse(apk.exists())
        apk.writeBytes(payload.copyOf().apply { this[lastIndex] = 0 })
        assertFalse(verify())
        assertFalse(apk.exists())
        apk.writeBytes(payload)
        candidate = candidate.copy(signers = setOf("other"))
        assertFalse(verify())
        assertFalse(apk.exists())
    }

    @Test
    fun cleanupCannotUnlinkAnApkDuringInspectionOrDeleteItsReplacementOnRejection() = runBlocking {
        directory.mkdirs()
        val apk = File(directory, "Exyz-v1.1.0.apk").apply { writeBytes(payload) }
        val inspecting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val cache = AppUpdateDownloader(client, temp.root, ApkInspector({ installed }, {
            inspecting.complete(Unit)
            runBlocking { resume.await() }
            null
        }))
        val verification = async { cache.verifyCachedApk(apk, payload.size.toLong(), digest, "v1.1.0") }
        try {
            withTimeout(5_000) { inspecting.await() }
            cache.cleanupStaleFiles("v1.2.0")
            assertTrue(apk.isFile)
            assertTrue(apk.renameTo(File(temp.root, "old.apk")))
            apk.writeText("replacement")
        } finally {
            resume.complete(Unit)
        }
        assertFalse(verification.await())
        assertEquals("replacement", apk.readText())
    }

    @Test
    fun cancellingDuringFinalInspectionReleasesOnlyTheAbandonedFile() = runBlocking {
        val inspecting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val cache = AppUpdateDownloader(client, temp.root, ApkInspector({ installed }, {
            inspecting.complete(Unit)
            runBlocking { resume.await() }
            candidate
        }), allowCleartextForTesting = true)
        server.createContext("/update") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val job = launch { cache.download(url, payload.size.toLong(), digest, "v1.1.0") }
        lateinit var apk: File
        try {
            withTimeout(5_000) { inspecting.await() }
            apk = checkNotNull(cache.findCandidateApk("v1.1.0"))
            job.cancel()
            cache.cleanupStaleFiles("v1.2.0")
            assertTrue(apk.isFile)
        } finally {
            resume.complete(Unit)
        }
        withTimeout(5_000) { job.join() }
        cache.cleanupStaleFiles("v1.2.0")
        assertFalse(apk.exists())
    }

    @Test
    fun malformedOrInsecureUrlsFailBeforeCreatingTheCache() = runBlocking {
        val downloader = downloader()
        for (badUrl in listOf("https://", "http://example.com/file.apk")) {
            assertTrue(downloader.download(badUrl, payload.size.toLong(), digest, "v1.1.0") is UpdateDownloadResult.Failed)
            assertFalse(directory.exists())
        }
    }

    @Test
    fun directoryOutputAndFinalizationFailuresAreStorageErrors() = runBlocking {
        val downloader = downloader()
        suspend fun download() = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")
        directory.writeText("blocked")
        assertTrue(download() is UpdateDownloadResult.InsufficientStorage)
        assertTrue(directory.delete())
        server.createContext("/update") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val part = File(directory, "Exyz-v1.1.0.apk.part")
        part.mkdirs()
        File(part, "blocked").createNewFile()
        assertTrue(download() is UpdateDownloadResult.InsufficientStorage)
        part.deleteRecursively()
        assertTrue(download() is UpdateDownloadResult.Ready)
        assertFalse(part.exists())
    }

    @Test
    fun rejectsDownloadWhenFreeSpaceIsBelowSizePlusHeadroom() = runBlocking {
        server.createContext("/update") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val required = payload.size.toLong() + UPDATE_STORAGE_HEADROOM_BYTES
        val downloader = AppUpdateDownloader(
            httpClient = client,
            cacheDir = temp.root,
            inspector = inspector,
            freeSpaceBytes = { required - 1L },
            allowCleartextForTesting = true,
        )

        val result = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")

        assertEquals(UpdateDownloadResult.InsufficientStorage(required, required - 1L), result)
        assertEquals(0, requests.get())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun deletesFileOnSha256SizeOrInspectorMismatch() = runBlocking {
        server.createContext("/update") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/short") { exchange ->
            val truncated = payload.copyOfRange(0, payload.size - 1)
            exchange.sendResponseHeaders(200, truncated.size.toLong())
            exchange.responseBody.use { it.write(truncated) }
        }
        server.createContext("/overflow") { exchange ->
            // Chunked response with more bytes than expected.
            exchange.sendResponseHeaders(200, 0L)
            exchange.responseBody.use { out ->
                out.write(payload)
                out.write(ByteArray(1024))
            }
        }
        server.start()
        val downloader = downloader()
        val apkFile = File(directory, "Exyz-v1.1.0.apk")
        val partFile = File(directory, "Exyz-v1.1.0.apk.part")

        val badHash = downloader.download(url, payload.size.toLong(), "0".repeat(64), "v1.1.0")
        assertTrue(badHash is UpdateDownloadResult.IntegrityFailed)
        assertEquals(UpdateDownloadProgress(), downloader.progress.value)
        assertFalse(apkFile.exists())
        assertFalse(partFile.exists())

        val badLength = downloader.download(
            "http://127.0.0.1:${server.address.port}/short",
            payload.size.toLong(),
            digest,
            "v1.1.0",
        )
        assertTrue(badLength is UpdateDownloadResult.IntegrityFailed)
        assertFalse(apkFile.exists())
        assertFalse(partFile.exists())

        val overflow = downloader.download(
            "http://127.0.0.1:${server.address.port}/overflow",
            payload.size.toLong(),
            digest,
            "v1.1.0",
        )
        assertTrue(overflow is UpdateDownloadResult.IntegrityFailed)
        assertFalse(apkFile.exists())
        assertFalse(partFile.exists())

        candidate = installed.copy(versionName = "1.1.0", versionCode = 1L)
        val badApk = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")
        assertTrue(badApk is UpdateDownloadResult.IntegrityFailed)
        assertFalse(apkFile.exists())
        assertFalse(partFile.exists())
    }

    @Test
    fun doesNotFollowSslRedirects() = runBlocking {
        server.createContext("/update") { exchange ->
            exchange.responseHeaders.add("Location", "https://127.0.0.1:1/never")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
        val downloader = downloader()

        val result = downloader.download(url, payload.size.toLong(), digest, "v1.1.0")

        assertTrue(result is UpdateDownloadResult.Failed)
        assertEquals(302, (result as UpdateDownloadResult.Failed).httpCode)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun sameTagReplacementUsesDistinctImmutablePathAndPreservesDispatchedFileUntilObsolete() = runBlocking {
        val altPayload = ByteArray(payload.size) { 'b'.code.toByte() }
        val altDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(altPayload).joinToString("") { "%02x".format(it) }
        server.createContext("/first") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/second") { exchange ->
            exchange.sendResponseHeaders(200, altPayload.size.toLong())
            exchange.responseBody.use { it.write(altPayload) }
        }
        server.start()
        var currentInstalled = installed
        val cache = AppUpdateDownloader(
            client, temp.root, ApkInspector({ currentInstalled }, { candidate }),
            allowCleartextForTesting = true,
        )
        val first = (cache.download("http://127.0.0.1:${server.address.port}/first", payload.size.toLong(), digest, "v1.1.0")
            as UpdateDownloadResult.Ready).file
        cache.releaseFinalizedFile(first)

        // Failed dispatch must leave the file eligible for superseding cleanup and allow retry.
        var dispatched: File? = null
        assertEquals(
            UpdateLaunchResult.Unavailable,
            cache.withInstallerFile(first) {
                dispatched = it
                UpdateLaunchResult.Unavailable
            },
        )
        assertEquals(first, dispatched)

        assertEquals(UpdateLaunchResult.Launched, cache.withInstallerFile(first) { UpdateLaunchResult.Launched })
        assertFalse(cache.verifyCachedApk(first, altPayload.size.toLong(), altDigest, "v1.1.0"))
        assertTrue(first.isFile)
        assertArrayEquals(payload, first.readBytes())

        val second = (cache.download("http://127.0.0.1:${server.address.port}/second", altPayload.size.toLong(), altDigest, "v1.1.0")
            as UpdateDownloadResult.Ready).file
        cache.releaseFinalizedFile(second)
        assertTrue(second != first)
        assertEquals(second, cache.findCandidateApk("v1.1.0"))
        assertArrayEquals(payload, first.readBytes())
        assertArrayEquals(altPayload, second.readBytes())

        cache.cleanupStaleFiles("v1.2.0")
        assertTrue(first.isFile)
        assertFalse(second.exists())

        currentInstalled = installed.copy(versionName = "1.1.0", versionCode = 2L)
        cache.cleanupStaleFiles(null)
        assertFalse(first.exists())
    }

    @Test
    fun failedDispatchReleasesOnlyItsOwnProtectionAndEvictionRetiresMarkers() = runBlocking {
        directory.mkdirs()
        val apk = File(directory, "Exyz-v1.1.0.apk").apply { writeBytes(payload) }
        val cache = downloader()
        cache.withInstallerFile(apk) { UpdateLaunchResult.Unavailable }
        cache.cleanupStaleFiles("v1.2.0")
        assertFalse(apk.exists())

        apk.writeBytes(payload)
        cache.withInstallerFile(apk) { UpdateLaunchResult.Launched }
        cache.withInstallerFile(apk) { UpdateLaunchResult.Unavailable }
        cache.cleanupStaleFiles("v1.2.0")
        assertTrue(apk.isFile)
        assertTrue(directory.deleteRecursively())
        cache.cleanupStaleFiles()
        directory.mkdirs()
        apk.writeBytes(payload)
        cache.cleanupStaleFiles("v1.2.0")
        assertFalse(apk.exists())
    }

    @Test
    fun blockedDispatchMarkerReturnsUnavailableWithoutDeletingApkAndAllowsRetry() = runBlocking {
        directory.mkdirs()
        val apk = File(directory, "Exyz-v1.1.0.apk").apply { writeBytes(payload) }
        val markerDir = File(temp.root, "update-dispatched").apply { writeText("blocked") }
        val cache = downloader()

        assertEquals(UpdateLaunchResult.Unavailable, cache.withInstallerFile(apk) { UpdateLaunchResult.Launched })
        assertTrue(apk.isFile)

        assertTrue(markerDir.delete())
        assertEquals(UpdateLaunchResult.Launched, cache.withInstallerFile(apk) { UpdateLaunchResult.Launched })
        assertTrue(apk.isFile)
    }

    @Test
    fun cleansUpStaleApksAndPartFilesWhileKeepingCurrentTarget() {
        directory.mkdirs()
        val part = File(directory, "Exyz-v1.2.0.apk.part").apply { writeText("partial") }
        val junk = File(directory, "notes.txt").apply { writeText("junk") }
        val olderApk = File(directory, "Exyz-v1.0.0.apk").apply { writeText("old") }
        val otherTargetApk = File(directory, "Exyz-v1.1.0.apk").apply { writeText("other") }
        val targetApk = File(directory, "Exyz-v1.2.0.apk").apply { writeText("target") }

        val versions = mapOf(
            olderApk to installed.copy(versionName = "1.0.0", versionCode = 1L),
            otherTargetApk to installed.copy(versionName = "1.1.0", versionCode = 2L),
            targetApk to installed.copy(versionName = "1.2.0", versionCode = 3L),
        )
        val dynamicInspector = ApkInspector({ installed }, { versions[it] })
        val downloader = AppUpdateDownloader(client, temp.root, dynamicInspector, allowCleartextForTesting = true)

        downloader.cleanupStaleFiles(targetTagName = "v1.2.0")

        assertFalse(part.exists())
        assertFalse(junk.exists())
        assertFalse(olderApk.exists())
        assertFalse(otherTargetApk.exists())
        assertTrue(targetApk.exists())

        // Without a target tag, only APKs strictly newer than installed survive.
        val equalApk = File(directory, "Exyz-v1.0.0.apk").apply { writeText("equal") }
        val newerApk = File(directory, "Exyz-v1.1.0.apk").apply { writeText("newer") }
        val noTargetInspector = ApkInspector(
            { installed },
            {
                when (it) {
                    equalApk -> installed.copy(versionName = "1.0.0", versionCode = 1L)
                    newerApk -> installed.copy(versionName = "1.1.0", versionCode = 2L)
                    targetApk -> installed.copy(versionName = "1.2.0", versionCode = 3L)
                    else -> null
                }
            },
        )
        val noTargetDownloader = AppUpdateDownloader(client, temp.root, noTargetInspector, allowCleartextForTesting = true)
        noTargetDownloader.cleanupStaleFiles(targetTagName = null)

        assertFalse(equalApk.exists())
        assertTrue(newerApk.exists())
        assertTrue(targetApk.exists())

        val partial = File(directory, "Exyz-v1.3.0.apk.part").apply { writeText("partial") }
        assertTrue(noTargetDownloader.findCandidateApk(null) in listOf(targetApk, newerApk))
        assertNull(noTargetDownloader.findCandidateApk("v1.3.0"))
        assertEquals(newerApk, noTargetDownloader.findCandidateApk("v1.1.0"))
        noTargetDownloader.cleanupStaleFiles()
        assertFalse(partial.exists())
        assertTrue(newerApk.exists())
        assertTrue(targetApk.exists())

        // With a trusted target, non-target higher, foreign, and conflicting same-tag APKs are pruned.
        val higherApk = File(directory, "Exyz-v1.3.0.apk").apply { writeText("retracted") }
        val foreignApk = File(directory, "foreign.apk").apply { writeText("foreign") }
        val staleDigest = "0".repeat(64)
        val currentDigest = "1".repeat(64)
        val staleSameTag = File(directory, "Exyz-v1.2.0-sha$staleDigest-old.apk").apply { writeText("stale") }
        val currentSameTag = File(directory, "Exyz-v1.2.0-sha$currentDigest-new.apk").apply { writeText("current") }
        val retainedRelease = AppRelease(
            tag = "v1.2.0",
            version = checkNotNull(ReleaseVersion.parseStrictTag("v1.2.0")),
            asset = ReleaseApkAsset(
                name = "Exyz-v1.2.0.apk",
                downloadUrl = url,
                sizeBytes = 7L,
                sha256 = currentDigest,
                digestSource = ReleaseDigestSource.NATIVE_DIGEST,
            ),
        )
        downloader.retainRelease(retainedRelease)
        downloader.cleanupStaleFiles(targetTagName = "v1.2.0")
        assertFalse(higherApk.exists())
        assertFalse(foreignApk.exists())
        assertFalse(staleSameTag.exists())
        assertTrue(currentSameTag.isFile)
    }
}
