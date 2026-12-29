package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.model.Blacklist
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection

internal data class VoteState(
    val confirmed: Vote? = null,
    val optimistic: Vote? = null,
    val checking: Boolean = false,
    val problem: VoteProblem? = null,
    val waiting: Boolean = false,
    val requested: VoteDirection? = null,
) {
    val pending get() = optimistic != null
    val score get() = (optimistic ?: confirmed)?.score
    val direction get() = (optimistic ?: confirmed)?.direction ?: VoteDirection.Unknown
    val enabled get() = !pending && !checking && !waiting && direction != VoteDirection.Unknown
}

internal data class PostRead(val post: Post? = null, val error: Int? = null)
internal data class PostSnapshot(val read: PostRead? = null, val vote: VoteState = VoteState())

/** Shared by open entries for the same Post. All transitions use the SiteSession lock. */
internal class PostVoteTarget(private val session: SiteSession, private val id: Long) {
    val state = MutableStateFlow(PostSnapshot())
    private var vote: VoteState
        get() = state.value.vote
        set(value) { state.value = state.value.copy(vote = value) }
    var uploadOwner: Long? = null
    var readers = 0
    private var generation = 0L
    private var mutation: Job? = null
    private var cooldown: Job? = null

    fun reset(preserveWait: Boolean = false) {
        val before = vote
        generation++
        mutation?.cancel()
        cooldown?.cancel()
        state.value = PostSnapshot(vote = VoteState(requested = before.requested.takeIf { preserveWait }))
        if (preserveWait && before.waiting && before.problem != null) fail(null, before.problem)
    }

    fun beginRead(): Long? = synchronized(session) {
        if (vote.pending || vote.waiting) return null
        vote = VoteState(checking = true, requested = vote.requested)
        ++generation
    }

    fun permits(post: Post): Boolean {
        val prefs = session.preferences.state.value
        return prefs.filterReady && post.site == session.site && post.id == id &&
            post.passesContentFilter(session.isEffectiveSafe(), Blacklist(prefs.value.blocked), prefs.value.blockAuthors, uploadOwner)
    }

    fun finishRead(token: Long, post: Post, direction: VoteDirection, problem: VoteProblem? = null) {
        if (token != generation) return
        if (!permits(post)) {
            revoke(R.string.filtered_post, post)
            return
        }
        session.postCache.acceptDetail(post)
        val requested = vote.requested
        val feedback = if (requested != null) reconciledVoteProblem(problem, requested, direction) else null
        settle(Vote(post.score, direction), feedback, PostRead(post))
    }

    fun withhold(post: Post) {
        val owner = uploadOwner
        val evidence = if (post.uploaderId <= 0 && owner != null) post.copy(uploaderId = owner) else post
        session.postCache.revoke(id, filteredPost = evidence)
    }

    fun revoke(error: Int, post: Post? = null) {
        if (post == null) session.postCache.revoke(id) else withhold(post)
        state.value = PostSnapshot(PostRead(error = error))
    }

    fun cancelRead(token: Long) {
        if (token == generation && vote.checking) vote = VoteState(requested = vote.requested)
    }

    fun failRead(token: Long, error: Exception) {
        if (token != generation) return
        if (error is BridgeException.Denied || error is BridgeException.NotFound) revoke(userMessage(error))
        else fail(vote.confirmed, voteProblem(error))
    }

    fun tap(button: VoteDirection, gateway: GalleryGateway): Unit = synchronized(session) {
        val before = vote
        val auth = session.credentials.get()
        if (!auth.isSignedIn || !session.site.capabilities.postVoting || !before.enabled) return
        val current = before.confirmed ?: return
        val next = current.tap(button) ?: return
        val epoch = session.epoch.get()
        val token = ++generation
        vote = VoteState(confirmed = current, optimistic = next, requested = next.direction)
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
                vote = VoteState(confirmed = current.copy(direction = VoteDirection.Unknown), checking = true,
                    problem = problem, requested = next.direction)
            }
            try {
                val read = gateway.postDetail(id, auth, isCurrent)
                session.cacheIfCurrent(epoch) {
                    finishRead(token, read.post, read.vote, problem)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                session.cacheIfCurrent(epoch) {
                    failRead(token, error)
                }
            }
        }
    }

    private fun settle(result: Vote, problem: VoteProblem? = null, read: PostRead? = state.value.read) {
        session.postCache.confirmScore(id, result.score)
        state.value = PostSnapshot(read, VoteState(confirmed = result, problem = problem,
            requested = vote.requested.takeIf { result.direction == VoteDirection.Unknown }))
    }

    private fun fail(before: Vote?, problem: VoteProblem) {
        vote = VoteState(confirmed = before, problem = problem, waiting = problem.retryAfterMs > 0,
            requested = vote.requested.takeIf { before == null || before.direction == VoteDirection.Unknown })
        if (problem.retryAfterMs > 0) {
            val token = generation
            cooldown = session.scope.launch {
                retryCountdown(problem.retryAfterMs) { remaining ->
                    synchronized(session) {
                        if (token == generation) vote = vote.copy(waiting = remaining > 0,
                            problem = vote.problem?.copy(retryAfterMs = remaining))
                    }
                }
            }
        }
    }
}
