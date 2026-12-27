package net.exyz.app.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.BuildConfig
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(File(directory, "Exyz-v1.1.0.apk"), apk)
        assertArrayEquals(payload, apk.readBytes())
        assertFalse(directory.listFiles().orEmpty().any { it.extension == "part" })
        assertTrue(progress.any { it in 1 until payload.size.toLong() })
        assertTrue(progress.size <= 4)
        assertEquals(1_000_000L, progress.last())
        assertEquals(1_000_000L, downloader.progress.value.totalBytes)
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
                while (!partFile.isFile || partFile.length() == 0L) {
                    Thread.yield()
                }
            }
            job.cancelAndJoin()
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
                while (!partFile.isFile || partFile.length() == 0L) {
                    Thread.yield()
                }
            }
            downloader.cancel()
            withTimeout(5_000L) { deferredResult.join() }
            assertFalse(partFile.exists())
        } finally {
            release1.complete(Unit)
            release2.complete(Unit)
            executor.shutdownNow()
        }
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
    }
}
