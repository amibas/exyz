package net.exyz.app.model

/** One jump in a frozen order. Recheck the live media binding on IO under the progress write lock. */
internal class PoolPageRequest(
    val order: PoolOrderSnapshot,
    val epoch: Long,
    val page: PoolPageRef,
    val confirmedEnd: () -> Boolean,
    val stillReadable: () -> Boolean,
)

/** The progress event produced when a Pool reader settles on an eligible Post. */
data class PoolPageSettlement(
    val postId: Long,
    val pageIndex: Int,
    val totalPosts: Int,
    val completed: Boolean,
)
