package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.NativeClient
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import org.json.JSONArray
import org.json.JSONObject

internal class CommentGateway(private val site: Site) {
    val supportsAvatars: Boolean get() = site.supportsAvatars

    suspend fun list(postId: Long, page: Int, auth: Credentials): List<Comment> =
        withContext(Dispatchers.IO) {
            val json = JSONArray(NativeClient.request(site, "comments", postId.toString(), page, auth.username, auth.key))
            List(json.length()) { parse(json.getJSONObject(it)) }
        }

    suspend fun send(postId: Long, body: String, auth: Credentials): Comment =
        withContext(Dispatchers.IO) {
            val result = NativeClient.request(site, "create_comment", "$postId:$body", 0, auth.username, auth.key)
            val raw = JSONObject(result)
            parse(raw.optJSONObject("comment") ?: raw)
        }

    suspend fun avatars(ids: Set<Long>, safeOnly: Boolean): Map<Long, String?> =
        withContext(Dispatchers.IO) {
            if (!site.supportsAvatars || ids.isEmpty()) return@withContext emptyMap()
            val action = if (safeOnly) "avatars_safe" else "avatars"
            val result = JSONObject(NativeClient.request(site, action, JSONArray(ids).toString(), 0, "", ""))
            ids.associateWith { result.optString(it.toString()).ifBlank { null } }
        }

    private fun parse(json: JSONObject) = Comment(
        id = json.getLong("id"),
        author = json.getString("creator_name"),
        authorId = json.getLong("creator_id"),
        body = json.getString("body"),
        createdAt = json.getString("created_at"),
        score = json.getInt("score"),
        hidden = json.getBoolean("is_hidden"),
    )
}
