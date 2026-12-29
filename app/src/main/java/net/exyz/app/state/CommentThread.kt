package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import java.io.IOException
import org.json.JSONException
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.model.Comment
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection

internal const val COMMENT_LIMIT = 10_000

internal data class CommentEdit(val id: Long, val reply: String, val unconfirmedBody: String? = null)

internal data class CommentState(
    val postId: Long = 0,
    val comments: List<Comment> = emptyList(),
    val page: Int = 0,
    val loading: Boolean = false,
    val error: Int? = null,
    val listWaitMs: Long = 0,
    val failedReset: Boolean = true,
    val hasMore: Boolean = false,
    val draft: String = "",
    val edit: CommentEdit? = null,
    val editSaved: Boolean = false,
    val pendingEdits: Set<Long> = emptySet(),
    val blockedHides: Set<Long> = emptySet(),
    val sending: Boolean = false,
    val sendLimited: Boolean = false,
    val sendRetryAfterMs: Long = 0,
    val sendError: Int? = null,
    val sentId: Long? = null,
    val viewerId: Long? = null,
    val viewerProblem: VoteProblem? = null,
    val votes: Map<Long, VoteState> = emptyMap(),
    val hideId: Long? = null,
    val hidePending: Boolean = false,
    val hideUncertain: Boolean = false,
    val hideWaitMs: Long = 0,
    val hideError: Int? = null,
    val hideSignIn: Boolean = false,
) {
    // Site limits count Unicode characters in the submitted body, not UTF-16 code units.
    val characterCount: Int get() = draft.trim().run { codePointCount(0, length) }
    val editingId: Long? get() = edit?.id
    val canSend: Boolean get() = postId > 0 && !loading && !sending && !sendLimited &&
        characterCount in 1..COMMENT_LIMIT && (edit == null ||
            (edit.id !in pendingEdits && edit.id !in blockedHides && edit.id != hideId &&
                comments.any { it.id == edit.id && it.canEditOrHide(viewerId) }))
}

internal class CommentThread(
    private val scope: CoroutineScope,
    private val gateway: CommentGateway,
    private val credentials: () -> Credentials,
    private val safeOnly: () -> Boolean,
    private val session: () -> Long,
    private val siteSession: SiteSession? = null,
) {
    private val current = MutableStateFlow(CommentState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private var sendJob: Job? = null
    private var listCooldown: Job? = null
    private var sendCooldown: Job? = null
    private var sendDeadlineMs = 0L
    private var hideJob: Job? = null
    private var hideCooldown: Job? = null
    private val avatars = mutableMapOf<Long, String?>()
    private var avatarJob: Job? = null
    private var generation = 0L
    private var ownerEpoch = session()
    private var votes: CommentVotes? = null

    @Synchronized
    fun updateViewer() {
        val viewer = siteSession?.viewer?.value ?: return
        if (ownerEpoch == session()) current.update { it.copy(viewerId = viewer.id, viewerProblem = viewer.problem) }
    }

    fun retryVerification() {
        if (ownerEpoch == session()) siteSession?.verifyViewer()
    }

    private fun resolveAvatars() {
        if (!gateway.supportsAvatars) return
        if (avatarJob?.isActive == true) return
        val requestGeneration = generation
        val requestSession = session()
        avatarJob = scope.launch {
            while (requestGeneration == generation && requestSession == session()) {
                val missing = current.value.comments.asSequence().filterNot { it.hidden }
                    .map { it.authorId }.filter { it > 0 && it !in avatars }.take(100).toSet()
                if (missing.isEmpty()) break
                try {
                    val loaded = gateway.avatars(missing, safeOnly())
                    if (requestGeneration != generation || requestSession != session()) return@launch
                    avatars.putAll(loaded)
                } catch (_: IOException) {
                    break
                } catch (_: JSONException) {
                    break
                }
                if (requestGeneration != generation || requestSession != session()) return@launch
                current.update { it.copy(comments = withAvatars(it.comments)) }
            }
        }
    }

    private fun withAvatars(comments: List<Comment>) = comments.map { comment ->
        val url = avatars[comment.authorId]
        if (url == null || url == comment.avatarUrl) comment else comment.copy(avatarUrl = url)
    }

    fun reset() {
        generation++
        request?.cancel()
        request = null
        sendJob?.cancel()
        sendJob = null
        listCooldown?.cancel()
        listCooldown = null
        sendCooldown?.cancel()
        sendCooldown = null
        sendDeadlineMs = 0L
        hideJob?.cancel()
        hideJob = null
        hideCooldown?.cancel()
        hideCooldown = null
        avatarJob?.cancel()
        avatarJob = null
        avatars.clear()
        siteSession?.detachCommentVotes(current.value.postId, this)
        votes = null
        current.value = CommentState()
    }

    fun reauthenticate() {
        val before = current.value
        if (before.postId > 0) {
            val waitMs = (sendDeadlineMs - System.nanoTime() / 1_000_000).coerceAtLeast(0)
            open(before.postId)
            val edit = if (before.sending) before.edit?.copy(unconfirmedBody = before.draft.trim()) else before.edit
            current.update { it.copy(draft = before.draft, edit = edit, sendError = before.sendError.takeIf { waitMs > 0 }) }
            if (waitMs > 0) startSendCooldown(waitMs, generation, ownerEpoch)
        }
    }

    fun open(postId: Long) {
        val epoch = session()
        if (current.value.postId == postId && ownerEpoch == epoch) return
        reset()
        ownerEpoch = epoch
        synchronized(siteSession ?: this) {
            votes = siteSession?.attachCommentVotes(postId, this)
            current.value = CommentState(postId, viewerId = siteSession?.viewerId,
                pendingEdits = votes?.pendingEdits().orEmpty(), blockedHides = votes?.blockedHides().orEmpty())
        }
        siteSession?.verifyViewer()
        updateViewer()
        load(reset = true)
    }

    fun updateDraft(text: String) {
        val before = current.value
        if (before.postId <= 0 || before.sending || ownerEpoch != session() || !credentials().isSignedIn) return
        current.value = before.copy(draft = text.normalizeComment(), sentId = null, editSaved = false)
    }

    fun edit(id: Long): Unit = synchronized(siteSession ?: this) {
        val before = current.value
        if (before.edit != null || before.sending || ownerEpoch != session() || !credentials().isSignedIn ||
            !gateway.supportsEditing || id <= 0 || id in before.pendingEdits || id in before.blockedHides || before.hideId == id) return
        val row = before.comments.firstOrNull { it.id == id && it.canEditOrHide(siteSession?.viewerId) } ?: return
        current.value = before.copy(
            edit = CommentEdit(id, before.draft), draft = row.body.normalizeComment(),
            sentId = null, editSaved = false, sendError = before.sendError.takeIf { before.sendLimited },
        )
    }

    fun cancelEdit(): Unit = synchronized(siteSession ?: this) {
        val before = current.value
        val edit = before.edit ?: return
        if (before.sending || ownerEpoch != session()) return
        current.value = before.copy(edit = null, draft = edit.reply, sendError = before.sendError.takeIf { before.sendLimited })
    }

    fun quote(commentId: Long) {
        val before = current.value
        val comment = before.comments.firstOrNull { it.id == commentId } ?: return
        if (!comment.canQuote || before.edit != null || before.sending || ownerEpoch != session() || !credentials().isSignedIn) return
        current.value = before.copy(sentId = null, editSaved = false, draft = buildString {
            append("[quote]\"${comment.author}\":/users/${comment.authorId} said:\n")
            appendExcerpt(comment.body.normalizeComment())
            append("\n[/quote]\n\n")
            append(before.draft)
        })
    }

    private fun waitForList(wait: Long, reset: Boolean) {
        val version = generation
        val epoch = session()
        current.update { it.copy(loading = false, error = R.string.limited, listWaitMs = wait, failedReset = reset) }
        listCooldown?.cancel()
        listCooldown = scope.launch {
            retryCountdown(wait) { remaining ->
                if (version == generation && epoch == session()) current.update { it.copy(listWaitMs = remaining) }
            }
        }
    }

    fun load(reset: Boolean) {
        val before = current.value
        if (ownerEpoch != session() || before.postId <= 0 || before.loading || before.listWaitMs > 0 ||
            (before.sending && before.edit == null) || (!reset && !before.hasMore)) return
        val postId = before.postId
        val requestGeneration = generation
        val requestSession = session()
        val page = if (reset) 1 else before.page + 1
        val wait = synchronized(siteSession ?: this) { votes?.listWaitMs() ?: 0L }
        if (wait > 0) return waitForList(wait, reset)
        val versions = synchronized(siteSession ?: this) { votes?.snapshot() }
        current.value = before.copy(loading = true, error = null)
        request?.cancel()
        request = scope.launch {
            try {
                if (requestGeneration != generation || requestSession != session()) throw CancellationException()
                val batch = gateway.list(postId, page, credentials())
                if (requestGeneration != generation || requestSession != session()) return@launch
                synchronized(siteSession ?: this@CommentThread) {
                    if (requestGeneration != generation || requestSession != session()) return@launch
                    val now = current.value
                    val states = if (reset) mutableMapOf() else now.votes.toMutableMap()
                    val rows = batch.map { row ->
                        val merged = versions?.let { votes?.merge(row, it) }
                        val state = merged?.second ?: VoteState(confirmed = Vote(row.score, row.vote))
                        states[row.id] = state
                        (merged?.first ?: row).withVote(state)
                    }
                    val merged = if (reset) rows.toMutableList().apply {
                        now.comments.forEachIndexed { index, old ->
                            if ((old.hidden || old.id == now.hideId) && none { it.id == old.id }) {
                                add(index.coerceAtMost(size), old)
                                now.votes[old.id]?.let { states[old.id] = it }
                            }
                        }
                    } else {
                        val incoming = rows.associateBy { it.id }
                        val existing = now.comments.map { incoming[it.id] ?: it }
                        val seen = now.comments.mapTo(mutableSetOf()) { it.id }
                        existing + rows.filter { seen.add(it.id) }
                    }
                    current.update { state ->
                        val loaded = state.copy(comments = withAvatars(merged), votes = states, page = page,
                            hasMore = batch.size == 10, loading = false, error = null)
                        if (state.hideId != null && !state.hidePending && merged.none {
                                it.id == state.hideId && it.canEditOrHide(state.viewerId)
                            }) loaded.copy(hideId = null, hideError = null) else loaded
                    }
                }
                resolveAvatars()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestGeneration == generation && requestSession == session()) {
                    val wait = (e as? BridgeException.Limited)?.waitMs ?: 0L
                    current.update {
                        if (e is BridgeException.Denied) it.copy(comments = emptyList(), votes = emptyMap(), page = 0,
                            loading = false, hasMore = false, error = userMessage(e), listWaitMs = wait, failedReset = true,
                            hideId = null, hideError = null)
                        else it.copy(loading = false, error = userMessage(e), listWaitMs = wait, failedReset = reset)
                    }
                    if (wait > 0) {
                        synchronized(siteSession ?: this@CommentThread) { votes?.waitForList(wait) }
                        waitForList(wait, reset)
                    }
                }
            }
        }
    }

    fun requestHide(id: Long) = synchronized(siteSession ?: this) {
        val before = current.value
        val row = before.comments.firstOrNull { it.id == id } ?: return@synchronized
        if (id <= 0 || !gateway.supportsHiding || !credentials().isSignedIn || ownerEpoch != session() ||
            before.hideId != null || before.hidePending || before.editingId == id || votes?.isEditing(id) == true ||
            !row.canEditOrHide(before.viewerId)) return@synchronized
        val status = votes?.hideStatus(id) ?: CommentVotes.HideStatus()
        if (status.pending) return@synchronized
        val wait = status.remainingMs()
        current.value = before.copy(hideId = id, hideUncertain = status.uncertain, hideWaitMs = wait,
            hideError = if (status.uncertain) R.string.comment_hide_unconfirmed else null, hideSignIn = false)
        if (wait > 0) scheduleHideCooldown(id, wait)
    }

    fun cancelHide() = synchronized(siteSession ?: this) {
        if (!current.value.hidePending) current.update { it.copy(hideId = null, hideError = null, hideUncertain = false, hideWaitMs = 0, hideSignIn = false) }
    }

    fun confirmHide() = synchronized(siteSession ?: this) {
        val before = current.value
        val id = before.hideId ?: return@synchronized
        val row = before.comments.firstOrNull { it.id == id } ?: return@synchronized
        val auth = credentials()
        val status = votes?.hideStatus(id) ?: CommentVotes.HideStatus()
        if (before.hidePending || before.hideWaitMs > 0 || status.pending ||
            before.editingId == id || votes?.isEditing(id) == true ||
            !auth.isSignedIn || ownerEpoch != session() || !row.canEditOrHide(before.viewerId)) return@synchronized
        val remaining = status.remainingMs()
        if (remaining > 0) {
            current.value = before.copy(hideWaitMs = remaining)
            scheduleHideCooldown(id, remaining)
            return@synchronized
        }
        val epoch = ownerEpoch
        val version = generation
        val uncertain = before.hideUncertain || status.uncertain
        val currentRequest = { version == generation && epoch == session() }
        votes?.setHideStatus(id, status.copy(owner = this))
        current.value = before.copy(hidePending = true, hideError = null, hideSignIn = false)
        hideJob = scope.launch {
            try {
                val result = if (uncertain) gateway.detail(id, before.postId, auth, currentRequest)
                    else gateway.hide(id, before.postId, auth, currentRequest)
                synchronized(siteSession ?: this@CommentThread) {
                    if (!currentRequest()) return@launch
                    votes?.setHideStatus(id, CommentVotes.HideStatus())
                    if (result.hidden) {
                        if (votes != null) votes?.publishHidden(result) else current.update { state ->
                            state.copy(comments = state.comments.map { if (it.id == id) result.copy(body = "", avatarUrl = it.avatarUrl) else it })
                        }
                        current.update { it.copy(hideId = null, hidePending = false, hideUncertain = false, hideError = null) }
                    } else {
                        votes?.publishDetail(result)
                        current.update {
                            val eligible = result.canEditOrHide(it.viewerId)
                            it.copy(hideId = it.hideId.takeIf { eligible }, hidePending = false, hideUncertain = false,
                                hideError = R.string.comment_hide_not_hidden.takeIf { eligible })
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                synchronized(siteSession ?: this@CommentThread) {
                    if (!currentRequest()) return@launch
                    val unknown = uncertain || error is BridgeException.Network || error is BridgeException.Decode ||
                        (error is BridgeException.Limited && error.httpStatus == 503) ||
                        error is SerializationException || (error is IOException && error !is BridgeException)
                    val wait = (error as? BridgeException.Limited)?.waitMs ?: 0L
                    val now = System.nanoTime() / 1_000_000
                    val until = when {
                        wait == 0L -> 0L
                        now > Long.MAX_VALUE - wait -> Long.MAX_VALUE
                        else -> now + wait
                    }
                    votes?.setHideStatus(id, CommentVotes.HideStatus(uncertain = unknown, until = until))
                    current.update { it.copy(hidePending = false, hideUncertain = unknown, hideWaitMs = wait,
                        hideError = when {
                            unknown -> R.string.comment_hide_unconfirmed
                            error is BridgeException.BadRequest -> R.string.comment_hide_rejected
                            error is BridgeException.Denied -> R.string.comment_hide_denied
                            else -> userMessage(error)
                        },
                        hideSignIn = error is BridgeException.Auth) }
                    if (wait > 0) scheduleHideCooldown(id, wait)
                }
            }
        }
    }

    private fun scheduleHideCooldown(id: Long, wait: Long) {
        val version = generation
        val epoch = ownerEpoch
        hideCooldown?.cancel()
        hideCooldown = scope.launch {
            retryCountdown(wait) { remaining ->
                if (version == generation && epoch == session() && current.value.hideId == id) {
                    current.update { it.copy(hideWaitMs = remaining) }
                }
            }
        }
    }

    fun vote(id: Long, button: VoteDirection) = submitVote(id, button)

    fun retryVote(id: Long) = submitVote(id, null)

    private fun submitVote(id: Long, button: VoteDirection?) {
        if (ownerEpoch != session()) return
        val row = current.value.comments.firstOrNull { it.id == id } ?: return
        votes?.submit(row, button, gateway)
    }

    fun applyEditing(ids: Set<Long>) {
        if (ownerEpoch == session()) current.update { it.copy(pendingEdits = ids) }
    }

    fun applyHides(ids: Set<Long>) {
        if (ownerEpoch == session()) current.update { it.copy(blockedHides = ids) }
    }

    fun applyVote(id: Long, vote: VoteState, detail: Comment?) {
        if (ownerEpoch != session()) return
        current.update { state ->
            if (id !in state.votes) return@update state
            val previous = state.votes[id]
            val rows = if (detail == null && previous?.confirmed == vote.confirmed) state.comments else state.comments.map {
                if (it.id != id) it else if (it.hidden && detail?.hidden == false) it.withVote(vote)
                else detail?.copy(avatarUrl = it.avatarUrl)?.withVote(vote) ?: it.withVote(vote)
            }
            val updated = state.copy(comments = rows, votes = state.votes + (id to vote))
            if (state.hideId == id && detail != null && !detail.canEditOrHide(state.viewerId)) {
                updated.copy(hideId = null, hideUncertain = false, hideError = null)
            } else updated
        }
    }

    private fun Comment.withVote(state: VoteState): Comment {
        val confirmed = state.confirmed ?: return this
        return if (score == confirmed.score && vote == confirmed.direction) this
            else copy(score = confirmed.score, vote = confirmed.direction)
    }

    private fun startSendCooldown(waitMs: Long, requestGeneration: Long, requestSession: Long) {
        val now = System.nanoTime() / 1_000_000
        sendDeadlineMs = now + waitMs.coerceAtMost(Long.MAX_VALUE - now)
        current.update { it.copy(sendLimited = true, sendRetryAfterMs = waitMs) }
        sendCooldown = scope.launch {
            retryCountdown(waitMs) { remaining ->
                synchronized(siteSession ?: this@CommentThread) {
                    if (requestGeneration == generation && requestSession == session()) {
                        if (remaining == 0L) sendDeadlineMs = 0
                        current.update { it.copy(sendLimited = remaining > 0, sendRetryAfterMs = remaining,
                            sendError = if (remaining == 0L) null else it.sendError) }
                    }
                }
            }
        }
    }

    fun send(): Unit = synchronized(siteSession ?: this) {
        val before = current.value
        val requestSession = ownerEpoch
        val auth = credentials()
        if (!before.canSend || !auth.isSignedIn || requestSession != session()) return
        val postId = before.postId
        val requestGeneration = generation
        val edit = before.edit
        val shared = votes
        if (edit != null && (siteSession?.viewerId != before.viewerId || shared?.beginEdit(edit.id, this) != true)) return
        current.update { it.copy(sending = true, sendError = null, editSaved = false) }
        sendJob?.cancel()
        sendJob = scope.launch {
            var ownsEdit = edit != null
            fun releaseEditLocked() {
                if (!ownsEdit) return
                ownsEdit = false
                shared?.finishEdit(edit!!.id, this@CommentThread)
            }
            try {
                if (requestGeneration != generation || requestSession != session()) throw CancellationException()
                if (edit != null) {
                    val isCurrent = { requestGeneration == generation && requestSession == session() }
                    val body = before.draft.trim()
                    val expected = edit.unconfirmedBody ?: body
                    if (edit.unconfirmedBody == null) {
                        try {
                            gateway.update(edit.id, body, auth, isCurrent)
                        } catch (error: BridgeException) {
                            if (error !is BridgeException.Network && error !is BridgeException.Decode) throw error
                        }
                    }
                    synchronized(siteSession ?: this@CommentThread) {
                        if (!isCurrent()) return@launch
                        current.update { it.copy(edit = edit.copy(unconfirmedBody = expected)) }
                    }
                    val saved = gateway.detail(edit.id, postId, auth, isCurrent)
                    synchronized(siteSession ?: this@CommentThread) {
                        if (!isCurrent()) return@launch
                        shared?.publishDetail(saved)
                        if (!saved.isOwnedBy(before.viewerId) || saved.hidden) throw BridgeException.Decode("Unconfirmed comment edit")
                        val matches = saved.body == expected
                        releaseEditLocked()
                        current.update {
                            when {
                                matches && body == expected -> it.copy(edit = null, draft = edit.reply, sending = false, editSaved = true)
                                else -> it.copy(edit = edit.copy(unconfirmedBody = null), sending = false,
                                    sendError = if (matches) null else R.string.comment_edit_unconfirmed)
                            }
                        }
                    }
                    return@launch
                }
                val posted = gateway.send(postId, before.draft.trim(), auth)
                if (requestGeneration != generation || requestSession != session()) return@launch
                current.update {
                    if (it.postId != postId) it
                    else it.copy(
                        comments = withAvatars(listOf(posted) + it.comments),
                        votes = it.votes + (posted.id to VoteState(confirmed = Vote(posted.score, posted.vote))),
                        sentId = posted.id,
                        draft = "",
                        sendError = null,
                        error = null,
                        sending = false,
                        hasMore = it.hasMore || it.page == 0,
                    )
                }
                resolveAvatars()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(siteSession ?: this@CommentThread) {
                    if (requestGeneration != generation || requestSession != session()) return@launch
                    val message = when (e) {
                        is BridgeException.BadRequest -> if (edit == null) R.string.comment_rejected else R.string.comment_edit_rejected
                        is BridgeException.Network, is BridgeException.Decode, is SerializationException ->
                            if (edit == null) R.string.comment_unconfirmed else R.string.comment_edit_unconfirmed
                        is BridgeException.Denied -> if (edit == null) R.string.denied else R.string.comment_edit_denied
                        else -> userMessage(e)
                    }
                    val waitMs = (e as? BridgeException.Limited)?.waitMs ?: 0L
                    releaseEditLocked()
                    current.update {
                        val uncertain = edit != null && e is BridgeException.Limited && e.httpStatus == 503
                        it.copy(sending = false, sendError = message,
                            edit = if (uncertain) it.edit?.copy(unconfirmedBody = it.edit.unconfirmedBody ?: before.draft.trim()) else it.edit)
                    }
                    if (waitMs > 0) startSendCooldown(waitMs, requestGeneration, requestSession)
                }
            } finally {
                if (ownsEdit) synchronized(siteSession ?: this@CommentThread) { releaseEditLocked() }
            }
        }
    }
}

private fun String.normalizeComment(): String {
    if ('\r' !in this) return this
    return buildString(length) {
        var index = 0
        while (index < this@normalizeComment.length) {
            val ch = this@normalizeComment[index++]
            if (ch == '\r') {
                if (index < this@normalizeComment.length && this@normalizeComment[index] == '\n') index++
                append('\n')
            } else {
                append(ch)
            }
        }
    }
}

private val quoteTag = Regex("""\[quote\]|\[/quote\]\n*""", RegexOption.IGNORE_CASE)

// Skip balanced blocks and their trailing line breaks in one pass, even for deeply nested quotes.
private fun StringBuilder.appendExcerpt(body: String) {
    var depth = 0
    var start = 0
    for (tag in quoteTag.findAll(body)) {
        if (body[tag.range.first + 1] != '/') {
            if (depth++ == 0) {
                append(body, start, tag.range.first)
                start = tag.range.first
            }
        } else if (depth > 0 && --depth == 0) {
            start = tag.range.last + 1
        }
    }
    append(body, start, body.length)
}
