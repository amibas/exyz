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
import net.exyz.app.model.UserProfile
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal data class ArtworkPool(
    val name: String,
    val postIds: List<Long>,
    val summary: PoolSummary? = null,
)

internal fun PoolSummary.toArtworkPool() = ArtworkPool(name, postIds, this)

internal data class AccountIdentity(val id: Long, val name: String)

internal data class PostDetail(val post: Post, val vote: VoteDirection)

internal data class Page<T>(val items: List<T>, val rawCount: Int = items.size)

internal class GalleryGateway(
    private val site: Site,
    private val nativeClient: NativeClient,
) {
    suspend fun search(
        tags: String,
        page: Int,
        limit: Int,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<Post> = withContext(Dispatchers.IO) {
        val op = wireOperation("search", wireFields(
            "tags" to JsonPrimitive(tags),
            "page" to JsonPrimitive(page.coerceAtLeast(1)),
            "limit" to JsonPrimitive(limit.coerceAtLeast(1)),
        ))
        BridgeJson.decodeFromJsonElement<List<WirePostDto>>(
            nativeClient.request(site, op, credentials.username, credentials.key, isCurrent),
        ).map { it.toDomain(site) }
    }

    suspend fun favorites(
        page: Int,
        limit: Int,
        credentials: Credentials,
        safeOnly: Boolean,
    ): Page<Post> = withContext(Dispatchers.IO) {
        val op = wireOperation("favorites", wireFields(
            "page" to JsonPrimitive(page.coerceAtLeast(1)),
            "limit" to JsonPrimitive(limit.coerceAtLeast(1)),
            "safe_only" to JsonPrimitive(safeOnly),
        ))
        val result = BridgeJson.decodeFromJsonElement<WireFavoritesDto>(
            nativeClient.request(site, op, credentials.username, credentials.key),
        )
        Page(result.posts.map { it.toDomain(site) }, result.rawCount)
    }

    suspend fun publicFavorites(
        ownerId: Long,
        page: Int,
        limit: Int,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): Page<Post> = withContext(Dispatchers.IO) {
        require(ownerId > 0)
        val op = wireOperation("public_favorites", wireFields(
            "owner_id" to JsonPrimitive(ownerId),
            "page" to JsonPrimitive(page.coerceAtLeast(1)),
            "limit" to JsonPrimitive(limit.coerceAtLeast(1)),
        ))
        val result = BridgeJson.decodeFromJsonElement<WireFavoritesDto>(
            nativeClient.request(site, op, credentials.username, credentials.key, isCurrent),
        )
        Page(result.posts.map { it.toDomain(site) }, result.rawCount)
    }

    suspend fun popular(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials): List<Post> =
        withContext(Dispatchers.IO) {
            val op = wireOperation("popular", wireFields(
                "scale" to JsonPrimitive(period.scale.name.lowercase()),
                "date" to JsonPrimitive(period.date.toString()),
                "safe_only" to JsonPrimitive(safeOnly),
            ))
            BridgeJson.decodeFromJsonElement<List<WirePostDto>>(
                nativeClient.request(site, op, credentials.username, credentials.key),
            ).map { it.toDomain(site) }
        }

    suspend fun post(id: Long, auth: Credentials): Post = postDetail(id, auth).post

    suspend fun postDetail(id: Long, auth: Credentials, isCurrent: () -> Boolean = { true }): PostDetail =
        withContext(Dispatchers.IO) {
            require(id > 0)
            val op = wireOperation("post", wireFields("id" to JsonPrimitive(id)))
            val detail = BridgeJson.decodeFromJsonElement<WirePostDto>(
                nativeClient.request(site, op, auth.username, auth.key, isCurrent),
            )
            if (detail.id != id) throw BridgeException.Decode("Wrong Post ID")
            PostDetail(detail.toDomain(site), VoteDirection.from(detail.vote.takeIf { auth.isSignedIn }))
        }

    suspend fun postVote(
        id: Long,
        direction: VoteDirection,
        auth: Credentials,
        isCurrent: () -> Boolean,
    ): Vote? = withContext(Dispatchers.IO) {
        require(id > 0 && auth.isSignedIn && site.capabilities.postVoting)
        val op = wireOperation("post_vote", wireFields(
            "id" to JsonPrimitive(id),
            "direction" to JsonPrimitive(requireNotNull(direction.value)),
        ))
        val result = nativeClient.request(site, op, auth.username, auth.key, isCurrent)
        if (direction == VoteDirection.None) return@withContext null
        val dto = BridgeJson.decodeFromJsonElement<WireVoteDto>(result)
        Vote(dto.score, VoteDirection.from(dto.direction))
    }

    suspend fun notes(
        postId: Long,
        credentials: Credentials,
        isCurrent: () -> Boolean = { true },
    ): List<Note> = withContext(Dispatchers.IO) {
        val op = wireOperation("notes", wireFields("post_id" to JsonPrimitive(postId)))
        BridgeJson.decodeFromJsonElement<List<WireNoteDto>>(
            nativeClient.request(site, op, credentials.username, credentials.key, isCurrent),
        ).map { note ->
            Note(note.id, note.postId.takeIf { it > 0 } ?: postId, note.x, note.y, note.width, note.height,
                note.isActive, note.body, note.creatorName)
        }
    }

    suspend fun userProfile(id: Long, auth: Credentials, isCurrent: () -> Boolean = { true }): UserProfile =
        withContext(Dispatchers.IO) {
            require(id > 0)
            val op = wireOperation("user_profile", wireFields("id" to JsonPrimitive(id)))
            val user = BridgeJson.decodeFromJsonElement<WireUserProfileDto>(
                nativeClient.request(site, op, auth.username, auth.key, isCurrent),
            )
            if (user.id != id || user.name.isBlank()) throw BridgeException.Decode("Invalid user profile")
            UserProfile(
                id = user.id, name = user.name, createdAt = user.createdAt, isBanned = user.isBanned,
                avatarId = user.avatarId?.takeIf { site.capabilities.avatars && it > 0 },
                about = user.about, artInfo = user.artInfo, uploadCount = user.uploadCount,
                commentCount = user.commentCount, favoriteCount = user.favoriteCount,
            )
        }

    suspend fun poolSummary(
        id: Long,
        auth: Credentials,
        isCurrent: () -> Boolean = { true },
    ): PoolSummary = withContext(Dispatchers.IO) {
        val op = wireOperation("pool", wireFields("id" to JsonPrimitive(id)))
        val result = nativeClient.request(site, op, auth.username, auth.key, isCurrent)
        val pool = try {
            BridgeJson.decodeFromJsonElement<WirePoolDto>(result).toDomain()
        } catch (error: IllegalArgumentException) {
            throw BridgeException.Decode("Invalid Pool response", error)
        }
        if (pool.id != id) throw BridgeException.Decode("Unexpected Pool ID")
        pool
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
        BridgeJson.decodeFromJsonElement<List<WirePoolDto>>(
            nativeClient.request(site, wireOperation("pools", payload), credentials.username, credentials.key, isCurrent),
        ).map { it.toDomain() }
    }

    suspend fun tagCounts(tags: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val op = wireOperation("tag_counts", wireFields("tags" to JsonArray(tags.map(::JsonPrimitive))))
        nativeClient.request(site, op, "", "").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.long }
    }

    suspend fun suggestions(prefix: String): List<String> =
        withContext(Dispatchers.IO) {
            val op = wireOperation("suggestions", wireFields("prefix" to JsonPrimitive(prefix)))
            BridgeJson.decodeFromJsonElement<List<String>>(nativeClient.request(site, op, "", ""))
        }

    suspend fun artistSuggestions(
        prefix: String,
        credentials: Credentials = Credentials.ANONYMOUS,
        isCurrent: () -> Boolean = { true },
    ): List<String> {
        if (prefix.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            val op = wireOperation("artist_suggestions", wireFields("prefix" to JsonPrimitive(prefix)))
            BridgeJson.decodeFromJsonElement<List<String>>(
                nativeClient.request(site, op, credentials.username, credentials.key, isCurrent),
            )
        }
    }

    suspend fun accountAvatar(credentials: Credentials, safeOnly: Boolean): String? {
        if (!site.capabilities.avatars) return null
        return withContext(Dispatchers.IO) {
            val op = wireOperation("account_avatar", wireFields("safe_only" to JsonPrimitive(safeOnly)))
            nativeClient.request(site, op, credentials.username, credentials.key)
                .takeUnless { it == JsonNull }
                ?.jsonPrimitive?.content
        }
    }

    suspend fun verify(username: String, key: String): AccountIdentity =
        withContext(Dispatchers.IO) {
            val identity = BridgeJson.decodeFromJsonElement<WireIdentityDto>(
                nativeClient.request(site, wireOperation("verify"), username, key),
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
        val op = wireOperation("set_favorite", wireFields(
            "id" to JsonPrimitive(postId),
            "enabled" to JsonPrimitive(favorite),
        ))
        nativeClient.request(site, op, credentials.username, credentials.key, isCurrent = isCurrent)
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
    postIds = postIds.orEmpty(),
    summaryOnly = postIds == null,
    createdAt = createdAt,
    updatedAt = updatedAt,
    creatorName = creatorName,
    creatorId = creatorId?.takeIf { it > 0 },
)



private const val ARG_SAFE = "safe"
