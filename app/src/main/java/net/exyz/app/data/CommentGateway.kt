package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.Native
import net.exyz.app.model.Comment
import org.json.JSONArray
import org.json.JSONObject

internal object CommentGateway {
    suspend fun list(postId: Long, page: Int, auth: Credentials) = withContext(Dispatchers.IO) {
        val json = JSONArray(Native.request("comments", postId.toString(), page, auth.username, auth.key))
        List(json.length()) { parse(json.getJSONObject(it)) }
    }

    suspend fun send(postId: Long, body: String, auth: Credentials) = withContext(Dispatchers.IO) {
        val result = Native.request("create_comment", "$postId:$body", 0, auth.username, auth.key)
        parse(JSONObject(result))
    }

    suspend fun avatars(ids: Set<Long>, safeOnly: Boolean): Map<Long, String?> = withContext(Dispatchers.IO) {
        val action = if (safeOnly) "avatars_safe" else "avatars"
        val result = JSONObject(Native.request(action, JSONArray(ids).toString(), 0, "", ""))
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
