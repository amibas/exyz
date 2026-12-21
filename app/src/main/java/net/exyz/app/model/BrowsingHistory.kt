package net.exyz.app.model

internal data class BrowsingHistoryEntry(
    val site: Site,
    val post: Post,
    val viewedAt: Long,
) {
    init {
        require(post.site == site)
    }

    val postId: Long get() = post.id
}

internal const val BROWSING_HISTORY_LIMIT = 500
internal val browsingHistoryOrder = compareByDescending<BrowsingHistoryEntry> { it.viewedAt }.thenByDescending { it.postId }

internal fun boundedBrowsingHistory(items: Sequence<BrowsingHistoryEntry>): List<BrowsingHistoryEntry> {
    val unique = HashMap<Long, BrowsingHistoryEntry>()
    for (item in items) {
        val current = unique[item.postId]
        if (current == null || item.viewedAt > current.viewedAt) unique[item.postId] = item
    }
    return unique.values.sortedWith(browsingHistoryOrder).take(BROWSING_HISTORY_LIMIT).map { entry ->
        if (entry.post.favorited) entry.copy(post = entry.post.copy(favorited = false)) else entry
    }
}
