package net.exyz.app

import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.FetchResult
import coil.fetch.SourceResult
import coil.request.Options
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.source

internal class ResumableGifFetcherFactory(
    private val httpClient: OkHttpClient,
) : Fetcher.Factory<HttpUrl> {
    override fun create(data: HttpUrl, options: Options, imageLoader: ImageLoader): Fetcher? =
        if (data.encodedPath.endsWith(".gif", ignoreCase = true)) {
            ResumableGifFetcher(data.toString(), options, httpClient)
        } else {
            null
        }
}

private class ResumableGifFetcher(
    private val url: String,
    private val options: Options,
    private val httpClient: OkHttpClient,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bytes = ByteArrayOutputStream()
        val headers = options.headers
        var totalBytes: Long? = null
        var attempts = 0
        var lastFailure: IOException? = null

        while (attempts < MAX_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val offset = bytes.size().toLong()
            val total = totalBytes
            if (total != null && offset >= total) break

            val request = Request.Builder().url(url).apply {
                headers.names().forEach { name ->
                    headers[name]?.let { header(name, it) }
                }
                if (offset > 0) header("Range", "bytes=$offset-")
            }.build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty response body")
                    if (offset > 0 && response.code == 200) {
                        bytes.reset()
                    } else if (response.code == 206) {
                        totalBytes = parseTotal(response.header("Content-Range")) ?: totalBytes
                    } else {
                        totalBytes = body.contentLength().takeIf { it >= 0 } ?: totalBytes
                    }
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            bytes.write(buffer, 0, read)
                        }
                    }
                }
            } catch (error: IOException) {
                lastFailure = error
                attempts++
                if (attempts >= MAX_ATTEMPTS) break
                delay(150L * attempts.coerceAtMost(6))
                continue
            }

            val expected = totalBytes
            if (expected == null || bytes.size().toLong() >= expected) break
            lastFailure = IOException("Incomplete GIF download: ${bytes.size()} / $expected")
            attempts++
            if (attempts >= MAX_ATTEMPTS) break
            delay(150L * attempts.coerceAtMost(6))
        }

        val expected = totalBytes
        if (bytes.size() == 0 || (expected != null && bytes.size().toLong() < expected)) {
            throw lastFailure ?: IOException("Incomplete GIF download")
        }
        val source = bytes.toByteArray().inputStream().source().buffer()
        return SourceResult(
            source = ImageSource(source, options.context),
            mimeType = "image/gif",
            dataSource = DataSource.NETWORK,
        )
    }

    private fun parseTotal(header: String?): Long? {
        val slash = header?.lastIndexOf('/') ?: return null
        return header.substring(slash + 1).toLongOrNull()?.takeIf { it > 0 }
    }

    private companion object {
        const val MAX_ATTEMPTS = 24
    }
}
