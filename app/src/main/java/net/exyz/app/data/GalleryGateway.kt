package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.NativeClient
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Site
import org.json.JSONArray
import org.json.JSONObject

internal data class ArtworkPool(val name: String, val postIds: List<Long>)

internal data class AccountIdentity(val id: Long, val name: String)

internal class GalleryGateway(private val site: Site) {
    suspend fun search(
        tags: String,
        page: Int,
        limit: Int,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<Post> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(
            site,
            ACTION_SEARCH,
            tags,
            page,
            credentials.username,
            credentials.key,
            limit,
            isCurrent = isCurrent,
        )
        PostJson.parseList(raw, site)
    }

    suspend fun favorites(
        page: Int,
        limit: Int,
        credentials: Credentials,
        safeOnly: Boolean,
    ): List<Post> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(
            site,
            ACTION_FAVORITES,
            if (safeOnly) ARG_SAFE else "",
            page,
            credentials.username,
            credentials.key,
            limit,
        )
        PostJson.parseList(raw, site)
    }

    suspend fun popular(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials): List<Post> =
        withContext(Dispatchers.IO) {
            val action = if (safeOnly) "popular_safe" else "popular"
            val arg = "${period.scale.name.lowercase()}:${period.date}"
            PostJson.parseList(
                NativeClient.request(site, action, arg, 0, credentials.username, credentials.key),
                site,
            )
        }

    suspend fun post(id: Long, auth: Credentials): Post = withContext(Dispatchers.IO) {
        PostJson.fromJson(
            JSONObject(NativeClient.request(site, "post", id.toString(), 0, auth.username, auth.key)),
            site,
        )
    }

    suspend fun notes(
        postId: Long,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<Note> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(site, "notes", postId.toString(), 0, credentials.username, credentials.key,
            isCurrent = isCurrent)
        parseNotes(raw, postId)
    }

    suspend fun pool(id: Long, auth: Credentials): ArtworkPool = withContext(Dispatchers.IO) {
        val json = JSONObject(NativeClient.request(site, "pool", id.toString(), 0, auth.username, auth.key))
        ArtworkPool(json.getString("name"), json.idList("post_ids"))
    }

    suspend fun pools(
        query: PoolBrowserQuery,
        page: Int,
        limit: Int,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<PoolSummary> = withContext(Dispatchers.IO) {
        require(page >= 1) { "page must be positive" }
        require(limit >= 1) { "limit must be positive" }
        val text = query.searchText.trim().takeIf { it.isNotEmpty() }
        val payload = JSONObject().apply {
            if (text != null) {
                when (query.searchTarget) {
                    PoolSearchTarget.NAME -> put("name_matches", text)
                    PoolSearchTarget.DESCRIPTION -> put("description_matches", text)
                }
            }
            query.category.takeUnless { it == PoolCategoryFilter.ALL }?.let {
                put("category", it.name.lowercase())
            }
            put("order", query.sortOrder.name.lowercase())
            put("page", page)
            put("limit", limit)
        }
        parsePoolSummaries(
            NativeClient.request(site, "pools", payload.toString(), page, credentials.username, credentials.key,
                limit, isCurrent = isCurrent),
        )
    }

    suspend fun tagCounts(tags: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(site, "tag_counts", JSONArray(tags).toString(), 0, "", "")
        val result = JSONObject(raw)
        result.keys().asSequence().associateWith { result.getLong(it) }
    }

    suspend fun suggestions(prefix: String): List<String> =
        withContext(Dispatchers.IO) {
            val raw = NativeClient.request(site, ACTION_SUGGESTIONS, prefix, 0, "", "")
            parseSuggestions(raw)
        }

    suspend fun artistSuggestions(
        prefix: String,
        credentials: Credentials = Credentials.ANONYMOUS,
        isCurrent: () -> Boolean = { true },
    ): List<String> {
        if (prefix.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            val raw = NativeClient.request(
                site,
                ACTION_ARTIST_SUGGESTIONS,
                prefix,
                0,
                credentials.username,
                credentials.key,
                isCurrent = isCurrent,
            )
            parseSuggestions(raw)
        }
    }

    suspend fun accountAvatar(credentials: Credentials, safeOnly: Boolean): String? =
        withContext(Dispatchers.IO) {
            if (!site.supportsAvatars) return@withContext null
            val action = if (safeOnly) "account_avatar_safe" else "account_avatar"
            NativeClient.request(site, action, "", 0, credentials.username, credentials.key).ifBlank { null }
        }

    suspend fun verify(username: String, key: String): AccountIdentity =
        withContext(Dispatchers.IO) {
            val json = JSONObject(NativeClient.request(site, ACTION_VERIFY, "", 0, username, key))
            AccountIdentity(id = json.optLong("id", 0L), name = json.optString("name", "").trim())
        }

    suspend fun setFavorite(
        postId: Long,
        favorite: Boolean,
        credentials: Credentials,
        isCurrent: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isCurrent()) return@withContext false
        val action = if (favorite) ACTION_FAVORITE else ACTION_UNFAVORITE
        NativeClient.request(site, action, postId.toString(), 0, credentials.username, credentials.key, isCurrent = isCurrent)
        true
    }

    private fun parseSuggestions(raw: String): List<String> {
        val array = JSONArray(raw)
        val result = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            val item = array.opt(index)
            val value = when (item) {
                is JSONObject -> item.optString("name", "")
                null, JSONObject.NULL -> ""
                else -> item.toString()
            }
            if (value.isNotBlank()) result += value
        }
        return result
    }

}

internal fun parseNotes(raw: String, defaultPostId: Long = 0L): List<Note> {
    val array = JSONArray(raw)
    return (0 until array.length()).mapNotNull { index ->
        array.optJSONObject(index)?.let { json ->
            Note(
                id = json.optLong("id", 0L),
                postId = json.optLong("post_id", defaultPostId),
                x = json.optInt("x", 0),
                y = json.optInt("y", 0),
                width = json.optInt("width", 0),
                height = json.optInt("height", 0),
                isActive = json.optBoolean("is_active", false),
                body = json.optString("body", ""),
                creatorName = json.opt("creator_name")?.takeUnless { it === JSONObject.NULL }
                    ?.toString()?.takeIf { it.isNotBlank() },
            )
        }
    }
}

private const val ACTION_SEARCH = "search"
private const val ACTION_FAVORITES = "favorites"
private const val ACTION_SUGGESTIONS = "suggestions"
private const val ACTION_ARTIST_SUGGESTIONS = "artist_suggestions"
private const val ACTION_VERIFY = "verify"
private const val ACTION_FAVORITE = "favorite"
private const val ACTION_UNFAVORITE = "unfavorite"

internal fun parsePoolSummaries(raw: String): List<PoolSummary> {
    val array = JSONArray(raw)
    return (0 until array.length()).mapNotNull { index ->
        array.optJSONObject(index)?.let { json ->
            PoolSummary(
                id = json.optLong("id", 0L),
                name = json.optString("name", ""),
                description = json.opt("description").takeUnless { it == null || it === JSONObject.NULL }?.toString() ?: "",
                category = json.optString("category", ""),
                isActive = json.optBoolean("is_active", false),
                postCount = json.optLong("post_count", 0L),
                postIds = json.optJSONArray("post_ids").longList(),
                createdAt = json.optNullableString("created_at"),
                updatedAt = json.optNullableString("updated_at"),
                creatorName = json.optNullableString("creator_name"),
            )
        }
    }
}

private fun JSONObject.optNullableString(key: String): String? =
    opt(key)?.takeUnless { it === JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() }

private fun JSONArray?.longList(): List<Long> = if (this == null) emptyList() else {
    (0 until length()).mapNotNull { index -> optLong(index).takeIf { it != 0L } }
}

private const val ARG_SAFE = "safe"
