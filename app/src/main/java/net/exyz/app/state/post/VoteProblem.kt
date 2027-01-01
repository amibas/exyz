package net.exyz.app.state

import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.model.VoteDirection

internal data class VoteProblem(
    val message: Int,
    val reconcile: Boolean = false,
    val retryAfterMs: Long = 0,
    val signIn: Boolean = false,
)

internal fun reconciledVoteProblem(problem: VoteProblem?, requested: VoteDirection?, actual: VoteDirection): VoteProblem? {
    if (actual == VoteDirection.Unknown) return problem ?: VoteProblem(R.string.vote_uncertain, reconcile = true)
    if (problem?.message == R.string.vote_rejected || problem?.message == R.string.vote_denied) return problem
    if (requested == null) return null
    return if (requested == actual) null else VoteProblem(R.string.vote_rejected)
}

internal suspend fun retryCountdown(waitMs: Long, tick: (Long) -> Unit) {
    val deadline = System.nanoTime() + waitMs * 1_000_000L
    while (true) {
        val remaining = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
        if (remaining == 0L) {
            tick(0)
            return
        }
        kotlinx.coroutines.delay(minOf(remaining, 1000L))
    }
}

internal fun voteProblem(error: Exception): VoteProblem = when (error) {
    is BridgeException.Auth -> VoteProblem(R.string.vote_sign_in, signIn = true)
    is BridgeException.Denied -> VoteProblem(R.string.vote_denied)
    is BridgeException.BadRequest -> VoteProblem(R.string.vote_rejected, reconcile = error.httpStatus == 422)
    is BridgeException.Limited -> VoteProblem(
        R.string.limited,
        reconcile = error.httpStatus == 503,
        retryAfterMs = error.waitMs,
    )
    is BridgeException.NotFound, is BridgeException.Unsupported -> VoteProblem(userMessage(error))
    else -> VoteProblem(R.string.vote_uncertain, reconcile = true)
}
