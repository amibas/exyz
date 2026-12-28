package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

internal const val COMMENT_LIMIT = 10_000

internal data class CommentState(
    val postId: Long = 0,
    val comments: List<Comment> = emptyList(),
    val page: Int = 0,
    val loading: Boolean = false,
    val error: Int? = null,
    val hasMore: Boolean = false,
    val draft: String = "",
    val sending: Boolean = false,
    val sendLimited: Boolean = false,
    val sendError: Int? = null,
    val sentId: Long? = null,
) {
    // Site limits count Unicode characters in the submitted body, not UTF-16 code units.
    val characterCount: Int get() = draft.trim().run { codePointCount(0, length) }
    val canSend: Boolean get() = postId > 0 && !loading && !sending && !sendLimited && characterCount in 1..COMMENT_LIMIT
}

internal class CommentThread(
    private val scope: CoroutineScope,
    private val gateway: CommentGateway,
    private val credentials: () -> Credentials,
    private val safeOnly: () -> Boolean,
    private val session: () -> Long,
) {
    private val current = MutableStateFlow(CommentState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private var sendCooldown: Job? = null
    private val avatars = mutableMapOf<Long, String?>()
    private var avatarJob: Job? = null
    private var generation = 0L
    private var ownerEpoch = session()

    private fun resolveAvatars() {
        if (!gateway.supportsAvatars) return
        if (avatarJob?.isActive == true) return
        val requestGeneration = generation
        val requestSession = session()
        avatarJob = scope.launch {
            while (requestGeneration == generation && requestSession == session()) {
                val missing = current.value.comments.asSequence().filterNot { it.hidden }
                    .map { it.authorId }.filterNot { avatars.containsKey(it) }.take(100).toSet()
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
        sendCooldown?.cancel()
        sendCooldown = null
        avatarJob?.cancel()
        avatarJob = null
        avatars.clear()
        current.value = CommentState()
    }

    fun open(postId: Long) {
        val epoch = session()
        if (current.value.postId == postId && ownerEpoch == epoch) return
        reset()
        ownerEpoch = epoch
        current.value = CommentState(postId)
        load(reset = true)
    }

    fun updateDraft(text: String) {
        val before = current.value
        if (before.postId <= 0 || before.sending || ownerEpoch != session() || !credentials().isSignedIn) return
        current.value = before.copy(draft = text.normalizeComment(), sentId = null)
    }

    fun quote(commentId: Long) {
        val before = current.value
        val comment = before.comments.firstOrNull { it.id == commentId } ?: return
        if (!comment.canQuote || before.sending || ownerEpoch != session() || !credentials().isSignedIn) return
        current.value = before.copy(sentId = null, draft = buildString {
            append("[quote]\"${comment.author}\":/users/${comment.authorId} said:\n")
            appendExcerpt(comment.body.normalizeComment())
            append("\n[/quote]\n\n")
            append(before.draft)
        })
    }

    fun load(reset: Boolean) {
        val before = current.value
        if (ownerEpoch != session() || before.postId <= 0 || before.loading || before.sending || (!reset && !before.hasMore)) return
        val postId = before.postId
        val requestGeneration = generation
        val requestSession = session()
        val page = if (reset) 1 else before.page + 1
        current.value = before.copy(loading = true, error = null)
        request?.cancel()
        request = scope.launch {
            try {
                if (requestGeneration != generation || requestSession != session()) throw CancellationException()
                val batch = gateway.list(postId, page, credentials())
                if (requestGeneration != generation || requestSession != session()) return@launch
                val merged = if (reset) batch else (before.comments + batch).distinctBy { it.id }
                current.update {
                    if (it.postId != postId) it
                    else it.copy(
                        comments = withAvatars(merged),
                        page = page,
                        hasMore = batch.size == 10,
                        loading = false,
                        error = null,
                    )
                }
                resolveAvatars()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestGeneration == generation && requestSession == session()) {
                    current.update { it.copy(loading = false, error = userMessage(e)) }
                }
            }
        }
    }

    fun send() {
        val before = current.value
        val requestSession = ownerEpoch
        val auth = credentials()
        if (!before.canSend || !auth.isSignedIn || requestSession != session()) return
        val postId = before.postId
        val requestGeneration = generation
        current.value = before.copy(sending = true, sendError = null)
        request?.cancel()
        request = scope.launch {
            try {
                if (requestGeneration != generation || requestSession != session()) throw CancellationException()
                val posted = gateway.send(postId, before.draft.trim(), auth)
                if (requestGeneration != generation || requestSession != session()) return@launch
                current.update {
                    if (it.postId != postId) it
                    else it.copy(
                        comments = withAvatars(listOf(posted) + it.comments),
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
                if (requestGeneration == generation && requestSession == session()) {
                    val message = when (e) {
                        is BridgeException.BadRequest -> R.string.comment_rejected
                        is BridgeException.Network, is BridgeException.Decode, is SerializationException ->
                            R.string.comment_unconfirmed
                        else -> userMessage(e)
                    }
                    val waitMs = (e as? BridgeException.Limited)?.retryAfterMs
                        ?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0L
                    current.update { it.copy(sending = false, sendError = message, sendLimited = waitMs > 0) }
                    if (waitMs > 0) sendCooldown = scope.launch {
                        delay(waitMs)
                        if (requestGeneration == generation && requestSession == session()) {
                            current.update { it.copy(sendLimited = false, sendError = null) }
                        }
                    }
                }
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
