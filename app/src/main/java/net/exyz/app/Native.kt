package net.exyz.app

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.decodeFromString
import net.exyz.app.data.BridgeException
import net.exyz.app.data.BridgeJson
import net.exyz.app.data.WireEnvelopeDto
import net.exyz.app.model.Site
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface NativeBridgeTransport {
    fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String
    fun cancel(requestId: Long)
}

internal object Native {
    init { System.loadLibrary("exyz_bridge") }

    external fun execute(requestId: Long, site: String, opJson: String, username: String, key: String): String
    external fun cancel(requestId: Long)
}

private object JniNativeBridgeTransport : NativeBridgeTransport {
    override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
        Native.execute(requestId, siteId, opJson, username, apiKey)

    override fun cancel(requestId: Long) = Native.cancel(requestId)
}

internal class NativeClient(
    private val transport: NativeBridgeTransport = JniNativeBridgeTransport,
    private val executor: Executor = Executors.newCachedThreadPool(),
) {
    private val requestIds = AtomicLong(0)

    suspend fun request(
        site: Site,
        op: JsonObject,
        username: String,
        key: String,
        isCurrent: () -> Boolean = { true },
    ): JsonElement {
        if (!isCurrent()) throw CancellationException()
        val requestId = requestIds.incrementAndGet()
        val state = AtomicInteger(PENDING)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                when {
                    state.compareAndSet(PENDING, DONE) -> Unit
                    state.compareAndSet(IN_NATIVE, DONE) -> try { transport.cancel(requestId) } catch (_: Exception) { }
                }
            }
            executor.execute {
                if (!state.compareAndSet(PENDING, IN_NATIVE)) return@execute
                try {
                    val envelope = transport.request(requestId, site.id, op.toString(), username, key)
                    val result = decodeEnvelope(envelope)
                    if (!isCurrent()) throw CancellationException()
                    if (state.compareAndSet(IN_NATIVE, DONE)) {
                        continuation.resume(result)
                    }
                } catch (error: Throwable) {
                    if (state.compareAndSet(IN_NATIVE, DONE)) continuation.resumeWithException(error)
                }
            }
        }
    }

    private fun decodeEnvelope(raw: String): JsonElement {
        val envelope = try {
            BridgeJson.decodeFromString<WireEnvelopeDto>(raw)
        } catch (error: Exception) {
            throw BridgeException.Decode("Malformed native bridge response", error)
        }
        if ((envelope.ok != null) == (envelope.error != null)) {
            throw BridgeException.Decode("Native bridge response must contain one result")
        }
        envelope.error?.let { throw BridgeException.from(it) }
        return requireNotNull(envelope.ok)
    }

    private companion object {
        const val PENDING = 0
        const val IN_NATIVE = 1
        const val DONE = 2
    }
}
