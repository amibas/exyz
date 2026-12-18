package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import org.json.JSONException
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
    private val gateway: CommentGateway,
    private val credentials: () -> Credentials,
    private val safeOnly: () -> Boolean,
    private val session: () -> Long,
) {
    private val current = MutableStateFlow(CommentState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private val avatars = mutableMapOf<Long, String?>()
    private var avatarJob: Job? = null
    private var generation = 0L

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
        avatarJob?.cancel()
        avatarJob = null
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

    fun send(body: String) {
        val before = current.value
        val auth = credentials()
        if (before.loading || before.sending || body.isBlank() || !auth.isSignedIn) return
        val postId = before.postId
        val requestGeneration = generation
        val requestSession = session()
        current.value = before.copy(sending = true, sendError = null)
        request?.cancel()
        request = scope.launch {
            try {
                if (requestGeneration != generation || requestSession != session()) throw CancellationException()
                val posted = gateway.send(postId, body.trim(), auth)
                if (requestGeneration != generation || requestSession != session()) return@launch
                current.update {
                    if (it.postId != postId) it
                    else it.copy(
                        comments = withAvatars(listOf(posted) + it.comments),
                        sentId = posted.id,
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
                    val message = if (e.message == "bad_request") R.string.comment_rejected else userMessage(e)
                    current.update { it.copy(sending = false, sendError = message) }
                }
            }
        }
    }
}
