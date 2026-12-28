package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.Post
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection

internal data class VoteState(
    val confirmed: Vote? = null,
    val optimistic: Vote? = null,
    val checking: Boolean = false,
    val problem: VoteProblem? = null,
    val waiting: Boolean = false,
) {
    val pending get() = optimistic != null
    val score get() = (optimistic ?: confirmed)?.score
    val direction get() = (optimistic ?: confirmed)?.direction ?: VoteDirection.Unknown
    val enabled get() = !pending && !checking && !waiting && direction != VoteDirection.Unknown
}

/** Shared by open entries for the same Post. All transitions use the SiteSession lock. */
internal class PostVoteTarget(private val session: SiteSession, private val id: Long) {
    val state = MutableStateFlow(VoteState())
    var readers = 0
    private var generation = 0L
    private var mutation: Job? = null
    private var cooldown: Job? = null

    fun reset(preserveWait: Boolean = false) {
        val before = state.value
        generation++
        mutation?.cancel()
        cooldown?.cancel()
        state.value = VoteState()
        if (preserveWait && before.waiting && before.problem != null) fail(null, before.problem)
    }

    fun beginRead(): Long? = synchronized(session) {
        if (state.value.pending || state.value.waiting) return null
        state.value = VoteState(checking = true)
        ++generation
    }

    fun finishRead(token: Long, post: Post, direction: VoteDirection): Boolean {
        if (token != generation) return false
        settle(Vote(post.score, direction))
        return true
    }

    fun cancelRead(token: Long) {
        if (token == generation && state.value.checking) state.value = VoteState()
    }

    fun failRead(token: Long, error: Exception) {
        if (token == generation) fail(null, voteProblem(error))
    }

    fun tap(button: VoteDirection, gateway: GalleryGateway): Unit = synchronized(session) {
        val before = state.value
        val auth = session.credentials.get()
        if (!auth.isSignedIn || !session.site.capabilities.postVoting || !before.enabled) return
        val current = before.confirmed ?: return
        val next = current.tap(button) ?: return
        val epoch = session.epoch.get()
        val token = ++generation
        state.value = VoteState(confirmed = current, optimistic = next)
        mutation = session.scope.launch {
            val isCurrent = { session.epoch.get() == epoch }
            var problem: VoteProblem? = null
            val result = try {
                gateway.postVote(id, next.direction, auth, isCurrent)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                problem = voteProblem(error)
                null
            }
            synchronized(session) {
                if (!isCurrent() || token != generation) return@launch
                if (problem != null && (problem.retryAfterMs > 0 || !problem.reconcile)) {
                    fail(if (problem.reconcile) current.copy(direction = VoteDirection.Unknown) else current, problem)
                    return@launch
                }
                // Blep can return zero despite retaining a vote with no_unvote=true.
                if (result != null && result.direction == next.direction) {
                    settle(result)
                    return@launch
                }
                state.value = VoteState(confirmed = current.copy(direction = VoteDirection.Unknown), checking = true, problem = problem)
            }
            try {
                val read = gateway.postDetail(id, auth, isCurrent)
                session.cacheIfCurrent(epoch) {
                    if (token == generation) settle(Vote(read.post.score, read.vote), reconciledVoteProblem(problem, next.direction, read.vote))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                session.cacheIfCurrent(epoch) {
                    if (token == generation) fail(current.copy(direction = VoteDirection.Unknown), voteProblem(error))
                }
            }
        }
    }

    private fun settle(vote: Vote, problem: VoteProblem? = null) {
        session.postCache.confirmScore(id, vote.score)
        state.value = VoteState(confirmed = vote, problem = problem)
    }

    private fun fail(before: Vote?, problem: VoteProblem) {
        state.value = VoteState(confirmed = before, problem = problem, waiting = problem.retryAfterMs > 0)
        if (problem.retryAfterMs > 0) {
            val token = generation
            cooldown = session.scope.launch {
                retryCountdown(problem.retryAfterMs) { remaining ->
                    synchronized(session) {
                        if (token == generation) state.value = state.value.copy(waiting = remaining > 0,
                            problem = state.value.problem?.copy(retryAfterMs = remaining))
                    }
                }
            }
        }
    }
}
