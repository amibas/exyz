package net.exyz.app.state

import net.exyz.app.R
import net.exyz.app.data.BridgeException

internal data class VoteProblem(
    val message: Int,
    val reconcile: Boolean = false,
    val retryAfterMs: Long = 0,
    val signIn: Boolean = false,
)

internal fun voteProblem(error: Exception): VoteProblem = when (error) {
    is BridgeException.Auth -> VoteProblem(R.string.vote_sign_in, signIn = true)
    is BridgeException.Denied -> VoteProblem(R.string.vote_denied)
    is BridgeException.BadRequest -> VoteProblem(R.string.vote_rejected, reconcile = error.httpStatus == 422)
    is BridgeException.Limited -> VoteProblem(
        R.string.limited,
        reconcile = error.httpStatus == 503,
        retryAfterMs = error.retryAfterMs?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0,
    )
    is BridgeException.NotFound, is BridgeException.Unsupported -> VoteProblem(userMessage(error))
    else -> VoteProblem(R.string.vote_uncertain, reconcile = true)
}
