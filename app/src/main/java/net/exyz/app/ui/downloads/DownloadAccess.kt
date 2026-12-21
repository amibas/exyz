package net.exyz.app.ui.downloads

import net.exyz.app.data.DownloadRecord
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post

/**
 * Decides whether a downloaded record's local media may be shown or opened.
 *
 * Legacy records stay manageable, but cannot supply a safe rating or support blacklist matching.
 */
internal fun DownloadRecord.passesContentFilter(safeOnly: Boolean, rules: Blacklist): Boolean {
    val normalizedRating = rating?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (safeOnly && normalizedRating != "s") return false
    if (rules.isEmpty) return true
    if (normalizedRating == null || tags.isEmpty()) return false
    return !rules.hides(toLocalPost())
}

/** Minimal Post reconstructed from stored download metadata for offline reading. */
internal fun DownloadRecord.toLocalPost(): Post = Post(
    id = postId,
    preview = "",
    sample = "",
    original = sourceUrl,
    video = "",
    ext = ext,
    width = (width ?: 0).coerceAtLeast(0),
    height = (height ?: 0).coerceAtLeast(0),
    score = 0,
    favorites = 0,
    rating = rating?.trim().orEmpty(),
    artists = artists,
    tags = tags,
    description = "",
    favorited = false,
    site = siteValue,
    hasNotes = hasNotes ?: false,
)
