package net.exyz.app.ui.pools

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.resolveResumeTarget
import net.exyz.app.ui.downloads.passesContentFilter

internal fun downloadedPoolRecords(records: Collection<DownloadRecord>, site: Site, poolId: Long): List<DownloadRecord> =
    records.filter { it.site == site.id && it.poolId == poolId }
        .sortedWith(compareBy<DownloadRecord> { it.poolPosition ?: Int.MAX_VALUE }.thenBy { it.createdAt })

internal fun DownloadRecord.isReadablePoolPage(safe: Boolean, rules: Blacklist): Boolean =
    state == DownloadState.DONE && !localUri.isNullOrBlank() && passesContentFilter(safe, rules)

internal suspend fun resolvePoolBookmarkStart(
    pool: PoolSummary?,
    downloads: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    loadPosts: suspend (String) -> List<Post>,
): Long? {
    val ordered = pool?.postIds ?: downloads.map { it.postId }
    if (pool != null) {
        val loaded = PoolMetadataLoader.load(pool.toArtworkPool(), loadPosts) { post ->
            (!safe || post.rating == "s") && !rules.hides(post)
        }
        if (loaded.failedCount < ordered.size || ordered.isEmpty()) {
            return resolveResumeTarget(ordered, loaded.posts.map { it.id }, progress)
        }
    }
    val localIds = downloads.asSequence().filter { it.isReadablePoolPage(safe, rules) }.map { it.postId }.toHashSet()
    return resolveResumeTarget(ordered, ordered.filter { it in localIds }, progress)
}
