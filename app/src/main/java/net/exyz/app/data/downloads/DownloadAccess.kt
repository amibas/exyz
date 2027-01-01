package net.exyz.app.data

import net.exyz.app.model.Blacklist
import net.exyz.app.model.postFilterReason

/**
 * Decides whether a downloaded record's local media may be shown or opened.
 *
 * Legacy records stay manageable, but cannot supply a safe rating or support blacklist matching.
 */
internal fun DownloadRecord.passesContentFilter(safeOnly: Boolean, rules: Blacklist, blockAuthors: Boolean = false): Boolean =
    postFilterReason(safeOnly, rules, blockAuthors, rating, tags, downloadMetadata = true) { toLocalPost() } == null

