package net.exyz.app.state

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Site

internal enum class DownloadMedia { ANY, IMAGE, GIF, VIDEO }
internal enum class DownloadGrouping { ANY, SINGLE, POOL }

internal data class DownloadFilter(
    val query: String = "",
    val state: DownloadState? = null,
    val media: DownloadMedia = DownloadMedia.ANY,
    val grouping: DownloadGrouping = DownloadGrouping.ANY,
) : java.io.Serializable {
    private val term = query.trim()
    private val text = term.replace(' ', '_')
    private val id = term.removePrefix("#").toLongOrNull()
    val active: Boolean get() = term.isNotEmpty() || state != null || media != DownloadMedia.ANY || grouping != DownloadGrouping.ANY

    private fun contains(value: String) = value.contains(term, ignoreCase = true) ||
        text != term && value.contains(text, ignoreCase = true)

    fun matches(record: DownloadRecord): Boolean {
        if (state != null && record.state != state) return false
        if (grouping == DownloadGrouping.POOL && record.poolId == null ||
            grouping == DownloadGrouping.SINGLE && record.poolId != null) return false
        val gif = record.ext.equals("gif", true) || record.mime.equals("image/gif", true)
        when (media) {
            DownloadMedia.ANY -> Unit
            DownloadMedia.IMAGE -> if (gif || !record.isImage) return false
            DownloadMedia.GIF -> if (!gif) return false
            DownloadMedia.VIDEO -> if (!record.isVideo) return false
        }
        if (term.isEmpty()) return true
        if (id != null && (id == record.postId || id == record.poolId)) return true
        return contains(record.filename) || record.poolName?.let(::contains) == true ||
            record.artists.any(::contains) || record.tags.any(::contains)
    }
}

internal data class FavoriteFilter(
    val query: String = "",
    val type: String = "",
    val rating: String = "",
    val order: String = "",
) {
    val active: Boolean get() = query.isNotBlank() || type.isNotEmpty() || rating.isNotEmpty() || order.isNotEmpty()

    /** Only tags and post numbers are accepted here. Do not let a metatag replace the account or rating. */
    fun searchTags(site: Site, username: String, accountId: String?, safeOnly: Boolean): String? {
        val owner = if (site == Site.BLEP && accountId != null) "!$accountId" else username
        if (owner.isBlank() || owner.any { it.isWhitespace() }) return null
        return buildString {
            append("fav:").append(owner)
            for (token in query.trim().split(whitespace)) {
                if (token.isEmpty()) continue
                val number = token.removePrefix("#").removePrefix("id:").toLongOrNull()
                if (number != null && number > 0) append(" id:").append(number)
                else {
                    if (':' in token || token.trimStart('-', '~') in groupMarkers) return null
                    append(' ').append(token)
                }
            }
            if (type.isNotEmpty()) append(" type:").append(type)
            if (safeOnly) append(" rating:s") else if (rating.isNotEmpty()) append(" rating:").append(rating)
            if (order.isNotEmpty()) append(" order:").append(order)
        }
    }

    private companion object {
        val whitespace = Regex("\\s+")
        val groupMarkers = setOf("(", ")")
    }
}
