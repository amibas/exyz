package net.exyz.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.VideoSource

internal val BridgeJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@Serializable
internal data class WireErrorDto(
    val code: String,
    @SerialName("http_status") val httpStatus: Int? = null,
    @SerialName("retry_after_ms") val retryAfterMs: Long? = null,
)

@Serializable
internal data class WireVideoSourceDto(
    val kind: String,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val codec: String = "",
    val size: Long = 0,
)

@Serializable
internal data class WirePostDto(
    val id: Long,
    @SerialName("uploader_id") val uploaderId: Long = 0,
    @SerialName("uploader_name") val uploaderName: String = "",
    val preview: String = "",
    val sample: String = "",
    val original: String = "",
    val video: String = "",
    @SerialName("video_sources") val videoSources: List<WireVideoSourceDto> = emptyList(),
    val ext: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val score: Int = 0,
    val favorites: Int = 0,
    val rating: String = "",
    val artists: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    @SerialName("tag_groups") val tagGroups: List<List<JsonPrimitive>> = emptyList(),
    val description: String = "",
    val favorited: Boolean = false,
    @SerialName("pool_ids") val poolIds: List<Long> = emptyList(),
    @SerialName("parent_id") val parentId: Long? = null,
    @SerialName("child_ids") val childIds: List<Long> = emptyList(),
    @SerialName("has_notes") val hasNotes: Boolean = false,
)

internal fun WirePostDto.toDomain(site: Site) = Post(
    id = id,
    preview = preview,
    sample = sample,
    original = original,
    video = video,
    videoSources = videoSources.map { VideoSource(it.kind, it.url, it.width, it.height, it.codec, it.size) },
    ext = ext,
    width = width,
    height = height,
    score = score,
    favorites = favorites,
    rating = rating,
    artists = artists,
    tags = tags,
    description = description,
    favorited = favorited,
    tagGroups = tagGroups.mapNotNull { group ->
        val name = group.getOrNull(0)?.contentOrNull ?: return@mapNotNull null
        val count = group.getOrNull(1)?.intOrNull ?: group.getOrNull(1)?.longOrNull?.toInt() ?: return@mapNotNull null
        name to count
    }.toMap(),
    uploaderId = uploaderId,
    uploaderName = uploaderName,
    poolIds = poolIds,
    parentId = parentId,
    childIds = childIds,
    relationshipsKnown = true,
    site = site,
    hasNotes = hasNotes,
)

@Serializable
internal data class WireIdentityDto(val id: Long, val name: String)

@Serializable
internal data class WireCommentDto(
    val id: Long,
    @SerialName("post_id") val postId: Long,
    @SerialName("creator_id") val creatorId: Long,
    @SerialName("creator_name") val creatorName: String,
    @SerialName("created_at") val createdAt: String,
    val score: Int,
    @SerialName("is_hidden") val isHidden: Boolean,
    val body: String,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("updater_id") val updaterId: Long? = null,
    @SerialName("updater_name") val updaterName: String? = null,
    @SerialName("do_not_bump_post") val doNotBumpPost: Boolean = false,
    @SerialName("is_sticky") val isSticky: Boolean = false,
    @SerialName("warning_type") val warningType: String? = null,
    @SerialName("warning_user_id") val warningUserId: Long? = null,
    val vote: Int? = null,
)

@Serializable
internal data class WireNoteDto(
    val id: Long,
    @SerialName("post_id") val postId: Long,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    @SerialName("is_active") val isActive: Boolean,
    val body: String,
    @SerialName("creator_name") val creatorName: String? = null,
)

@Serializable
internal data class WirePoolDto(
    val id: Long,
    val name: String,
    val description: String = "",
    val category: String,
    @SerialName("is_active") val isActive: Boolean = true,
    @SerialName("post_count") val postCount: Long = 0,
    @SerialName("post_ids") val postIds: List<Long> = emptyList(),
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("creator_name") val creatorName: String? = null,
)

@Serializable
internal data class WireSettingsDto(
    val id: Long,
    val name: String,
    @SerialName("avatar_id") val avatarId: Long? = null,
    @SerialName("profile_about") val profileAbout: String = "",
    @SerialName("profile_artinfo") val profileArtinfo: String = "",
    @SerialName("blacklisted_tags") val blacklistedTags: String = "",
    @SerialName("blacklist_users") val blacklistUsers: Boolean = false,
    @SerialName("enable_safe_mode") val enableSafeMode: Boolean = false,
    @SerialName("comment_threshold") val commentThreshold: Int = 0,
    @SerialName("hide_comments") val hideComments: Boolean = false,
    @SerialName("description_collapsed_initially") val descriptionCollapsedInitially: Boolean = false,
    @SerialName("show_post_statistics") val showPostStatistics: Boolean = false,
)

internal fun wireOp(op: String, arg: String = "", page: Int = 0, limit: Int = 0): String {
    val id = arg.toLongOrNull()
    return buildJsonObject {
        when (op) {
            "search" -> {
                put("op", "search"); put("tags", arg); put("page", page.coerceAtLeast(1)); put("limit", limit.coerceAtLeast(1))
            }
            "favorites" -> {
                put("op", "favorites"); put("page", page.coerceAtLeast(1)); put("limit", limit.coerceAtLeast(1)); put("safe_only", arg == "safe")
            }
            "popular", "popular_safe" -> {
                val (scale, date) = arg.split(':', limit = 2).let { it.getOrElse(0) { "day" } to it.getOrElse(1) { "" } }
                put("op", "popular"); put("scale", scale); put("date", date); put("safe_only", op == "popular_safe")
            }
            "account_avatar", "account_avatar_safe" -> { put("op", "account_avatar"); put("safe_only", op.endsWith("_safe")) }
            "avatars", "avatars_safe" -> {
                put("op", "avatar_previews"); put("ids", Json.parseToJsonElement(arg)); put("safe_only", op.endsWith("_safe"))
            }
            "tag_counts" -> { put("op", "tag_counts"); put("tags", Json.parseToJsonElement(arg)) }
            "post" -> { put("op", "post"); put("id", id ?: 0) }
            "notes" -> { put("op", "notes"); put("post_id", id ?: 0) }
            "pool" -> { put("op", "pool"); put("id", id ?: 0) }
            "comments" -> { put("op", "comments"); put("post_id", id ?: 0); put("page", page.coerceAtLeast(1)) }
            "create_comment" -> { val postId = arg.substringBefore(':').toLongOrNull() ?: 0; put("op", "create_comment"); put("post_id", postId); put("body", arg.substringAfter(':', "")) }
            "suggestions" -> { put("op", "suggestions"); put("prefix", arg) }
            "artist_suggestions" -> { put("op", "artist_suggestions"); put("prefix", arg) }
            "settings" -> put("op", "settings")
            "save_settings" -> {
                val root = Json.parseToJsonElement(arg) as JsonObject
                put("op", "save_settings"); put("id", root["id"] ?: JsonPrimitive(0)); put("changes", root["changes"] ?: JsonObject(emptyMap()))
            }
            "verify", "identity" -> put("op", "verify")
            "favorite", "unfavorite" -> { put("op", "set_favorite"); put("id", id ?: 0); put("enabled", op == "favorite") }
            "pools" -> {
                val root = Json.parseToJsonElement(arg) as JsonObject
                put("op", "pools")
                root.forEach { (key, value) -> if (key != "page" && key != "limit") put(key, value) }
                put("page", page.coerceAtLeast(1)); put("limit", limit.coerceAtLeast(1))
            }
            else -> throw IllegalArgumentException("Unsupported native operation: $op")
        }
    }.toString()
}
