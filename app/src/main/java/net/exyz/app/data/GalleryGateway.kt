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
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

internal data class ArtworkPool(
    val name: String,
    val postIds: List<Long>,
    val summary: PoolSummary? = null,
)

internal fun PoolSummary.toArtworkPool() = ArtworkPool(name, postIds, this)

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
        BridgeJson.decodeFromString<List<WirePostDto>>(raw).map { it.toDomain(site) }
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
            if (safeOnly) "safe" else "",
            page,
            credentials.username,
            credentials.key,
            limit,
        )
        BridgeJson.decodeFromString<List<WirePostDto>>(raw).map { it.toDomain(site) }
    }

    suspend fun popular(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials): List<Post> =
        withContext(Dispatchers.IO) {
            val action = if (safeOnly) "popular_safe" else "popular"
            val arg = "${period.scale.name.lowercase()}:${period.date}"
            BridgeJson.decodeFromString<List<WirePostDto>>(
                NativeClient.request(site, action, arg, 0, credentials.username, credentials.key),
            ).map { it.toDomain(site) }
        }

    suspend fun post(id: Long, auth: Credentials): Post = withContext(Dispatchers.IO) {
        BridgeJson.decodeFromString<WirePostDto>(
            NativeClient.request(site, "post", id.toString(), 0, auth.username, auth.key),
        ).toDomain(site)
    }

    suspend fun notes(
        postId: Long,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<Note> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(site, "notes", postId.toString(), 0, credentials.username, credentials.key,
            isCurrent = isCurrent)
        BridgeJson.decodeFromString<List<WireNoteDto>>(raw).map { note ->
            Note(note.id, note.postId.takeIf { it > 0 } ?: postId, note.x, note.y, note.width, note.height,
                note.isActive, note.body, note.creatorName)
        }
    }

    suspend fun poolSummary(
        id: Long,
        auth: Credentials,
        isCurrent: () -> Boolean = { true },
    ): PoolSummary = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(site, "pool", id.toString(), 0, auth.username, auth.key, isCurrent = isCurrent)
        BridgeJson.decodeFromString<WirePoolDto>(raw).toDomain()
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
        val payload = kotlinx.serialization.json.buildJsonObject {
            if (text != null) {
                when (query.searchTarget) {
                    PoolSearchTarget.NAME -> put("name_matches", kotlinx.serialization.json.JsonPrimitive(text))
                    PoolSearchTarget.DESCRIPTION -> put("description_matches", kotlinx.serialization.json.JsonPrimitive(text))
                }
            }
            query.category.takeUnless { it == PoolCategoryFilter.ALL }?.let {
                put("category", kotlinx.serialization.json.JsonPrimitive(it.name.lowercase()))
            }
            put("order", kotlinx.serialization.json.JsonPrimitive(query.sortOrder.name.lowercase()))
            put("page", kotlinx.serialization.json.JsonPrimitive(page))
            put("limit", kotlinx.serialization.json.JsonPrimitive(limit))
        }
        BridgeJson.decodeFromString<List<WirePoolDto>>(
            NativeClient.request(site, "pools", payload.toString(), page, credentials.username, credentials.key,
                limit, isCurrent = isCurrent),
        ).map { it.toDomain() }
    }

    suspend fun tagCounts(tags: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val raw = NativeClient.request(site, "tag_counts", kotlinx.serialization.json.Json.encodeToString(tags), 0, "", "")
        BridgeJson.parseToJsonElement(raw).jsonObject.mapValues { (_, value) -> value.jsonPrimitive.long }
    }

    suspend fun suggestions(prefix: String): List<String> =
        withContext(Dispatchers.IO) {
            val raw = NativeClient.request(site, ACTION_SUGGESTIONS, prefix, 0, "", "")
            BridgeJson.decodeFromString<List<String>>(raw)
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
            BridgeJson.decodeFromString<List<String>>(raw)
        }
    }

    suspend fun accountAvatar(credentials: Credentials, safeOnly: Boolean): String? {
        if (!site.capabilities.avatars) return null
        return withContext(Dispatchers.IO) {
            val action = if (safeOnly) "account_avatar_safe" else "account_avatar"
            NativeClient.request(site, action, "", 0, credentials.username, credentials.key)
                .takeUnless { it == "null" || it.isBlank() }
                ?.let { BridgeJson.decodeFromString<String>(it) }
        }
    }

    suspend fun verify(username: String, key: String): AccountIdentity =
        withContext(Dispatchers.IO) {
            val identity = BridgeJson.decodeFromString<WireIdentityDto>(
                NativeClient.request(site, ACTION_VERIFY, "", 0, username, key),
            )
            AccountIdentity(id = identity.id, name = identity.name.trim())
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


}

internal fun WirePoolDto.toDomain() = PoolSummary(
    id = id,
    name = name,
    description = description,
    category = category,
    isActive = isActive,
    postCount = postCount,
    postIds = postIds,
    createdAt = createdAt,
    updatedAt = updatedAt,
    creatorName = creatorName,
)

private const val ACTION_SEARCH = "search"
private const val ACTION_FAVORITES = "favorites"
private const val ACTION_SUGGESTIONS = "suggestions"
private const val ACTION_ARTIST_SUGGESTIONS = "artist_suggestions"
private const val ACTION_VERIFY = "verify"
private const val ACTION_FAVORITE = "favorite"
private const val ACTION_UNFAVORITE = "unfavorite"


private const val ARG_SAFE = "safe"
