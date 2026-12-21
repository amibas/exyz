package net.exyz.app.model

import java.security.MessageDigest

/** Offline-renderable metadata for a Site-scoped Pool bookmark. */
data class PoolBookmark(
    val site: Site,
    val poolId: Long,
    val name: String,
    val description: String,
    val category: String,
    val postCount: Long,
    val coverUrl: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val coverFilterKey: String? = null,
)

internal fun poolCoverFilterKey(safe: Boolean, rules: Blacklist): String {
    val blacklist = if (rules.isEmpty) "" else MessageDigest.getInstance("SHA-256")
        .digest(rules.source.encodeToByteArray()).toHexString()
    return "$safe:$blacklist"
}

internal fun PoolBookmark.filteredCoverUrl(activeFilterKey: String?): String? =
    coverUrl.takeIf { activeFilterKey != null && coverFilterKey == activeFilterKey }

internal fun PoolBookmark.toPoolSummary(postIds: List<Long> = emptyList()) = PoolSummary(
    id = poolId,
    name = name,
    description = description,
    category = category,
    isActive = true,
    postCount = postCount,
    postIds = postIds,
)

internal sealed interface PoolBookmarkProgress {
    data object NotStarted : PoolBookmarkProgress
    data object Completed : PoolBookmarkProgress
    data class InProgress(val page: Int, val total: Long) : PoolBookmarkProgress
}

internal fun PoolBookmark.readingStatus(progress: ReadingProgress?): PoolBookmarkProgress {
    if (progress == null || progress.site != site || progress.poolId != poolId) return PoolBookmarkProgress.NotStarted
    if (progress.completed) return PoolBookmarkProgress.Completed
    val page = progress.lastPageIndex + 1
    return PoolBookmarkProgress.InProgress(page, maxOf(postCount, progress.totalPosts.toLong(), page.toLong()))
}

/** The latest settled page for a Site-scoped Pool. */
data class ReadingProgress(
    val site: Site,
    val poolId: Long,
    val lastPostId: Long?,
    val lastPageIndex: Int,
    val totalPosts: Int,
    val completed: Boolean,
    val updatedAt: Long,
)

/** Resolves a safe page to open after filtering or removing Pool Posts. */
fun resolveResumeTarget(
    orderedPostIds: List<Long>,
    visiblePostIds: List<Long>,
    progress: ReadingProgress?,
): Long? {
    if (visiblePostIds.isEmpty()) return null
    if (progress == null || progress.completed) return visiblePostIds.first()

    val visible = visiblePostIds.toHashSet()
    val savedPostId = progress.lastPostId
    if (savedPostId != null && savedPostId in visible) return savedPostId

    val savedIndex = savedPostId?.let { orderedPostIds.indexOf(it) }
        ?.takeUnless { it < 0 }
        ?: progress.lastPageIndex
    if (savedIndex in orderedPostIds.indices) {
        for (index in (savedIndex + 1) until orderedPostIds.size) {
            val candidate = orderedPostIds[index]
            if (candidate in visible) return candidate
        }
        for (index in (savedIndex - 1) downTo 0) {
            val candidate = orderedPostIds[index]
            if (candidate in visible) return candidate
        }
    }
    return visiblePostIds.first()
}
