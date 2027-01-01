package net.exyz.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.model.PoolOnlineEvidence

internal sealed class BridgeException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class Auth : BridgeException("auth")
    class Denied : BridgeException("Request denied by the Site")
    class NotFound : BridgeException("Requested Site resource was not found")
    class PageLimit : BridgeException("Site page limit reached")
    class BadRequest(message: String, val httpStatus: Int? = null) : BridgeException(message)
    class Limited(val httpStatus: Int?, val retryAfterMs: ULong?) :
        BridgeException(if (httpStatus == null) "Site rate limit exceeded" else "Site rate limit exceeded (HTTP $httpStatus)") {
        val waitMs get() = retryAfterMs?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0L
    }
    class Network(message: String = "Site request failed") : BridgeException(message)
    class Decode(message: String, cause: Throwable? = null) : BridgeException(message, cause)
    class Unsupported : BridgeException("Operation is not supported by this Site")

    companion object {
        fun from(error: WireErrorDto): BridgeException = when (error.code) {
            "auth" -> Auth()
            "denied" -> Denied()
            "not_found" -> NotFound()
            "page_limit" -> PageLimit()
            "bad_request" -> BadRequest("Invalid request for this Site", error.httpStatus)
            "limited" -> Limited(error.httpStatus, error.retryAfterMs?.jsonPrimitive?.content?.toULongOrNull())
            "network" -> Network()
            "decode" -> Decode("Could not decode Site response")
            "cancelled" -> throw CancellationException("Native request cancelled")
            "unsupported" -> Unsupported()
            else -> Decode("Unknown native bridge error code: ${error.code}")
        }
    }
}

private val PERMANENT_BRIDGE_MESSAGES = setOf("auth", "denied", "not_found", "page_limit", "bad_request", "decode")

internal fun Throwable.isPermanentBridgeError(): Boolean = when (this) {
    is BridgeException.Auth,
    is BridgeException.Denied,
    is BridgeException.NotFound,
    is BridgeException.PageLimit,
    is BridgeException.BadRequest,
    is BridgeException.Decode,
    is BridgeException.Unsupported,
    -> true
    is BridgeException.Network,
    is BridgeException.Limited,
    -> false
    is IOException -> message in PERMANENT_BRIDGE_MESSAGES
    is IllegalArgumentException -> true
    else -> false
}

internal fun Throwable.allowsPoolFallback(): Boolean = this is IOException && !isPermanentBridgeError()

internal fun Throwable.toPoolOnlineErrorEvidence(singlePost: Boolean = false): PoolOnlineEvidence = when (this) {
    is BridgeException.Auth -> PoolOnlineEvidence.AccessDenied("auth")
    is BridgeException.Denied -> PoolOnlineEvidence.AccessDenied("denied")
    is BridgeException.NotFound -> if (singlePost) PoolOnlineEvidence.ConfirmedAbsent else PoolOnlineEvidence.TransientError("not_found", false)
    is BridgeException.Limited -> PoolOnlineEvidence.TransientError("limited")
    is BridgeException.Network -> PoolOnlineEvidence.TransientError("network")
    // android-bridge/src/wire.rs maps HTTP 410 to PageLimit; never infer deletion from it.
    is BridgeException.PageLimit -> PoolOnlineEvidence.TransientError("page_limit", false)
    is BridgeException.BadRequest -> PoolOnlineEvidence.TransientError("bad_request", false)
    is BridgeException.Decode -> PoolOnlineEvidence.TransientError("decode", false)
    is BridgeException.Unsupported -> PoolOnlineEvidence.TransientError("unsupported", false)
    is IOException -> when (message) {
        "auth" -> PoolOnlineEvidence.AccessDenied("auth")
        "denied" -> PoolOnlineEvidence.AccessDenied("denied")
        "not_found" -> if (singlePost) PoolOnlineEvidence.ConfirmedAbsent else PoolOnlineEvidence.TransientError("not_found", false)
        else -> PoolOnlineEvidence.TransientError(message ?: "io", allowsPoolFallback())
    }
    else -> PoolOnlineEvidence.TransientError("error", false)
}
