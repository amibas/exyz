package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeClient
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection

internal class CommentGateway(
    private val site: Site,
    private val nativeClient: NativeClient,
) {
    val supportsAvatars: Boolean get() = site.capabilities.avatars
    val supportsVoting: Boolean get() = site.capabilities.commentVoting
    val supportsEditing: Boolean get() = site.capabilities.commentEditing
    val supportsHiding: Boolean get() = site.capabilities.commentHiding

    suspend fun list(postId: Long, page: Int, auth: Credentials): List<Comment> =
        withContext(Dispatchers.IO) {
            val op = wireOperation("comments", wireFields(
                "post_id" to JsonPrimitive(postId),
                "page" to JsonPrimitive(page.coerceAtLeast(1)),
            ))
            BridgeJson.decodeFromJsonElement<List<WireCommentDto>>(
                nativeClient.request(site, op, auth.username, auth.key),
            ).map { it.toDomain(auth.isSignedIn) }
        }

    suspend fun send(postId: Long, body: String, auth: Credentials): Comment =
        withContext(Dispatchers.IO) {
            val op = wireOperation("create_comment", wireFields(
                "post_id" to JsonPrimitive(postId),
                "body" to JsonPrimitive(body),
            ))
            val posted = BridgeJson.decodeFromJsonElement<WireCommentDto>(
                nativeClient.request(site, op, auth.username, auth.key),
            )
            if (posted.id <= 0 || posted.postId != postId) throw BridgeException.Decode("Unconfirmed comment")
            posted.toDomain(auth.isSignedIn)
        }

    suspend fun update(id: Long, body: String, auth: Credentials, isCurrent: () -> Boolean) = withContext(Dispatchers.IO) {
        require(id > 0 && auth.isSignedIn && supportsEditing)
        val op = wireOperation("update_comment", wireFields(
            "id" to JsonPrimitive(id), "body" to JsonPrimitive(body),
        ))
        val result = nativeClient.request(site, op, auth.username, auth.key, isCurrent)
        if (result !is kotlinx.serialization.json.JsonObject || result.isNotEmpty()) {
            throw BridgeException.Decode("Unconfirmed comment update")
        }
    }

    suspend fun detail(id: Long, postId: Long, auth: Credentials, isCurrent: () -> Boolean): Comment = withContext(Dispatchers.IO) {
        require(id > 0 && auth.isSignedIn)
        val op = wireOperation("comment", wireFields("id" to JsonPrimitive(id)))
        val row = BridgeJson.decodeFromJsonElement<WireCommentDto>(
            nativeClient.request(site, op, auth.username, auth.key, isCurrent),
        )
        if (row.id != id || row.postId != postId) throw BridgeException.Decode("Unconfirmed comment")
        row.toDomain(true)
    }

    suspend fun hide(id: Long, postId: Long, auth: Credentials, isCurrent: () -> Boolean): Comment = withContext(Dispatchers.IO) {
        require(id > 0 && auth.isSignedIn && supportsHiding)
        val op = wireOperation("hide_comment", wireFields("id" to JsonPrimitive(id)))
        val row = BridgeJson.decodeFromJsonElement<WireCommentDto>(
            nativeClient.request(site, op, auth.username, auth.key, isCurrent),
        )
        if (row.id != id || row.postId != postId || !row.isHidden) throw BridgeException.Decode("Unconfirmed hide")
        row.toDomain(true)
    }

    suspend fun vote(id: Long, direction: VoteDirection, auth: Credentials, isCurrent: () -> Boolean): Vote? = withContext(Dispatchers.IO) {
        require(id > 0 && auth.isSignedIn && supportsVoting)
        val op = wireOperation("comment_vote", wireFields(
            "id" to JsonPrimitive(id), "direction" to JsonPrimitive(requireNotNull(direction.value)),
        ))
        val result = nativeClient.request(site, op, auth.username, auth.key, isCurrent)
        if (direction == VoteDirection.None) return@withContext null
        val dto = BridgeJson.decodeFromJsonElement<WireVoteDto>(result)
        Vote(dto.score, VoteDirection.from(dto.direction))
    }

    suspend fun avatars(ids: Set<Long>, safeOnly: Boolean): Map<Long, String?> {
        if (!supportsAvatars || ids.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            val op = wireOperation("avatar_previews", wireFields(
                "ids" to JsonArray(ids.map(::JsonPrimitive)),
                "safe_only" to JsonPrimitive(safeOnly),
            ))
            val result = nativeClient.request(site, op, "", "").jsonObject
            ids.associateWith { result[it.toString()]?.jsonPrimitive?.content?.ifBlank { null } }
        }
    }
}

private fun WireCommentDto.toDomain(signedIn: Boolean) = Comment(
    id = id,
    author = creatorName,
    authorId = creatorId.takeIf { it > 0 } ?: 0,
    body = if (isHidden) "" else body,
    createdAt = createdAt,
    score = score,
    hidden = isHidden,
    isSticky = isSticky,
    warningType = warningType,
    updatedAt = updatedAt,
    vote = VoteDirection.from(vote.takeIf { signedIn }),
)
