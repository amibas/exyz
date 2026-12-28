package net.exyz.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonPrimitive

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
