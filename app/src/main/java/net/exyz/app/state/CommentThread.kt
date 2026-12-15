package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import org.json.JSONException
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.model.Comment

internal data class CommentState(
    val postId: Long = 0,
    val comments: List<Comment> = emptyList(),
    val page: Int = 0,
    val loading: Boolean = false,
    val error: Int? = null,
    val hasMore: Boolean = false,
    val sending: Boolean = false,
    val sendError: Int? = null,
    val sentId: Long? = null,
)

internal class CommentThread(
    private val scope: CoroutineScope,
    private val credentials: () -> Credentials,
    private val safeOnly: () -> Boolean,
) {
    private val current = MutableStateFlow(CommentState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private val avatars = mutableMapOf<Long, String?>()
    private var avatarJob: Job? = null

    private fun resolveAvatars() {
        if (avatarJob?.isActive == true) return
        avatarJob = scope.launch {
            while (true) {
                val missing = current.value.comments.asSequence().filterNot { it.hidden }
                    .map { it.authorId }.filterNot { avatars.containsKey(it) }.take(100).toSet()
                if (missing.isEmpty()) break
                try {
                    avatars.putAll(CommentGateway.avatars(missing, safeOnly()))
                } catch (_: IOException) {
                    break
                } catch (_: JSONException) {
                    break
                }
                current.update { it.copy(comments = withAvatars(it.comments)) }
            }
        }
    }

    private fun withAvatars(comments: List<Comment>) = comments.map { comment ->
        val url = avatars[comment.authorId]
        if (url == null || url == comment.avatarUrl) comment else comment.copy(avatarUrl = url)
    }

    fun reset() {
        request?.cancel()
        avatarJob?.cancel()
        avatars.clear()
        current.value = CommentState()
    }

    fun open(postId: Long) {
        if (current.value.postId == postId) return
        reset()
        current.value = CommentState(postId)
        load(reset = true)
    }

    fun load(reset: Boolean) {
        val before = current.value
        if (before.loading || before.sending || (!reset && !before.hasMore)) return
        val page = if (reset) 1 else before.page + 1
        current.value = before.copy(loading = true, error = null)
        request = scope.launch {
            try {
                val batch = CommentGateway.list(before.postId, page, credentials())
                val merged = if (reset) batch else (before.comments + batch).distinctBy { it.id }
                current.value = before.copy(comments = withAvatars(merged), page = page, hasMore = batch.size == 10, error = null)
                resolveAvatars()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.update { it.copy(loading = false, error = userMessage(e)) }
            }
        }
    }

    fun send(body: String) {
        val before = current.value
        val auth = credentials()
        if (before.loading || before.sending || body.isBlank() || !auth.isSignedIn) return
        current.value = before.copy(sending = true, sendError = null)
        request = scope.launch {
            try {
                val posted = CommentGateway.send(before.postId, body.trim(), auth)
                current.value = before.copy(
                    comments = withAvatars(listOf(posted) + before.comments),
                    sentId = posted.id, sendError = null, error = null,
                    hasMore = before.hasMore || before.page == 0,
                )
                resolveAvatars()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e.message == "bad_request") R.string.comment_rejected else userMessage(e)
                current.update { it.copy(sending = false, sendError = message) }
            }
        }
    }
}
