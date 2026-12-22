package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeClient
import net.exyz.app.model.Comment
import net.exyz.app.model.Site

internal class CommentGateway(private val site: Site) {
    val supportsAvatars: Boolean get() = site.capabilities.avatars

    suspend fun list(postId: Long, page: Int, auth: Credentials): List<Comment> =
        withContext(Dispatchers.IO) {
            BridgeJson.decodeFromString<List<WireCommentDto>>(
                NativeClient.request(site, "comments", postId.toString(), page, auth.username, auth.key),
            ).map(WireCommentDto::toDomain)
        }

    suspend fun send(postId: Long, body: String, auth: Credentials): Comment =
        withContext(Dispatchers.IO) {
            BridgeJson.decodeFromString<WireCommentDto>(
                NativeClient.request(site, "create_comment", "$postId:$body", 0, auth.username, auth.key),
            ).toDomain()
        }

    suspend fun avatars(ids: Set<Long>, safeOnly: Boolean): Map<Long, String?> {
        if (!supportsAvatars || ids.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            val action = if (safeOnly) "avatars_safe" else "avatars"
            val json = NativeClient.request(site, action, Json.encodeToString(ids.toList()), 0, "", "")
            val result = BridgeJson.parseToJsonElement(json).jsonObject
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
)
