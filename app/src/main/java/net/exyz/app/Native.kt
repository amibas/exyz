package net.exyz.app

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import net.exyz.app.data.BridgeException
import net.exyz.app.data.BridgeJson
import net.exyz.app.data.WireErrorDto
import net.exyz.app.data.wireOp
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

internal object NativeClient {
    private const val PENDING = 0
    private const val IN_NATIVE = 1
    private const val DONE = 2
    private val requestIds = AtomicLong(0)
    @Volatile internal var executor: Executor = Executors.newCachedThreadPool()
    @Volatile internal var transport: NativeBridgeTransport = JniNativeBridgeTransport

    suspend fun request(
        site: Site,
        action: String,
        arg: String,
        page: Int,
        username: String,
        key: String,
        limit: Int = 0,
        isCurrent: () -> Boolean = { true },
    ): String {
        if (!isCurrent()) throw CancellationException()
        val requestId = requestIds.incrementAndGet()
        val state = AtomicInteger(PENDING)
        val opJson = try {
            wireOp(action, arg, page, limit)
        } catch (error: IllegalArgumentException) {
            throw BridgeException.BadRequest(error.message ?: "Invalid request")
        } catch (error: Exception) {
            throw BridgeException.BadRequest(error.message ?: "Invalid request")
        }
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
                    val envelope = transport.request(requestId, site.id, opJson, username, key)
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

    private fun decodeEnvelope(raw: String): String {
        val root = try {
            BridgeJson.parseToJsonElement(raw).jsonObject
        } catch (error: Exception) {
            throw BridgeException.Decode("Malformed native bridge response", error)
        }
        val hasOk = "ok" in root
        val hasError = "err" in root
        if (hasOk == hasError) throw BridgeException.Decode("Native bridge response must contain one result")
        if (hasError) {
            val failure = try { BridgeJson.decodeFromJsonElement<WireErrorDto>(root.getValue("err")) }
            catch (error: Exception) { throw BridgeException.Decode("Malformed native bridge error", error) }
            throw BridgeException.from(failure)
        }
        return root.getValue("ok").toString()
    }
}
