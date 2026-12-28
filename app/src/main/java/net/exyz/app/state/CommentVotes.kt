package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val epoch = session.epoch.get()

    fun attach(thread: CommentThread) { threads.add(thread) }

    fun detach(thread: CommentThread): Boolean {
        threads.remove(thread)
        if (editing.values.removeAll { it === thread }) notifyEditing()
        if (threads.isNotEmpty() || hides.values.any { it.pending || it.uncertain || it.remainingMs() > 0 }) return false
        reset()
        return true
    }

    fun closeThreads() {
        threads.toList().forEach { it.reset() }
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

    fun snapshot() = changes.toMap()

    data class HideStatus(val pending: Boolean = false, val uncertain: Boolean = false, val until: Long = 0) {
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
    fun merge(row: Comment, start: Map<Long, VoteState>): VoteState {
        val prior = changes[row.id]
        if (prior != null && (details[row.id]?.hidden == true || prior !== start[row.id] || prior.pending || prior.checking || prior.waiting)) return prior
        val fresh = VoteState(confirmed = Vote(row.score, row.vote))
        if (prior != null) publish(row.id, fresh, row)
        return fresh
    }

    fun latestDetail(id: Long): Comment? = details[id]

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
        if (detail != null) details[id] = detail
        threads.forEach { it.applyVote(id, vote, detail) }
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
        publish(id, VoteState(confirmed = before, optimistic = next, checking = next == null))
        jobs[id] = session.scope.launch {
            val isCurrent = { epoch == session.epoch.get() && synchronized(session) { threads.isNotEmpty() } }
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
                        fail(id, before, problem)
                        return@launch
                    }
                    if (result != null && result.direction == next.direction) {
                        publish(id, VoteState(confirmed = result))
                        return@launch
                    }
                    publish(id, VoteState(confirmed = before.copy(direction = VoteDirection.Unknown), checking = true, problem = problem))
                }
            }
            try {
                val read = gateway.detail(id, postId, auth, isCurrent)
                synchronized(session) {
                    if (isCurrent()) {
                        publish(id, VoteState(confirmed = Vote(read.score, read.vote), problem = problem), read)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                synchronized(session) {
                    if (isCurrent()) fail(id, before.copy(direction = VoteDirection.Unknown), voteProblem(error))
                }
            }
        }
    }

    private fun fail(id: Long, before: Vote, problem: VoteProblem) {
        val vote = if (problem.reconcile) before.copy(direction = VoteDirection.Unknown) else before
        val state = VoteState(confirmed = vote, problem = problem, waiting = problem.retryAfterMs > 0)
        publish(id, state)
        if (state.waiting) jobs[id] = session.scope.launch {
            delay(problem.retryAfterMs)
            synchronized(session) {
                if (epoch == session.epoch.get() && changes[id] === state) publish(id, state.copy(waiting = false))
            }
        }
    }
}
