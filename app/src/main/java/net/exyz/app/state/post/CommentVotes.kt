package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.exyz.app.data.CommentGateway
import net.exyz.app.model.Comment
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection

/** One set of vote transitions for all open discussions of this Post. Guarded by SiteSession. */
internal class CommentVotes(private val session: SiteSession, private val postId: Long) {
    private val threads = mutableSetOf<CommentThread>()
    private val jobs = mutableMapOf<Long, Job>()
    private val changes = mutableMapOf<Long, VoteState>()
    private val details = mutableMapOf<Long, Comment>()
    private val editing = mutableMapOf<Long, CommentThread>()
    private val hides = mutableMapOf<Long, HideStatus>()
    private var epoch = session.epoch.get()
    private var listDeadline = 0L

    fun waitForList(waitMs: Long) {
        val now = System.nanoTime() / 1_000_000
        listDeadline = maxOf(listDeadline, now + waitMs.coerceAtMost(Long.MAX_VALUE - now))
    }

    fun listWaitMs(): Long = (listDeadline - System.nanoTime() / 1_000_000).coerceAtLeast(0)

    fun attach(thread: CommentThread) { threads.add(thread) }

    fun detach(thread: CommentThread): Boolean {
        threads.remove(thread)
        // A denial or warning may have dismissed the dialog while its request was running.
        hides.replaceAll { _, status -> if (status.owner === thread) status.interrupted() else status }
        if (editing.values.removeAll { it === thread }) notifyEditing()
        if (threads.isNotEmpty()) return false
        // A retained deadline must not keep a cancelled write or readback pending.
        changes.replaceAll { id, state ->
            if (!state.pending && !state.checking) state else {
                jobs.remove(id)?.cancel()
                VoteState(confirmed = state.confirmed?.copy(direction = VoteDirection.Unknown), requested = state.requested)
            }
        }
        if (listWaitMs() > 0 || changes.values.any { it.waiting } ||
            hides.values.any { it.pending || it.uncertain || it.remainingMs() > 0 }) return false
        reset()
        return true
    }

    fun closeThreads() {
        threads.toList().forEach { it.reset() }
    }

    fun reauthenticate() {
        epoch = session.epoch.get()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        details.clear()
        editing.clear()
        hides.replaceAll { _, status -> if (status.pending) status.interrupted() else status }
        val waiting = changes.filterValues { it.waiting && it.problem != null }
        changes.clear()
        waiting.forEach { (id, state) ->
            val unknown = Vote(state.confirmed?.score ?: 0, VoteDirection.Unknown)
            fail(id, unknown, state.problem!!, state.requested)
        }
    }

    fun reset() {
        threads.clear()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        changes.clear()
        details.clear()
        editing.clear()
        hides.clear()
    }

    data class Snapshot(val votes: Map<Long, VoteState>, val details: Map<Long, Comment>)
    fun snapshot() = Snapshot(changes.toMap(), details.toMap())

    data class HideStatus(val owner: CommentThread? = null, val uncertain: Boolean = false, val until: Long = 0) {
        val pending get() = owner != null
        fun interrupted() = copy(owner = null, uncertain = true)
        fun remainingMs(): Long = if (until == 0L) 0L else (until - System.nanoTime() / 1_000_000).coerceAtLeast(0)
    }
    fun hideStatus(id: Long) = hides[id] ?: HideStatus()
    fun setHideStatus(id: Long, status: HideStatus) {
        if (status == HideStatus()) hides.remove(id) else hides[id] = status
        val blocked = blockedHides()
        threads.forEach { it.applyHides(blocked) }
    }
    fun blockedHides(): Set<Long> = hides.filterValues { it.pending || it.uncertain }.keys.toSet()

    fun publishHidden(row: Comment) {
        val state = changes[row.id] ?: VoteState(confirmed = Vote(row.score, row.vote))
        publish(row.id, state, row.copy(body = ""))
    }

    // A list request that overlapped a write cannot supersede its result or cooldown.
    fun merge(row: Comment, start: Snapshot): Pair<Comment, VoteState> {
        val id = row.id
        val prior = changes[id]
        val detail = details[id]
        val visible = when {
            detail?.hidden == true -> detail
            row.hidden -> row
            detail != null && detail !== start.details[id] -> detail
            else -> row
        }
        val vote = if (prior != null && (prior !== start.votes[id] || prior.pending || prior.checking || prior.waiting)) prior
            else VoteState(confirmed = Vote(row.score, row.vote),
                requested = prior?.requested?.takeIf { row.vote == VoteDirection.Unknown },
                problem = prior?.requested?.let { reconciledVoteProblem(null, it, row.vote) })
        if (prior != null || visible.hidden || visible.warningType != null) publish(id, vote, visible)
        return visible to vote
    }

    fun isEditing(id: Long) = id in editing

    fun pendingEdits(): Set<Long> = editing.keys.toSet()

    private fun notifyEditing() {
        val ids = pendingEdits()
        threads.forEach { it.applyEditing(ids) }
    }

    fun beginEdit(id: Long, thread: CommentThread): Boolean {
        if (editing.putIfAbsent(id, thread) != null) return false
        notifyEditing()
        return true
    }

    fun finishEdit(id: Long, thread: CommentThread) {
        if (editing.remove(id, thread)) notifyEditing()
    }

    fun publishDetail(row: Comment) {
        publish(row.id, VoteState(confirmed = Vote(row.score, row.vote)), row)
    }

    private fun publish(id: Long, vote: VoteState, detail: Comment? = null) {
        changes[id] = vote
        val previous = details[id]
        val safeDetail = if (previous?.hidden == true && detail?.hidden == false) previous else detail
        if (safeDetail != null) details[id] = safeDetail
        threads.forEach { it.applyVote(id, vote, safeDetail) }
    }

    fun submit(row: Comment, button: VoteDirection?, gateway: CommentGateway): Unit = synchronized(session) {
        val id = row.id
        val auth = session.credentials.get()
        if (epoch != session.epoch.get() || !auth.isSignedIn || !gateway.supportsVoting || !row.canVote(session.viewerId)) return
        val state = changes[id] ?: VoteState(confirmed = Vote(row.score, row.vote))
        if (state.checking || state.pending || state.waiting) return
        val before = state.confirmed ?: return
        val next = if (button == null) {
            if (state.direction != VoteDirection.Unknown) return
            null
        } else {
            if (row.isSticky && button != state.direction) return
            before.tap(button) ?: return
        }
        val requested = next?.direction ?: state.requested
        publish(id, VoteState(confirmed = before, optimistic = next, checking = next == null, requested = requested))
        val requestEpoch = epoch
        jobs[id] = session.scope.launch {
            val isCurrent = { isActive && requestEpoch == session.epoch.get() && synchronized(session) { threads.isNotEmpty() } }
            var problem: VoteProblem? = null
            if (next != null) {
                val result = try {
                    gateway.vote(id, next.direction, auth, isCurrent)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    problem = voteProblem(error)
                    null
                }
                synchronized(session) {
                    if (!isCurrent()) return@launch
                    if (problem != null && (problem.retryAfterMs > 0 || !problem.reconcile)) {
                        fail(id, before, problem, requested.takeIf { problem.reconcile })
                        return@launch
                    }
                    if (result != null && result.direction == next.direction) {
                        publish(id, VoteState(confirmed = result))
                        return@launch
                    }
                    publish(id, VoteState(confirmed = before.copy(direction = VoteDirection.Unknown), checking = true,
                        problem = problem, requested = requested))
                }
            }
            try {
                val read = gateway.detail(id, postId, auth, isCurrent)
                synchronized(session) {
                    if (isCurrent()) {
                        publish(id, VoteState(confirmed = Vote(read.score, read.vote),
                            requested = requested.takeIf { read.vote == VoteDirection.Unknown },
                            problem = reconciledVoteProblem(problem, requested, read.vote)), read)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                synchronized(session) {
                    if (isCurrent()) fail(id, before.copy(direction = VoteDirection.Unknown), voteProblem(error), requested)
                }
            }
        }
    }

    private fun fail(id: Long, before: Vote, problem: VoteProblem, requested: VoteDirection? = null) {
        val vote = if (problem.reconcile) before.copy(direction = VoteDirection.Unknown) else before
        val state = VoteState(confirmed = vote, problem = problem, waiting = problem.retryAfterMs > 0, requested = requested)
        publish(id, state)
        if (state.waiting) jobs[id] = session.scope.launch {
            retryCountdown(problem.retryAfterMs) { remaining ->
                synchronized(session) {
                    val current = changes[id]
                    if (epoch == session.epoch.get() && current?.waiting == true) {
                        publish(id, current.copy(waiting = remaining > 0, problem = current.problem?.copy(retryAfterMs = remaining)))
                    }
                }
            }
        }
    }
}
