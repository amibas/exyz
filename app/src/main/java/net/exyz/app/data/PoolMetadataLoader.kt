package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import net.exyz.app.model.Post
import java.io.IOException

internal data class PoolMetadataLoadResult(
    val posts: List<Post>,
    val failedCount: Int,
    val loadedBatchCount: Int,
)

internal object PoolMetadataLoader {
    const val BATCH_SIZE = 12
    private const val BATCH_ATTEMPTS = 2
    /**
     * Loads the Pool's Posts in Pool order, retrying transient metadata fetch failures once.
     * [PoolMetadataLoadResult.failedCount] counts Post IDs that could not be fetched at all.
     */
    suspend fun load(
        pool: ArtworkPool,
        loadRelated: suspend (String) -> List<Post>,
        accept: (Post) -> Boolean = { true },
    ): PoolMetadataLoadResult {
        val byId = LinkedHashMap<Long, Post>()
        var loadedBatchCount = 0
        for (batch in pool.postIds.distinct().chunked(BATCH_SIZE)) {
            val requested = batch.toHashSet()
            val query = batch.joinToString(",", prefix = "id:")
            for (attempt in 0 until BATCH_ATTEMPTS) {
                try {
                    for (item in loadRelated(query)) {
                        if (item.id in requested) byId.putIfAbsent(item.id, item)
                    }
                    loadedBatchCount++
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (error !is IOException || error.isPermanentBridgeError()) break
                }
            }
        }
        val seen = HashSet<Long>()
        val posts = buildList {
            for (id in pool.postIds) {
                if (!seen.add(id)) continue
                val post = byId[id] ?: continue
                if (accept(post)) add(post)
            }
        }
        val failedCount = pool.postIds.distinct().count { it !in byId }
        return PoolMetadataLoadResult(posts, failedCount, loadedBatchCount)
    }
}
