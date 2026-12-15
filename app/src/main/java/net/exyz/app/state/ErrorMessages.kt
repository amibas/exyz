package net.exyz.app.state

import net.exyz.app.R
import org.json.JSONException
import java.io.IOException

internal fun userMessage(error: Throwable): Int = when (error) {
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
