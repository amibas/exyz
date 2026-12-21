package net.exyz.app.ui.downloads

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.Blacklist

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

