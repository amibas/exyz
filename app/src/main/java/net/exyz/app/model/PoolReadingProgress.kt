package net.exyz.app.model

/** The progress event produced when a Pool reader settles on an eligible Post. */
data class PoolPageSettlement(
    val postId: Long,
    val pageIndex: Int,
    val totalPosts: Int,
    val completed: Boolean,
)

/**
 * Converts a settled pager Post into a progress event using the Pool's full ordering and the
 * currently eligible Posts. Hidden, deleted, and unavailable pager slots do not produce events.
 */
fun settlePoolPage(
    orderedPostIds: List<Long>,
    eligiblePostIds: List<Long>,
    settledPostId: Long,
): PoolPageSettlement? {
    val pageIndex = orderedPostIds.indexOf(settledPostId)
    val eligibleIndex = eligiblePostIds.indexOf(settledPostId)
    if (pageIndex < 0 || eligibleIndex < 0 || eligiblePostIds.isEmpty()) return null
    return PoolPageSettlement(
        postId = settledPostId,
        pageIndex = pageIndex,
        totalPosts = eligiblePostIds.size,
        completed = eligibleIndex == eligiblePostIds.lastIndex,
    )
}
