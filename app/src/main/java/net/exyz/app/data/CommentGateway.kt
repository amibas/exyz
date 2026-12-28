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

internal class CommentGateway(
    private val site: Site,
    private val nativeClient: NativeClient,
) {
    val supportsAvatars: Boolean get() = site.capabilities.avatars

    suspend fun list(postId: Long, page: Int, auth: Credentials): List<Comment> =
        withContext(Dispatchers.IO) {
            val op = wireOperation("comments", wireFields(
                "post_id" to JsonPrimitive(postId),
                "page" to JsonPrimitive(page.coerceAtLeast(1)),
            ))
            BridgeJson.decodeFromJsonElement<List<WireCommentDto>>(
                nativeClient.request(site, op, auth.username, auth.key),
            ).map(WireCommentDto::toDomain)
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
            posted.toDomain()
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

private fun WireCommentDto.toDomain() = Comment(
    id = id,
    author = creatorName,
    authorId = creatorId,
    body = body,
    createdAt = createdAt,
    score = score,
    hidden = isHidden,
    isSticky = isSticky,
)
