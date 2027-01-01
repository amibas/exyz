package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class OkHttpDownloadTransferTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: LoopbackHttpServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = LoopbackHttpServer()
        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.close()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun validJpeg(extraSize: Int = 64): ByteArray =
        ByteArray(4 + extraSize) { i ->
            when (i) {
                0 -> 0xFF.toByte()
                1 -> 0xD8.toByte()
                2 -> 0xFF.toByte()
                3 -> 0xE0.toByte()
                else -> (i and 0x7F).toByte()
            }
        }

    private fun request(path: String, scheme: String = "http") = DownloadTransferRequest(
        sourceUrl = "$scheme://127.0.0.1:${server.port}$path",
        filename = "e621_1_artist.jpg",
        mime = "image/jpeg",
    )

    @Test
    fun streamsFreshDownloadValidatesHeaderCleansMetaAndThrottlesProgress() = runBlocking {
        val payload = validJpeg(extraSize = 2048)
        var now = 1_000L
        val method = AtomicReference<String>()
        server.handler = { req, out ->
            method.set(req.method)
            out.send(
                code = 200,
                reason = "OK",
                headers = mapOf(
                    "Content-Type" to "image/jpeg",
                    "Content-Length" to payload.size.toString(),
                    "ETag" to "\"abc123\"",
                ),
                body = payload,
                chunkSize = 512,
            )
        }
        val partFile = File(temp.root, ".e621_1_artist.jpg.part")
        val metaFile = partMetaFile(partFile)
        val transfer = OkHttpDownloadTransfer(
            httpClient = client,
            clock = { now.also { now += 20L } },
            progressThrottleMs = 150L,
            allowCleartextForTesting = true,
        )
        val progressUpdates = mutableListOf<DownloadTransferProgress>()

        val outcome = transfer.download(
            request = request("/img.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
            onProgress = { progressUpdates += it },
        )

        assertEquals("GET", method.get())
        assertTrue(outcome is DownloadTransferOutcome.Completed)
        val completed = outcome as DownloadTransferOutcome.Completed
        assertEquals(payload.size.toLong(), completed.bytesDownloaded)
        assertEquals(payload.size.toLong(), completed.totalBytes)
        assertArrayEquals(payload, partFile.readBytes())
        assertTrue(progressUpdates.isNotEmpty())
        assertEquals(payload.size.toLong(), progressUpdates.last().bytesDownloaded)
        assertEquals(1f, progressUpdates.last().progress)
        // Only final + throttled updates should be emitted, not one per chunk.
        assertTrue(progressUpdates.size <= 3)
        // Metadata file stays available until caller commits, or is cleaned up by caller.
    }

    @Test
    fun resumesPartFileWithRangeAndIfRangeReturning206Append() = runBlocking {
        val payload = validJpeg(extraSize = 512)
        val prefix = payload.copyOfRange(0, 128)
        val suffix = payload.copyOfRange(128, payload.size)
        val partFile = File(temp.root, ".resume.jpg.part").apply { writeBytes(prefix) }
        val metaFile = partMetaFile(partFile).apply {
            writePartMetadata(this, PartMetadata(etag = "\"etag-v1\"", lastModified = null, totalBytes = payload.size.toLong()))
        }
        val seenHeaders = AtomicReference<Map<String, String>>()
        server.handler = { req, out ->
            seenHeaders.set(req.headers)
            out.send(
                code = 206,
                reason = "Partial Content",
                headers = mapOf(
                    "Content-Range" to "bytes 128-${payload.size - 1}/${payload.size}",
                    "Content-Length" to suffix.size.toString(),
                    "ETag" to "\"etag-v1\"",
                ),
                body = suffix,
            )
        }
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val outcome = transfer.download(
            request = request("/resume.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
        )

        assertEquals("bytes=128-", seenHeaders.get()?.get("range"))
        assertEquals("\"etag-v1\"", seenHeaders.get()?.get("if-range"))
        assertTrue(outcome is DownloadTransferOutcome.Completed)
        assertArrayEquals(payload, partFile.readBytes())
        assertEquals(payload.size.toLong(), (outcome as DownloadTransferOutcome.Completed).bytesDownloaded)
    }

    @Test
    fun serverReturning200OnRangeRequestReplacesStalePartCleanly() = runBlocking {
        val payload = validJpeg(extraSize = 256)
        val partFile = File(temp.root, ".stale.jpg.part").apply { writeBytes(ByteArray(100) { 0x42 }) }
        val metaFile = partMetaFile(partFile).apply {
            writePartMetadata(this, PartMetadata(etag = "\"old\"", lastModified = "Mon, 01 Jan 2024 00:00:00 GMT", totalBytes = 999L))
        }
        val seenHeaders = AtomicReference<Map<String, String>>()
        server.handler = { req, out ->
            seenHeaders.set(req.headers)
            out.send(
                code = 200,
                reason = "OK",
                headers = mapOf(
                    "Content-Length" to payload.size.toString(),
                    "ETag" to "\"new\"",
                ),
                body = payload,
            )
        }
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val outcome = transfer.download(
            request = request("/stale.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
        )

        assertEquals("bytes=100-", seenHeaders.get()?.get("range"))
        assertEquals("\"old\"", seenHeaders.get()?.get("if-range"))
        assertTrue(outcome is DownloadTransferOutcome.Completed)
        assertArrayEquals(payload, partFile.readBytes())
        assertEquals("\"new\"", readPartMetadata(metaFile).etag)
    }

    @Test
    fun http416DeletesStalePartAndRestartsCleanlyFromZero() = runBlocking {
        val payload = validJpeg(extraSize = 180)
        val partFile = File(temp.root, ".range416.jpg.part").apply { writeBytes(ByteArray(999) { 0x55 }) }
        val metaFile = partMetaFile(partFile).apply {
            writePartMetadata(this, PartMetadata(etag = "\"stale\"", lastModified = null, totalBytes = 999L))
        }
        val calls = AtomicInteger(0)
        val recordedHeaders = CopyOnWriteArrayList<Map<String, String>>()
        server.handler = { req, out ->
            recordedHeaders += req.headers
            when (calls.incrementAndGet()) {
                1 -> {
                    out.send(
                        code = 416,
                        reason = "Range Not Satisfiable",
                        headers = mapOf("Content-Range" to "bytes */${payload.size}"),
                        body = ByteArray(0),
                    )
                }
                else -> {
                    out.send(
                        code = 200,
                        reason = "OK",
                        headers = mapOf("Content-Length" to payload.size.toString(), "ETag" to "\"fresh\""),
                        body = payload,
                    )
                }
            }
        }
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val outcome = transfer.download(
            request = request("/416.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
        )

        assertEquals(2, calls.get())
        assertEquals("bytes=999-", recordedHeaders[0]["range"])
        assertEquals(null, recordedHeaders[1]["range"])
        assertEquals(null, recordedHeaders[1]["if-range"])
        assertTrue(outcome is DownloadTransferOutcome.Completed)
        assertArrayEquals(payload, partFile.readBytes())
    }

    @Test
    fun shortBodyReturnsRetryableFailureAndPreservesPartForResume() = runBlocking {
        val payload = validJpeg(extraSize = 256)
        val partFile = File(temp.root, ".short.jpg.part")
        val metaFile = partMetaFile(partFile)
        server.handler = { _, out ->
            out.send(
                code = 200,
                reason = "OK",
                headers = mapOf("Content-Length" to payload.size.toString(), "ETag" to "\"e1\""),
                body = payload.copyOfRange(0, 80),
                overrideContentLength = true,
            )
        }
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val outcome = transfer.download(
            request = request("/short.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
        )

        assertTrue(outcome is DownloadTransferOutcome.Failed)
        val failed = outcome as DownloadTransferOutcome.Failed
        assertEquals(DownloadFailureKind.RETRYABLE, failed.error.kind)
        assertTrue(partFile.isFile)
        assertEquals(80L, partFile.length())
        assertEquals("\"e1\"", readPartMetadata(metaFile).etag)
    }

    @Test
    fun invalidMediaHeaderFailsPermanentlyAndDeletesPartAndMeta() = runBlocking {
        val html = "<html>not an image</html>".toByteArray()
        val partFile = File(temp.root, ".bad.jpg.part")
        val metaFile = partMetaFile(partFile)
        server.handler = { _, out ->
            out.send(
                code = 200,
                reason = "OK",
                headers = mapOf("Content-Length" to html.size.toString(), "ETag" to "\"bad\""),
                body = html,
            )
        }
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val outcome = transfer.download(
            request = request("/bad.jpg"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { LocalDownloadStorage(temp.root).hasValidMediaHeader(it.toURI().toString()) },
        )

        assertTrue(outcome is DownloadTransferOutcome.Failed)
        assertEquals(DownloadFailureKind.PERMANENT, (outcome as DownloadTransferOutcome.Failed).error.kind)
        assertFalse(partFile.exists())
        assertFalse(metaFile.exists())
    }

    @Test
    fun classifiesRetryableAndPermanentHttpErrorsAndParsesRetryAfter() {
        val now = 1_700_000_000_000L
        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME
            .format(Instant.ofEpochMilli(now + 12_000L).atZone(ZoneOffset.UTC))

        val r429Sec = classifyHttpFailure(429, "7", now)
        assertEquals(DownloadFailureKind.RETRYABLE, r429Sec.kind)
        assertEquals(7_000L, r429Sec.retryAfterMs)

        val r429Date = classifyHttpFailure(429, httpDate, now)
        assertEquals(DownloadFailureKind.RETRYABLE, r429Date.kind)
        assertEquals(12_000L, r429Date.retryAfterMs)

        val r503 = classifyHttpFailure(503, "30", now)
        assertEquals(DownloadFailureKind.RETRYABLE, r503.kind)
        assertEquals(30_000L, r503.retryAfterMs)

        assertEquals(DownloadFailureKind.RETRYABLE, classifyHttpFailure(500, null, now).kind)
        assertEquals(DownloadFailureKind.RETRYABLE, classifyHttpFailure(408, null, now).kind)
        assertEquals(DownloadFailureKind.PERMANENT, classifyHttpFailure(404, null, now).kind)
        assertEquals(DownloadFailureKind.PERMANENT, classifyHttpFailure(410, null, now).kind)
        assertEquals(DownloadFailureKind.PERMANENT, classifyHttpFailure(403, null, now).kind)
    }

    @Test
    fun rejectsNonHttpsUrlInProductionModeAsPermanentFailure() = runBlocking {
        val partFile = File(temp.root, ".cleartext.jpg.part")
        val metaFile = partMetaFile(partFile)
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = false)

        val outcome = transfer.download(
            request = request("/plain.jpg", scheme = "http"),
            partFile = partFile,
            metaFile = metaFile,
            isValidHeader = { true },
        )

        assertTrue(outcome is DownloadTransferOutcome.Failed)
        assertEquals(DownloadFailureKind.PERMANENT, (outcome as DownloadTransferOutcome.Failed).error.kind)
        assertFalse(partFile.exists())
    }

    @Test
    fun coroutineCancellationAbortsActiveHttpCallAndPreservesPartFile() = runBlocking {
        val firstChunkSent = CompletableDeferred<Unit>()
        val serverAborted = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        val payloadPrefix = validJpeg(extraSize = 64)
        server.handler = { _, out ->
            try {
                out.writeRaw(
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: 1000000\r\n" +
                        "ETag: \"slow\"\r\n\r\n",
                )
                out.writeBytes(payloadPrefix)
                out.flush()
                firstChunkSent.complete(Unit)
                val filler = ByteArray(1024) { 0x11 }
                while (true) {
                    Thread.sleep(25)
                    out.writeBytes(filler)
                    out.flush()
                }
            } catch (_: Exception) {
                serverAborted.complete(Unit)
            }
        }
        val partFile = File(temp.root, ".cancel.jpg.part")
        val metaFile = partMetaFile(partFile)
        val transfer = OkHttpDownloadTransfer(client, allowCleartextForTesting = true)

        val job = launch(Dispatchers.IO) {
            try {
                transfer.download(
                    request = request("/slow.jpg"),
                    partFile = partFile,
                    metaFile = metaFile,
                    isValidHeader = { true },
                )
            } catch (e: CancellationException) {
                cancelled.set(true)
                throw e
            }
        }

        withTimeout(3_000L) { firstChunkSent.await() }
        // Give OkHttp a moment to flush the first chunk into .part.
        var waited = 0L
        while (partFile.length() == 0L && waited < 2_000L) {
            Thread.sleep(10)
            waited += 10
        }
        assertTrue(partFile.length() > 0L)

        job.cancel()
        withTimeout(3_000L) { job.join() }
        assertTrue(cancelled.get())
        withTimeout(3_000L) { serverAborted.await() }
        assertTrue(partFile.isFile)
        assertTrue(partFile.length() >= payloadPrefix.size.toLong())
        assertNotNull(readPartMetadata(metaFile).etag)
    }

    private class LoopbackHttpServer : AutoCloseable {
        data class RequestLine(val method: String, val path: String, val headers: Map<String, String>)

        class ResponseWriter(private val out: BufferedOutputStream) {
            fun send(
                code: Int,
                reason: String,
                headers: Map<String, String> = emptyMap(),
                body: ByteArray,
                chunkSize: Int = body.size.coerceAtLeast(1),
                overrideContentLength: Boolean = false,
            ) {
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                sb.append("Connection: close\r\n")
                if (!overrideContentLength && headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                    sb.append("Content-Length: ").append(body.size).append("\r\n")
                }
                for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
                sb.append("\r\n")
                out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                var offset = 0
                while (offset < body.size) {
                    val end = minOf(offset + chunkSize, body.size)
                    out.write(body, offset, end - offset)
                    out.flush()
                    offset = end
                }
                out.flush()
            }

            fun writeRaw(text: String) {
                out.write(text.toByteArray(Charsets.ISO_8859_1))
            }

            fun writeBytes(bytes: ByteArray) {
                out.write(bytes)
            }

            fun flush() = out.flush()
        }

        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val closed = AtomicBoolean(false)
        private val threads = CopyOnWriteArrayList<Thread>()
        @Volatile
        var handler: (RequestLine, ResponseWriter) -> Unit = { _, out ->
            out.send(404, "Not Found", body = ByteArray(0))
        }

        val port: Int get() = serverSocket.localPort

        init {
            val acceptor = Thread {
                while (!closed.get()) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    val worker = Thread { handleClient(socket) }.apply { isDaemon = true; start() }
                    threads += worker
                }
            }.apply { isDaemon = true; start() }
            threads += acceptor
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                try {
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(' ')
                    val method = parts.getOrElse(0) { "" }
                    val path = parts.getOrElse(1) { "" }
                    val headers = linkedMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                        }
                    }
                    val writer = ResponseWriter(BufferedOutputStream(s.getOutputStream()))
                    handler(RequestLine(method, path, headers), writer)
                } catch (_: Exception) {
                    // Closed or aborted by test.
                }
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                try {
                    serverSocket.close()
                } catch (_: Exception) {
                    // Already closed.
                }
                threads.forEach { it.interrupt() }
            }
        }
    }
}
