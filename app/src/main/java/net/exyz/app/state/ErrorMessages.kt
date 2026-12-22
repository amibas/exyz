package net.exyz.app.state

import net.exyz.app.R
import net.exyz.app.data.BridgeException
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import java.io.IOException

internal fun userMessage(error: Throwable): Int = when (error) {
    is CancellationException -> throw error
    is BridgeException -> when (error) {
        is BridgeException.Auth -> R.string.auth_error
        is BridgeException.Denied -> R.string.denied
        is BridgeException.NotFound -> R.string.not_found
        is BridgeException.PageLimit -> R.string.page_limit
        is BridgeException.BadRequest -> R.string.bad_request
        is BridgeException.Limited -> R.string.limited
        is BridgeException.Network -> R.string.network_error
        is BridgeException.Decode -> R.string.decode_error
        is BridgeException.Unsupported -> R.string.generic_error
    }
    is IOException -> when (error.message) {
        "auth" -> R.string.auth_error
        "denied" -> R.string.denied
        "not_found" -> R.string.not_found
        "page_limit" -> R.string.page_limit
        "bad_request" -> R.string.bad_request
        "limited" -> R.string.limited
        "storage" -> R.string.storage_error
        "decode" -> R.string.decode_error
        else -> R.string.network_error
    }
    is JSONException -> R.string.decode_error
    else -> R.string.generic_error
}
