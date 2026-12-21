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
