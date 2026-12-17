package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.Native
import net.exyz.app.model.Post
import net.exyz.app.model.PopularPeriod

internal data class ArtworkPool(val name: String, val postIds: List<Long>)

internal class GalleryGateway {
    suspend fun search(tags: String, page: Int, limit: Int, credentials: Credentials): List<Post> =
        withContext(Dispatchers.IO) {
            val raw = Native.request(ACTION_SEARCH, tags, page, credentials.username, credentials.key, limit)
            PostJson.parseList(raw)
        }

    suspend fun popular(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials): List<Post> =
        withContext(Dispatchers.IO) {
            val action = if (safeOnly) "popular_safe" else "popular"
            val arg = "${period.scale.name.lowercase()}:${period.date}"
            PostJson.parseList(Native.request(action, arg, 0, credentials.username, credentials.key))
        }

    suspend fun post(id: Long, auth: Credentials): Post = withContext(Dispatchers.IO) {
        PostJson.fromJson(org.json.JSONObject(Native.request("post", id.toString(), 0, auth.username, auth.key)))
    }

    suspend fun pool(id: Long, auth: Credentials): ArtworkPool = withContext(Dispatchers.IO) {
        val json = org.json.JSONObject(Native.request("pool", id.toString(), 0, auth.username, auth.key))
        ArtworkPool(json.getString("name"), json.idList("post_ids"))
    }

    suspend fun tagCounts(tags: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val raw = Native.request("tag_counts", org.json.JSONArray(tags).toString(), 0, "", "")
        val result = org.json.JSONObject(raw)
        result.keys().asSequence().associateWith { result.getLong(it) }
    }

    suspend fun suggestions(prefix: String): List<String> =
        withContext(Dispatchers.IO) {
            val raw = Native.request(ACTION_SUGGESTIONS, prefix, 0, "", "")
            PostJson.parseStrings(raw)
        }

    suspend fun accountAvatar(credentials: Credentials, safeOnly: Boolean) = withContext(Dispatchers.IO) {
        val action = if (safeOnly) "account_avatar_safe" else "account_avatar"
        Native.request(action, "", 0, credentials.username, credentials.key).ifBlank { null }
    }

    suspend fun verify(username: String, key: String) {
        withContext(Dispatchers.IO) {
            Native.request(ACTION_VERIFY, "", 0, username, key)
        }
    }

    suspend fun setFavorite(
        postId: Long,
        favorite: Boolean,
        credentials: Credentials,
        isCurrent: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isCurrent()) return@withContext false
        val action = if (favorite) ACTION_FAVORITE else ACTION_UNFAVORITE
        Native.request(action, postId.toString(), 0, credentials.username, credentials.key)
        true
    }

    private companion object {
        const val ACTION_SEARCH = "search"
        const val ACTION_SUGGESTIONS = "suggestions"
        const val ACTION_VERIFY = "verify"
        const val ACTION_FAVORITE = "favorite"
        const val ACTION_UNFAVORITE = "unfavorite"
    }
}
