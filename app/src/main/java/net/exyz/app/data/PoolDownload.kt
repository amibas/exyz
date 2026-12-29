package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter

internal data class PoolDownloadFeedback(
    val messageRes: Int,
    val args: List<Any> = emptyList(),
    val quantity: Int? = null,
)

internal data class PoolDownloadReady(
    val poolId: Long,
    val pool: ArtworkPool,
    val posts: List<Post>,
    val failedCount: Int,
)

internal sealed interface PoolDownloadPreparation {
    data class Ready(val ready: PoolDownloadReady) : PoolDownloadPreparation
    data class Failed(val feedback: PoolDownloadFeedback) : PoolDownloadPreparation
}

internal object PoolDownloads {
    private fun contentFilter(safe: Boolean, rules: Blacklist, blockAuthors: Boolean): (Post) -> Boolean =
        { post -> post.passesContentFilter(safe, rules, blockAuthors) }

    /**
     * Prepares a whole-Pool download from [knownPool] when it already carries Post IDs, otherwise
     * resolves the Pool through [loadPool]. Posts are loaded via [PoolMetadataLoader] and filtered
     * by the active safe mode and blacklist.
     */
    suspend fun prepare(
        poolId: Long,
        knownPool: ArtworkPool?,
        loadPool: suspend (Long) -> ArtworkPool?,
        loadRelated: suspend (String) -> List<Post>,
        safe: Boolean,
        rules: Blacklist,
        blockAuthors: Boolean = false,
    ): PoolDownloadPreparation {
        val pool = if (knownPool != null && knownPool.postIds.isNotEmpty()) {
            knownPool
        } else {
            try {
                loadPool(poolId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return PoolDownloadPreparation.Failed(
                PoolDownloadFeedback(R.string.download_pool_load_failed),
            )
        }
        val loaded = try {
            PoolMetadataLoader.load(pool, loadRelated, contentFilter(safe, rules, blockAuthors))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return PoolDownloadPreparation.Failed(PoolDownloadFeedback(R.string.download_pool_load_failed))
        }
        if (loaded.posts.isEmpty()) {
            val failed = loaded.failedCount
            return PoolDownloadPreparation.Failed(
                if (failed > 0) {
                    PoolDownloadFeedback(R.plurals.download_pool_metadata_failed, listOf(failed), quantity = failed)
                } else {
                    PoolDownloadFeedback(R.string.download_pool_empty)
                },
            )
        }
        return PoolDownloadPreparation.Ready(
            PoolDownloadReady(
                poolId = poolId,
                pool = pool,
                posts = loaded.posts,
                failedCount = loaded.failedCount,
            ),
        )
    }

    fun queuedFeedback(ready: PoolDownloadReady, permissionGranted: Boolean, result: PoolStartResult): PoolDownloadFeedback = when {
        !permissionGranted && result.denied > 0 -> PoolDownloadFeedback(
            R.string.download_pool_permission_denied,
            listOf(result.queued, result.reused, result.denied, ready.failedCount),
        )
        ready.failedCount > 0 -> PoolDownloadFeedback(
            R.plurals.download_pool_metadata_warning,
            listOf(ready.failedCount, result.queued, result.reused),
            quantity = ready.failedCount,
        )
        !permissionGranted && result.queued == 0 && result.reused == 0 -> PoolDownloadFeedback(R.string.download_permission)
        result.reused > 0 -> PoolDownloadFeedback(R.string.download_pool_reused, listOf(result.queued, result.reused))
        else -> PoolDownloadFeedback(R.plurals.download_pool_queued, listOf(result.queued), quantity = result.queued)
    }
}
