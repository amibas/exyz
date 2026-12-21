package net.exyz.app.model

/** The progress event produced when a Pool reader settles on an eligible Post. */
data class PoolPageSettlement(
    val postId: Long,
    val pageIndex: Int,
    val totalPosts: Int,
    val completed: Boolean,
)
