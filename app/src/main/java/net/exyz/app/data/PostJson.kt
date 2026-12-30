package net.exyz.app.data

import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.VideoSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal object PostJson {
    fun fromRestoreRow(obj: JSONObject, site: Site): Post {
        check(obj.optString("id").toLongOrNull() != null)
        check(!obj.has("site") || obj.optString("site") == site.id)
        return fromJson(obj, site)
    }

    fun fromJson(obj: JSONObject, site: Site): Post = Post(
        id = obj.optLong("id", 0L),
        uploaderId = obj.optLong("uploader_id", 0L),
        uploaderName = obj.string("uploader_name"),
        preview = obj.string("preview"),
        sample = obj.string("sample"),
        original = obj.string("original"),
        video = obj.string("video"),
        videoSources = obj.optJSONArray("video_sources")?.let { sources ->
            (0 until sources.length()).mapNotNull { index ->
                sources.optJSONObject(index)?.let { source ->
                    VideoSource(
                        kind = source.string("kind"),
                        url = source.string("url"),
                        width = source.optInt("width", 0),
                        height = source.optInt("height", 0),
                        codec = source.string("codec"),
                        size = source.optLong("size", 0L),
                    ).takeIf { it.url.isNotBlank() }
                }
            }
        }.orEmpty(),
        ext = obj.string("ext"),
        width = obj.optInt("width", 0),
        height = obj.optInt("height", 0),
        score = obj.optInt("score", 0),
        favorites = obj.optInt("favorites", 0),
        rating = obj.string("rating"),
        artists = obj.stringList("artists"),
        tags = obj.stringList("tags"),
        tagGroups = obj.optJSONArray("tag_groups")?.let { groups ->
            buildMap {
                for (index in 0 until groups.length()) {
                    val pair = groups.getJSONArray(index)
                    put(pair.getString(0), pair.getInt(1))
                }
            }
        }.orEmpty(),
        description = obj.string("description"),
        favorited = obj.optBoolean("favorited", false),
        hasNotes = obj.optBoolean("has_notes", false),
        poolIds = obj.idList("pool_ids"),
        parentId = obj.optLong("parent_id").takeIf { it > 0 },
        childIds = obj.idList("child_ids"),
        relationshipsKnown = obj.has("pool_ids"),
        site = site,
    )

    fun toJson(post: Post): JSONObject = JSONObject().apply {
        put("id", post.id)
        put("uploader_id", post.uploaderId)
        put("uploader_name", post.uploaderName)
        put("preview", post.preview)
        put("sample", post.sample)
        put("original", post.original)
        put("video", post.video)
        put("video_sources", JSONArray().apply {
            post.videoSources.forEach { source ->
                put(JSONObject()
                    .put("kind", source.kind)
                    .put("url", source.url)
                    .put("width", source.width)
                    .put("height", source.height)
                    .put("codec", source.codec)
                    .put("size", source.size))
            }
        })
        put("ext", post.ext)
        put("width", post.width)
        put("height", post.height)
        put("score", post.score)
        put("favorites", post.favorites)
        put("rating", post.rating)
        put("artists", JSONArray(post.artists))
        put("tags", JSONArray(post.tags))
        put("tag_groups", JSONArray().apply {
            post.tagGroups.forEach { (name, count) -> put(JSONArray().put(name).put(count)) }
        })
        put("description", post.description)
        put("favorited", post.favorited)
        put("has_notes", post.hasNotes)
        if (post.relationshipsKnown) {
            put("pool_ids", JSONArray(post.poolIds))
            put("parent_id", post.parentId)
            put("child_ids", JSONArray(post.childIds))
        }
        put("site", post.site.id)
    }

    fun parseList(raw: String, site: Site): List<Post> {
        val array = JSONArray(raw)
        val result = ArrayList<Post>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result += fromJson(item, site)
        }
        return result
    }

    fun encodeList(posts: List<Post>): String {
        val array = JSONArray()
        posts.forEach { array.put(toJson(it)) }
        return array.toString()
    }

    fun decodeList(raw: String?, site: Site): List<Post> {
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<Post>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                try {
                    result += fromJson(item, site)
                } catch (_: JSONException) {
                    // Skip a corrupt stored entry rather than losing all bookmarks.
                }
            }
            result
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun parseStrings(raw: String): List<String> {
        val array = JSONArray(raw)
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.opt(i)
            if (value != null && value !== JSONObject.NULL) result += value.toString()
        }
        return result
    }
}

internal fun JSONObject.idList(key: String): List<Long> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optLong(it).takeIf { id -> id > 0 } }
}

private fun JSONObject.string(key: String): String {
    val value = opt(key)
    return if (value == null || value === JSONObject.NULL) "" else value.toString()
}

private fun JSONObject.stringList(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    val result = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
        val value = array.opt(i)
        if (value != null && value !== JSONObject.NULL) result += value.toString()
    }
    return result
}
