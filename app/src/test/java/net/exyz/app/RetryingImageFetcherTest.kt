package net.exyz.app

import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.network.HttpException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetryingImageFetcherTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val request = Request.Builder().url("https://static.example.test/posts/1/original.png").build()

    @Test
    fun retriesIncompleteResponseBodiesFromTheBeginning() = runBlocking {
        val delays = mutableListOf<Long>()
        var attempts = 0
        var closed = 0
        val fetcher = fetcher({ delays += it }) {
            response(200, if (++attempts <= 2) incompleteBody { closed++ } else "complete image".toResponseBody())
        }

        assertEquals("complete image", fetchText(fetcher))
        assertEquals(3, attempts)
        assertEquals(2, closed)
        assertEquals(listOf(250L, 500L), delays)
        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun retriesConnectionFailuresAndHttp5xxWithExponentialBackoff() = runBlocking {
        val delays = mutableListOf<Long>()
        var attempts = 0
        val fetcher = fetcher({ delays += it }) {
            when (++attempts) {
                1 -> throw IOException("connection reset before headers")
                2 -> response(503)
                else -> response(200)
            }
        }

        assertEquals("complete image", fetchText(fetcher))
        assertEquals(3, attempts)
        assertEquals(listOf(250L, 500L), delays)
    }

    @Test
    fun givesUpAfterTwoRetries() {
        val failures = mapOf<Class<out Exception>, () -> Response>(
            IOException::class.java to { throw IOException("timed out") },
            HttpException::class.java to { response(502) },
        )
        for ((type, failure) in failures) {
            val delays = mutableListOf<Long>()
            var attempts = 0
            val fetcher = fetcher({ delays += it }) {
                attempts++
                failure()
            }

            assertThrows(type) { runBlocking { fetchText(fetcher) } }
            assertEquals(3, attempts)
            assertEquals(listOf(250L, 500L), delays)
        }
    }

    @Test
    fun http403And404FailOnTheFirstAttempt() {
        for (code in listOf(403, 404)) {
            var attempts = 0
            val fetcher = fetcher({ error("A client error must fail immediately") }) {
                attempts++
                response(code)
            }

            val error = assertThrows(HttpException::class.java) { runBlocking { fetchText(fetcher) } }
            assertEquals(code, error.response.code)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun gifUrlsAreExcludedEvenWithMixedCaseOrAQuery() {
        val gif = "https://static.example.test/posts/1/original.GiF?type=.jpg".toHttpUrl()
        val jpeg = "https://static.example.test/posts/1/original.jpg?type=.gif".toHttpUrl()

        assertFalse(RetryingImageFetcher.Factory.handles(gif.scheme, gif.encodedPath))
        assertTrue(RetryingImageFetcher.Factory.handles(jpeg.scheme, jpeg.encodedPath))
        assertFalse(RetryingImageFetcher.Factory.handles("file", "/images/original.png"))
    }

    @Test
    fun propagatedCancellationDoesNotEnterBackoffOrRetry() {
        var attempts = 0
        val fetcher = RetryingImageFetcher(
            delegate = Fetcher {
                attempts++
                throw CancellationException("stop image request")
            },
            cacheDirectory = { temp.root },
            pause = { error("A cancelled request must not back off") },
        )

        assertThrows(CancellationException::class.java) { runBlocking { fetcher.fetch() } }
        assertEquals(1, attempts)
    }

    @Test
    fun cancellingDuringBackoffAbortsBeforeTheNextAttempt() = runBlocking {
        var attempts = 0
        val backingOff = CompletableDeferred<Unit>()
        val fetcher = fetcher(pause = {
            backingOff.complete(Unit)
            awaitCancellation()
        }) {
            attempts++
            response(503)
        }

        val request = launch { fetchText(fetcher) }
        backingOff.await()
        request.cancelAndJoin()

        assertTrue(request.isCancelled)
        assertEquals(1, attempts)
    }

    private fun fetcher(pause: suspend (Long) -> Unit, send: () -> Response): RetryingImageFetcher {
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false)
            .addInterceptor { send() }
            .build()
        return RetryingImageFetcher(
            delegate = Fetcher {
                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    response.close()
                    throw HttpException(response)
                }
                SourceResult(ImageSource(response.body!!.source(), temp.root), "image/png", DataSource.NETWORK)
            },
            cacheDirectory = { temp.root },
            pause = pause,
        )
    }

    private suspend fun fetchText(fetcher: Fetcher): String =
        (fetcher.fetch() as SourceResult).source.use { it.source().readUtf8() }

    private fun response(code: Int, body: ResponseBody = "complete image".toResponseBody()): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test response").body(body).build()

    private fun incompleteBody(onClose: () -> Unit): ResponseBody = object : ResponseBody() {
        private val stream = object : Source {
            private var started = false

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (started) throw IOException("connection reset during body read")
                started = true
                sink.writeUtf8("partial")
                return 7
            }

            override fun close() = onClose()
            override fun timeout(): Timeout = Timeout.NONE
        }.buffer()

        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = 14L
        override fun source(): BufferedSource = stream
    }
}
