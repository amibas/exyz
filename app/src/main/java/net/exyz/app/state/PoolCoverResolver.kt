package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.passesContentFilter
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves Pool cover URLs from the leading candidate Posts of each Pool using batched
 * `id:...` searches. Fetched Posts are cached for the lifetime of this resolver so content
 * filter changes can re-evaluate covers without another network request when possible.
 */
internal class PoolCoverResolver(
    private val candidatesPerRound: Int = CANDIDATES_PER_ROUND,
    private val maxCandidatesPerPool: Int = MAX_CANDIDATES_PER_POOL,
    private val batchSize: Int = BATCH_SIZE,
    private val loadPosts: suspend (String) -> List<Post>,
) {
    private val posts = ConcurrentHashMap<Long, Post>()
    private val fetchedIds = ConcurrentHashMap.newKeySet<Long>()

    fun clear() {
        posts.clear()
        fetchedIds.clear()
    }

    suspend fun resolve(
        pools: List<PoolSummary>,
        safe: Boolean,
        rules: Blacklist,
        blockAuthors: Boolean = false,
    ): Map<Long, String?> {
        val attempted = HashSet<Long>()
        while (true) {
            val toFetch = ArrayList<Long>()
            for (pool in pools) {
                if (coveringPost(pool, safe, rules, blockAuthors) != null) continue
                val candidates = pool.postIds.distinct().take(maxCandidatesPerPool)
                val batch = candidates
                    .asSequence()
                    .filter { it !in fetchedIds && it !in attempted }
                    .take(candidatesPerRound)
                    .toList()
                if (batch.isEmpty()) continue
                attempted += batch
                toFetch += batch
            }
            if (toFetch.isEmpty()) break
            var failed = false
            for (chunk in toFetch.distinct().chunked(batchSize)) {
                val loaded = try {
                    loadPosts(chunk.joinToString(",", prefix = "id:"))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                    continue
                }
                currentCoroutineContext().ensureActive()
                for (post in loaded) posts[post.id] = post
                fetchedIds += chunk
            }
            if (failed) break
        }
        return cachedCovers(pools, safe, rules, blockAuthors)
    }

    fun cachedCovers(pools: List<PoolSummary>, safe: Boolean, rules: Blacklist, blockAuthors: Boolean): Map<Long, String?> {
        val covers = LinkedHashMap<Long, String?>()
        for (pool in pools) {
            val cover = coveringPost(pool, safe, rules, blockAuthors)
            if (cover != null || pool.postIds.asSequence().distinct().take(maxCandidatesPerPool).all { it in fetchedIds }) {
                covers[pool.id] = cover
            }
        }
        return covers
    }

    private fun coveringPost(pool: PoolSummary, safe: Boolean, rules: Blacklist, blockAuthors: Boolean): String? {
        val candidates = pool.postIds.distinct().take(maxCandidatesPerPool)
        for (id in candidates) {
            val post = posts[id] ?: continue
            if (!post.passesContentFilter(safe, rules, blockAuthors)) continue
            val url = poolCoverUrl(post) ?: continue
            return url
        }
        return null
    }

    companion object {
        const val BATCH_SIZE = 50
        const val CANDIDATES_PER_ROUND = 4
        const val MAX_CANDIDATES_PER_POOL = 8
    }
}

internal fun poolCoverUrl(post: Post): String? =
    post.preview.ifBlank { post.sample }.ifBlank { post.original }.takeIf { it.isNotBlank() }
