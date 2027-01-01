package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.EXYZ_USER_AGENT
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ReleaseGatewayTest {
    private lateinit var server: LoopbackHttpServer
    private lateinit var client: OkHttpClient
    private val validSha = "c34dabbef8ac080e962d9e4339a0e4ff74303c8d93e4d4ede38fe8db886afd6b"
    private val otherSha = "d5dd6670156d38cf896f24c7058745c81d354d8e5eabc4bc88b21d4e2868774b"

    @Before
    fun setUp() {
        server = LoopbackHttpServer()
        client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("Authorization", "private").build())
            }
            .addNetworkInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("Proxy-Authorization", "private")
                    .header("Cookie", "private")
                    .build())
            }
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

    private fun baseUrl(): String = "http://127.0.0.1:${server.port}"

    private fun gateway(
        clock: () -> Long = { 1_800_000_000_000L },
        allowCleartextForTesting: Boolean = true,
        abis: List<String> = listOf("arm64-v8a"),
    ) = ReleaseGateway(
        httpClient = client,
        latestReleaseUrl = "${baseUrl()}/repos/amibas/exyz/releases/latest",
        clock = clock,
        allowCleartextForTesting = allowCleartextForTesting,
        supportedAbis = { abis },
    )

    private fun apkAssetJson(
        tag: String = "v0.15.0",
        name: String = "Exyz-$tag.apk",
        url: String = "https://github.com/amibas/exyz/releases/download/$tag/$name",
        size: Long = 28_000_000L,
        contentType: String = "application/vnd.android.package-archive",
        digest: String? = "sha256:$validSha",
        state: String = "uploaded",
    ): String {
        val digestField = if (digest == null) "" else ",\"digest\":\"$digest\""
        return """{"name":"$name","browser_download_url":"$url","size":$size,"content_type":"$contentType","state":"$state"$digestField}"""
    }

    private fun sidecarAssetJson(
        tag: String = "v0.15.0",
        name: String = "Exyz-$tag.apk.sha256",
        url: String = "${baseUrl()}/download/$name",
        size: Long = 82L,
        state: String = "uploaded",
    ): String =
        """{"name":"$name","browser_download_url":"$url","size":$size,"content_type":"application/octet-stream","state":"$state","digest":"sha256:$otherSha"}"""

    private fun releaseJson(
        tag: String = "v0.15.0",
        name: String? = "Exyz $tag",
        body: String? = "# Exyz $tag\n\n## English\n\n- Fixed bug",
        publishedAt: String? = "2026-12-27T08:07:22Z",
        htmlUrl: String = "https://github.com/amibas/exyz/releases/tag/$tag",
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: List<String> = listOf(apkAssetJson(tag = tag)),
    ): String {
        val nameField = if (name == null) "null" else "\"$name\""
        val bodyField = if (body == null) "null" else "\"${body.replace("\n", "\\n")}\""
        val pubField = if (publishedAt == null) "null" else "\"$publishedAt\""
        return """{"tag_name":"$tag","name":$nameField,"body":$bodyField,"published_at":$pubField,"html_url":"$htmlUrl","draft":$draft,"prerelease":$prerelease,"assets":[${assets.joinToString(",")}]}"""
    }

    private val arm = "Exyz-v0.15.0-arm64-v8a.apk"
    private val x86 = "Exyz-v0.15.0-x86_64.apk"

    @Test
    fun selectsFirstAvailableDeviceAbiBeforeUniversal() = runBlocking {
        val universal = apkAssetJson()
        val both = listOf(universal, apkAssetJson(name = x86), apkAssetJson(name = arm))
        server.handler = { _, out -> out.send(200, "OK", body = releaseJson(assets = both).toByteArray()) }
        for ((abis, expected) in listOf(
            listOf("arm64-v8a", "x86_64") to arm,
            listOf("x86_64", "arm64-v8a") to x86,
            listOf("armeabi-v7a", "x86_64") to x86,
            listOf("armeabi-v7a") to "Exyz-v0.15.0.apk",
        )) {
            val result = gateway(abis = abis).fetchLatest() as ReleaseCheckResult.Fetched
            assertEquals(expected, result.release.asset.name)
        }
        server.handler = { _, out ->
            out.send(200, "OK", body = releaseJson(assets = listOf(universal, apkAssetJson(name = x86))).toByteArray())
        }
        val fallback = gateway().fetchLatest() as ReleaseCheckResult.Fetched
        assertEquals("Exyz-v0.15.0.apk", fallback.release.asset.name)
        val second = gateway(abis = listOf("arm64-v8a", "x86_64")).fetchLatest() as ReleaseCheckResult.Fetched
        assertEquals(x86, second.release.asset.name)
    }

    @Test
    fun rejectsIncompatibleOrInvalidPreferredSplitWithoutDowngrading() = runBlocking {
        val preferred = apkAssetJson(name = arm)
        for (assets in listOf(
            listOf(apkAssetJson(name = x86)),
            listOf(preferred, preferred, apkAssetJson()),
            listOf(apkAssetJson(name = arm, digest = "invalid"), apkAssetJson()),
            listOf(apkAssetJson(name = arm, url = "http://example.com/file"), apkAssetJson()),
            listOf(apkAssetJson(name = arm, digest = null), sidecarAssetJson(), apkAssetJson()),
        )) {
            server.handler = { _, out -> out.send(200, "OK", body = releaseJson(assets = assets).toByteArray()) }
            val failure = gateway().fetchLatest() as ReleaseCheckResult.Failed
            assertTrue(failure.failure is ReleaseFailure.InvalidRelease)
        }
    }

    @Test
    fun requiresSidecarForExactSelectedSplit() = runBlocking {
        val assets = listOf(apkAssetJson(name = arm, digest = null), sidecarAssetJson(), sidecarAssetJson(name = "$arm.sha256"))
        for (basename in listOf(arm, x86)) {
            server.handler = { req, out ->
                when (req.path) {
                    "/download/$arm.sha256" -> out.send(200, "OK", body = "$validSha  $basename\n".toByteArray())
                    else -> out.send(200, "OK", body = releaseJson(assets = assets).toByteArray())
                }
            }
            val result = gateway().fetchLatest()
            if (basename == arm) {
                assertEquals(ReleaseDigestSource.SIDECAR, (result as ReleaseCheckResult.Fetched).release.asset.digestSource)
            } else {
                assertTrue(result is ReleaseCheckResult.Failed)
            }
        }
    }

    @Test
    fun onlyReusesSplitEtagOnCompatibleDevice() = runBlocking {
        val assets = listOf(apkAssetJson(name = arm), apkAssetJson(name = x86))
        server.handler = { req, out ->
            if (req.headers["if-none-match"] != null) {
                out.send(304, "Not Modified", body = ByteArray(0))
            } else {
                out.send(200, "OK", mapOf("ETag" to "v15"), releaseJson(assets = assets).toByteArray())
            }
        }
        val first = gateway().fetchLatest() as ReleaseCheckResult.Fetched
        // Offline handoff uses the default provider, which has no device ABIs on the JVM.
        assertNull(decodeCachedRelease(first.cachedReleaseJson))
        assertEquals(first.release, decodeCachedRelease(first.cachedReleaseJson) { listOf("arm64-v8a") })
        assertNull(decodeCachedRelease(first.cachedReleaseJson) { listOf("x86_64") })
        val reused = gateway().fetchLatest(first.etag, first.cachedReleaseJson) as ReleaseCheckResult.NotModified
        assertEquals(arm, reused.release.asset.name)
        val other = gateway(abis = listOf("x86_64")).fetchLatest(first.etag, first.cachedReleaseJson)
        assertEquals(x86, (other as ReleaseCheckResult.Fetched).release.asset.name)
    }

    @Test
    fun parsesMetadataPrefersNativeDigestAndSendsCredentialFreeHeaders() = runBlocking {
        val hits = AtomicInteger(0)
        val seenHeaders = CopyOnWriteArrayList<Map<String, String>>()
        server.handler = { req, out ->
            hits.incrementAndGet()
            seenHeaders += req.headers
            val payload = releaseJson(
                assets = listOf(apkAssetJson(), sidecarAssetJson()),
            ).toByteArray(Charsets.UTF_8)
            out.send(
                code = 200,
                reason = "OK",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "ETag" to "W/\"etag-v15\"",
                ),
                body = payload,
            )
        }

        val result = gateway().fetchLatest()
        assertTrue(result is ReleaseCheckResult.Fetched)
        val fetched = result as ReleaseCheckResult.Fetched
        assertEquals(1, hits.get())
        assertEquals("application/vnd.github+json", seenHeaders[0]["accept"])
        assertEquals(EXYZ_USER_AGENT, seenHeaders[0]["user-agent"])
        assertNull(seenHeaders[0]["authorization"])
        assertNull(seenHeaders[0]["proxy-authorization"])
        assertNull(seenHeaders[0]["cookie"])
        assertEquals("W/\"etag-v15\"", fetched.etag)
        assertEquals("v0.15.0", fetched.release.tag)
        assertEquals("Exyz v0.15.0", fetched.release.name)
        assertEquals("2026-12-27T08:07:22Z", fetched.release.publishedAt)
        assertEquals("https://github.com/amibas/exyz/releases/tag/v0.15.0", fetched.release.pageUrl)
        assertEquals("Exyz-v0.15.0.apk", fetched.release.asset.name)
        assertEquals(28_000_000L, fetched.release.asset.sizeBytes)
        assertEquals("application/vnd.android.package-archive", fetched.release.asset.contentType)
        assertEquals(validSha, fetched.release.asset.sha256)
        assertEquals(ReleaseDigestSource.NATIVE_DIGEST, fetched.release.asset.digestSource)
    }

    @Test
    fun fallsBackToStrictSidecarWhenNativeDigestIsAbsent() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        server.handler = { req, out ->
            requests += req.path
            when (req.path) {
                "/repos/amibas/exyz/releases/latest" -> {
                    val payload = releaseJson(
                        assets = listOf(apkAssetJson(digest = null), sidecarAssetJson()),
                    ).toByteArray(Charsets.UTF_8)
                    out.send(200, "OK", mapOf("Content-Type" to "application/json"), payload)
                }
                "/download/Exyz-v0.15.0.apk.sha256" -> {
                    out.send(200, "OK", body = "$validSha  Exyz-v0.15.0.apk\n".toByteArray(Charsets.UTF_8))
                }
                else -> out.send(404, "Not Found", body = ByteArray(0))
            }
        }

        val result = gateway().fetchLatest()
        assertTrue(result is ReleaseCheckResult.Fetched)
        val fetched = result as ReleaseCheckResult.Fetched
        assertEquals(listOf("/repos/amibas/exyz/releases/latest", "/download/Exyz-v0.15.0.apk.sha256"), requests)
        assertEquals(validSha, fetched.release.asset.sha256)
        assertEquals(ReleaseDigestSource.SIDECAR, fetched.release.asset.digestSource)
    }

    @Test
    fun rejectsMalformedDigestMissingSidecarAmbiguousSidecarAndConflict() = runBlocking {
        // Malformed native digest must NOT fall back to sidecar.
        val sidecarHits = AtomicInteger(0)
        server.handler = { req, out ->
            if (req.path.endsWith(".sha256")) sidecarHits.incrementAndGet()
            val payload = releaseJson(
                assets = listOf(apkAssetJson(digest = "sha256:not-hex"), sidecarAssetJson()),
            ).toByteArray(Charsets.UTF_8)
            out.send(200, "OK", body = payload)
        }
        assertTrue(gateway().fetchLatest() is ReleaseCheckResult.Failed)
        assertEquals(0, sidecarHits.get())

        // Missing sidecar when digest is absent.
        server.handler = { _, out ->
            val payload = releaseJson(assets = listOf(apkAssetJson(digest = null))).toByteArray(Charsets.UTF_8)
            out.send(200, "OK", body = payload)
        }
        assertTrue(gateway().fetchLatest() is ReleaseCheckResult.Failed)

        // Ambiguous duplicate sidecars.
        server.handler = { _, out ->
            val payload = releaseJson(
                assets = listOf(apkAssetJson(digest = null), sidecarAssetJson(), sidecarAssetJson()),
            ).toByteArray(Charsets.UTF_8)
            out.send(200, "OK", body = payload)
        }
        assertTrue(gateway().fetchLatest() is ReleaseCheckResult.Failed)

        // Malformed sidecar line (single space instead of two spaces, wrong basename, extra line).
        for (badBody in listOf(
            "$validSha Exyz-v0.15.0.apk\n",
            "$validSha  Other.apk\n",
            "$validSha *Exyz-v0.15.0.apk\n",
            "$validSha  Exyz-v0.15.0.apk\nextra\n",
        )) {
            server.handler = { req, out ->
                if (req.path.endsWith("/latest")) {
                    out.send(200, "OK", body = releaseJson(assets = listOf(apkAssetJson(digest = null), sidecarAssetJson())).toByteArray(Charsets.UTF_8))
                } else {
                    out.send(200, "OK", body = badBody.toByteArray(Charsets.UTF_8))
                }
            }
            assertTrue("Expected failure for bad sidecar: $badBody", gateway().fetchLatest() is ReleaseCheckResult.Failed)
        }

        // Conflicting native digest and sidecar content.
        val conflict = parseExpectedSha256(
            nativeDigest = "sha256:$validSha",
            sidecarContent = "$otherSha  Exyz-v0.15.0.apk\n",
            expectedApkName = "Exyz-v0.15.0.apk",
        )
        assertTrue(conflict is DigestResolution.Invalid)
    }

    @Test
    fun rejectsDraftPrereleaseInvalidTagAndInvalidApkAssets() = runBlocking {
        val badPayloads = listOf(
            releaseJson(draft = true),
            releaseJson(prerelease = true),
            releaseJson().replace("\"draft\":false,", ""),
            releaseJson().replace("\"prerelease\":false,", ""),
            releaseJson(assets = listOf(apkAssetJson(url = "https://"))),
            releaseJson(tag = "0.15.0"),
            releaseJson(tag = "v0.15.0-rc.1"),
            releaseJson(tag = "v0.15"),
            releaseJson(assets = emptyList()),
            releaseJson(assets = listOf(apkAssetJson(state = "starter"))),
            releaseJson(assets = listOf(apkAssetJson(), apkAssetJson())),
            releaseJson(assets = listOf(apkAssetJson(size = 0L))),
            releaseJson(assets = listOf(apkAssetJson(url = "http://github.com/amibas/exyz/releases/download/v0.15.0/Exyz-v0.15.0.apk"))),
        )
        for (body in badPayloads) {
            server.handler = { _, out ->
                out.send(200, "OK", body = body.toByteArray(Charsets.UTF_8))
            }
            val result = gateway().fetchLatest()
            assertTrue("Expected failure for payload: $body", result is ReleaseCheckResult.Failed)
        }
        assertEquals(ReleaseVersion.parse("0.1.0"), ReleaseVersion.parse("v0.1.0"))
        assertNull(ReleaseVersion.parseStrictTag("0.1.0"))
        assertNotNull(ReleaseVersion.parseStrictTag("v0.1.0"))
    }

    @Test
    fun reusesCachedSnapshotOn304AndOmitsIfNoneMatchWhenCacheMissing() = runBlocking {
        val seenIfNoneMatch = CopyOnWriteArrayList<String?>()
        server.handler = { req, out ->
            seenIfNoneMatch += req.headers["if-none-match"]
            if (req.headers["if-none-match"] != null) {
                out.send(304, "Not Modified", headers = mapOf("ETag" to "W/\"etag-v15\""), body = ByteArray(0))
            } else {
                out.send(
                    200,
                    "OK",
                    headers = mapOf("ETag" to "W/\"etag-v15\""),
                    body = releaseJson().toByteArray(Charsets.UTF_8),
                )
            }
        }

        val initial = gateway().fetchLatest() as ReleaseCheckResult.Fetched
        for (missingOrCorrupt in listOf(null, "{broken", initial.cachedReleaseJson.replace(".apk", ".part"))) {
            val refreshed = gateway().fetchLatest(cachedEtag = initial.etag, cachedReleaseJson = missingOrCorrupt)
            assertEquals(initial, refreshed)
        }
        assertEquals(initial, gateway().fetchLatest("invalid\netag", initial.cachedReleaseJson))
        val notModified = gateway().fetchLatest(
            cachedEtag = initial.etag,
            cachedReleaseJson = initial.cachedReleaseJson,
        )
        assertTrue(notModified is ReleaseCheckResult.NotModified)
        assertEquals(initial.release, (notModified as ReleaseCheckResult.NotModified).release)
        assertEquals(listOf(null, null, null, null, null, "W/\"etag-v15\""), seenIfNoneMatch)
        assertEquals(initial.release, decodeCachedRelease(initial.cachedReleaseJson))
    }

    @Test
    fun parsesRateLimitBackoffUsingLaterDeadlineOrOneMinuteFallback() = runBlocking {
        val now = 1_800_000_000_000L
        val nowSec = now / 1000L

        // Later X-RateLimit-Reset wins over shorter Retry-After.
        assertEquals(
            (nowSec + 300L) * 1000L,
            parseRateLimitResetAtMillis(retryAfterHeader = "60", rateLimitResetHeader = (nowSec + 300L).toString(), nowMillis = now),
        )
        // Later Retry-After wins over shorter X-RateLimit-Reset.
        assertEquals(
            now + 180_000L,
            parseRateLimitResetAtMillis(retryAfterHeader = "180", rateLimitResetHeader = (nowSec + 30L).toString(), nowMillis = now),
        )
        // Absent headers fall back to at least 1 minute.
        assertEquals(
            now + MIN_RATE_LIMIT_BACKOFF_MILLIS,
            parseRateLimitResetAtMillis(retryAfterHeader = null, rateLimitResetHeader = null, nowMillis = now),
        )

        // Live 403 with remaining=0 -> RateLimited.
        server.handler = { _, out ->
            out.send(
                403,
                "Forbidden",
                headers = mapOf(
                    "X-RateLimit-Remaining" to "0",
                    "X-RateLimit-Reset" to (nowSec + 120L).toString(),
                ),
                body = """{"message":"API rate limit exceeded"}""".toByteArray(Charsets.UTF_8),
            )
        }
        val limited = gateway(clock = { now }).fetchLatest()
        assertTrue(limited is ReleaseCheckResult.Failed)
        assertEquals(
            ReleaseFailure.RateLimited((nowSec + 120L) * 1000L),
            (limited as ReleaseCheckResult.Failed).failure,
        )

        // Generic 403 without rate limit indicators -> Network failure.
        server.handler = { _, out ->
            out.send(403, "Forbidden", body = """{"message":"Forbidden"}""".toByteArray(Charsets.UTF_8))
        }
        val forbidden = gateway(clock = { now }).fetchLatest()
        assertTrue((forbidden as ReleaseCheckResult.Failed).failure is ReleaseFailure.Network)

        // 429 without deadline headers -> 1 minute fallback.
        server.handler = { _, out ->
            out.send(429, "Too Many Requests", body = ByteArray(0))
        }
        val tooMany = gateway(clock = { now }).fetchLatest()
        assertEquals(
            ReleaseFailure.RateLimited(now + MIN_RATE_LIMIT_BACKOFF_MILLIS),
            (tooMany as ReleaseCheckResult.Failed).failure,
        )

        // Cooldown and backoff helpers.
        assertTrue(isStartupCooldownActive(now - 23 * 3600_000L, now))
        assertFalse(isStartupCooldownActive(now - 24 * 3600_000L, now))
        assertFalse(isStartupCooldownActive(now + 1000L, now)) // clock moved back
        assertTrue(isRateLimitBackoffActive(now + 1000L, now))
        assertFalse(isRateLimitBackoffActive(now, now))
    }

    @Test
    fun doesNotFollowSslRedirectOrLeakSignedRedirectUrl() = runBlocking {
        val secretUrl = "https://release-assets.githubusercontent.com/secret?X-Amz-Signature=supersecret"
        server.handler = { _, out ->
            out.send(
                302,
                "Found",
                headers = mapOf("Location" to secretUrl),
                body = ByteArray(0),
            )
        }

        val result = gateway().fetchLatest()
        assertTrue(result is ReleaseCheckResult.Failed)
        val message = (result as ReleaseCheckResult.Failed).failure.safeMessage
        assertFalse(message.contains("supersecret"))
        assertFalse(message.contains("release-assets"))
    }

    @Test
    fun returnsNoReleaseOn404AndNetworkFailureOn500() = runBlocking {
        server.handler = { _, out -> out.send(404, "Not Found", body = ByteArray(0)) }
        assertEquals(ReleaseCheckResult.NoRelease, gateway().fetchLatest())

        server.handler = { _, out -> out.send(500, "Server Error", body = ByteArray(0)) }
        val failure = gateway().fetchLatest() as ReleaseCheckResult.Failed
        assertTrue(failure.failure is ReleaseFailure.Network)
    }

    @Test
    fun rejectsMalformedAndNonLoopbackCleartextEndpointsBeforeConnecting() = runBlocking {
        for (url in listOf("https://", "http://example.com/")) {
            val result = ReleaseGateway(client, url, allowCleartextForTesting = true).fetchLatest()
            assertTrue((result as ReleaseCheckResult.Failed).failure is ReleaseFailure.InvalidRelease)
        }
        val result = gateway(allowCleartextForTesting = false).fetchLatest()
        assertTrue((result as ReleaseCheckResult.Failed).failure is ReleaseFailure.InvalidRelease)
    }

    private class LoopbackHttpServer : AutoCloseable {
        data class RequestLine(val method: String, val path: String, val headers: Map<String, String>)

        class ResponseWriter(private val out: BufferedOutputStream) {
            fun send(
                code: Int,
                reason: String,
                headers: Map<String, String> = emptyMap(),
                body: ByteArray,
            ) {
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                sb.append("Connection: close\r\n")
                if (headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                    sb.append("Content-Length: ").append(body.size).append("\r\n")
                }
                for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
                sb.append("\r\n")
                out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                if (body.isNotEmpty()) out.write(body)
                out.flush()
            }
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
                    handler(RequestLine(method, path, headers), ResponseWriter(BufferedOutputStream(s.getOutputStream())))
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
