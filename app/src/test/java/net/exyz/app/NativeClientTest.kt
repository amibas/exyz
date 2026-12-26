package net.exyz.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.data.BridgeException
import net.exyz.app.data.wireFields
import net.exyz.app.data.wireOperation
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeClientTest {
    @Test
    fun encodesOperationsAndUnwrapsStructuredEnvelope() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    assertEquals("e621", siteId)
                    assertEquals("alice", username)
                    assertEquals("key", apiKey)
                    assertEquals("search", Json.parseToJsonElement(opJson).jsonObject.getValue("op").jsonPrimitive.content)
                    return "{\"ok\":[1,2],\"ignored\":true}"
                }
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )
        assertEquals(
            "[1,2]",
            client.request(
                Site.E621,
                wireOperation("search", wireFields("tags" to JsonPrimitive("fox"))),
                "alice",
                "key",
            ).toString(),
        )
    }

    @Test
    fun cancellingPendingRequestPreventsTransportEntry() = runBlocking {
        val queued = mutableListOf<Runnable>()
        val calls = AtomicInteger()
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    calls.incrementAndGet()
                    return "{\"ok\":{}}"
                }
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { queued += it },
        )
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            client.request(Site.E621, wireOperation("settings"), "alice", "key")
        }
        assertEquals(1, queued.size)
        job.cancelAndJoin()
        queued.single().run()
        assertEquals(0, calls.get())
    }

    @Test
    fun cancellingInNativeCallsTransportCancelWithTheSameRequestId() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val enteredRequestId = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Long>()
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    enteredRequestId.complete(requestId)
                    entered.countDown()
                    release.await()
                    return "{\"ok\":{}}"
                }
                override fun cancel(requestId: Long) { cancelled.complete(requestId) }
            },
            executor = Executor { Thread(it).start() },
        )
        try {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                client.request(Site.BLEP, wireOperation("settings"), "alice", "key")
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertEquals(enteredRequestId.await(), cancelled.await())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun cancellationAfterNativeCompletionDoesNotCancelFinishedRequest() = runBlocking {
        val queued = mutableListOf<Runnable>()
        var cancelCalls = 0
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = "{\"ok\":{}}"
                override fun cancel(requestId: Long) { cancelCalls++ }
            },
            executor = Executor { queued += it },
        )
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            client.request(Site.E621, wireOperation("settings"), "alice", "key")
        }
        assertEquals(1, queued.size)
        queued.single().run()
        job.cancelAndJoin()
        assertEquals(0, cancelCalls)
    }

    @Test
    fun preservesLimitedErrorMetadata() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"limited\",\"http_status\":429,\"retry_after_ms\":4200}}"
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )
        val error = runCatching {
            client.request(Site.E621, wireOperation("settings"), "alice", "key")
        }.exceptionOrNull()
        assertTrue(error is BridgeException.Limited)
        assertEquals(429, (error as BridgeException.Limited).httpStatus)
        assertEquals(4200uL, error.retryAfterMs)
    }

    @Test
    fun keepsLimitedClassificationForMaximumUnsignedRetryDelay() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"limited\",\"http_status\":503,\"retry_after_ms\":18446744073709551615}}"
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )
        val error = runCatching {
            client.request(Site.E621, wireOperation("settings"), "alice", "key")
        }.exceptionOrNull()
        assertTrue(error is BridgeException.Limited)
        assertEquals(503, (error as BridgeException.Limited).httpStatus)
        assertEquals(ULong.MAX_VALUE, error.retryAfterMs)
    }

    @Test
    fun translatesCancelledEnvelopeToCoroutineCancellation() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"cancelled\",\"http_status\":null,\"retry_after_ms\":null}}"
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )
        val error = runCatching {
            client.request(Site.E621, wireOperation("settings"), "alice", "key")
        }.exceptionOrNull()
        assertTrue(error is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun translatesUnsupportedEnvelopeToTypedBridgeException() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"unsupported\",\"http_status\":null,\"retry_after_ms\":null}}"
                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )
        val error = runCatching {
            client.request(Site.BLEP, wireOperation("account_avatar"), "alice", "key")
        }.exceptionOrNull()
        assertTrue(error is BridgeException.Unsupported)
    }
}
