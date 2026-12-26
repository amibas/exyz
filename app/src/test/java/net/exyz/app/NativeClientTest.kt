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
import net.exyz.app.data.BridgeException
import net.exyz.app.data.wireFields
import net.exyz.app.data.wireOperation
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class NativeClientTest {
    @Test
    fun encodesOperationsAndUnwrapsStructuredEnvelope() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        try {
            NativeClient.executor = Executor { it.run() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    assertEquals("e621", siteId)
                    assertEquals("alice", username)
                    assertEquals("key", apiKey)
                    assertEquals("search", kotlinx.serialization.json.Json.parseToJsonElement(opJson)
                        .jsonObject.getValue("op").jsonPrimitive.content)
                    return "{\"ok\":[1,2],\"ignored\":true}"
                }
                override fun cancel(requestId: Long) = Unit
            }
            assertEquals("[1,2]", NativeClient.request(
                Site.E621,
                wireOperation("search", wireFields("tags" to kotlinx.serialization.json.JsonPrimitive("fox"))),
                "alice",
                "key",
            ).toString())
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun cancellingPendingRequestPreventsTransportEntry() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        val queued = mutableListOf<Runnable>()
        val calls = AtomicInteger()
        try {
            NativeClient.executor = Executor { queued += it }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    calls.incrementAndGet()
                    return "{\"ok\":{}}"
                }
                override fun cancel(requestId: Long) = Unit
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                NativeClient.request(Site.E621, wireOperation("settings"), "alice", "key")
            }
            assertEquals(1, queued.size)
            job.cancelAndJoin()
            queued.single().run()
            assertEquals(0, calls.get())
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun cancellingInNativeCallsTransportCancelWithTheSameRequestId() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val enteredRequestId = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Long>()
        try {
            NativeClient.executor = Executor { Thread(it).start() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    enteredRequestId.complete(requestId)
                    entered.countDown()
                    release.await()
                    return "{\"ok\":{}}"
                }
                override fun cancel(requestId: Long) { cancelled.complete(requestId) }
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                NativeClient.request(Site.BLEP, wireOperation("settings"), "alice", "key")
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertEquals(enteredRequestId.await(), cancelled.await())
        } finally {
            release.countDown()
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun cancellationAfterNativeCompletionDoesNotCancelFinishedRequest() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        val queued = mutableListOf<Runnable>()
        var cancelCalls = 0
        try {
            NativeClient.executor = Executor { queued += it }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = "{\"ok\":{}}"
                override fun cancel(requestId: Long) { cancelCalls++ }
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                NativeClient.request(Site.E621, wireOperation("settings"), "alice", "key")
            }
            assertEquals(1, queued.size)
            queued.single().run()
            job.cancelAndJoin()
            assertEquals(0, cancelCalls)
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun preservesLimitedErrorMetadata() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        try {
            NativeClient.executor = Executor { it.run() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"limited\",\"http_status\":429,\"retry_after_ms\":4200}}"
                override fun cancel(requestId: Long) = Unit
            }
            val error = runCatching {
                NativeClient.request(Site.E621, wireOperation("settings"), "alice", "key")
            }.exceptionOrNull()
            assertTrue(error is BridgeException.Limited)
            assertEquals(429, (error as BridgeException.Limited).httpStatus)
            assertEquals(4200uL, error.retryAfterMs)
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun keepsLimitedClassificationForMaximumUnsignedRetryDelay() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        try {
            NativeClient.executor = Executor { it.run() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"limited\",\"http_status\":503,\"retry_after_ms\":18446744073709551615}}"
                override fun cancel(requestId: Long) = Unit
            }
            val error = runCatching {
                NativeClient.request(Site.E621, wireOperation("settings"), "alice", "key")
            }.exceptionOrNull()
            assertTrue(error is BridgeException.Limited)
            assertEquals(503, (error as BridgeException.Limited).httpStatus)
            assertEquals(ULong.MAX_VALUE, error.retryAfterMs)
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun translatesCancelledEnvelopeToCoroutineCancellation() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        try {
            NativeClient.executor = Executor { it.run() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"cancelled\",\"http_status\":null,\"retry_after_ms\":null}}"
                override fun cancel(requestId: Long) = Unit
            }
            val error = runCatching {
                NativeClient.request(Site.E621, wireOperation("settings"), "alice", "key")
            }.exceptionOrNull()
            assertTrue(error is kotlinx.coroutines.CancellationException)
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }

    @Test
    fun translatesUnsupportedEnvelopeToTypedBridgeException() = runBlocking {
        val previousTransport = NativeClient.transport
        val previousExecutor = NativeClient.executor
        try {
            NativeClient.executor = Executor { it.run() }
            NativeClient.transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    "{\"err\":{\"code\":\"unsupported\",\"http_status\":null,\"retry_after_ms\":null}}"
                override fun cancel(requestId: Long) = Unit
            }
            val error = runCatching {
                NativeClient.request(Site.BLEP, wireOperation("account_avatar"), "alice", "key")
            }.exceptionOrNull()
            assertTrue(error is BridgeException.Unsupported)
        } finally {
            NativeClient.transport = previousTransport
            NativeClient.executor = previousExecutor
        }
    }
}
