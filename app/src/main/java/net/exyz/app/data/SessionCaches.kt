package net.exyz.app.data

import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post

/** Thread-safe bounded LRU cache scoped to a single active Site session. */
internal class SessionLruCache<K, V>(private val maxEntries: Int) {
    private val entries = object : LinkedHashMap<K, V>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > maxEntries
    }

    fun get(key: K): V? = synchronized(entries) { entries[key] }

    fun put(key: K, value: V) {
        synchronized(entries) { entries[key] = value }
    }

    fun <T> read(block: (Map<K, V>) -> T): T = synchronized(entries) { block(entries) }

    fun mutate(block: (MutableMap<K, V>) -> Unit) {
        synchronized(entries) { block(entries) }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}

/** Bounded LRU cache of hot [Post] values scoped to a single active Site session. */
internal class SessionPostCache(maxEntries: Int = DEFAULT_MAX_POSTS) {
    private val entries = SessionLruCache<Long, Post>(maxEntries)

    // Gallery and library snapshots can arrive after a more recent detail or write.
    private val confirmedScores = SessionLruCache<Long, Int>(maxEntries)

    fun confirmScore(postId: Long, score: Int) = confirmedScores.put(postId, score)

    fun get(postId: Long): Post? {
        val post = entries.get(postId) ?: return null
        val score = confirmedScores.get(postId) ?: return post
        return if (post.score == score) post else post.copy(score = score)
    }

    fun put(post: Post) = entries.put(post.id, post)

    fun remove(postId: Long) = entries.mutate { it.remove(postId) }

    fun putAll(posts: Iterable<Post>) {
        entries.mutate { map ->
            for (post in posts) {
                map[post.id] = post
            }
        }
    }

    fun clear() {
        entries.clear()
        confirmedScores.clear()
    }

    companion object {
        const val DEFAULT_MAX_POSTS = 512
    }
}

/** Bounded LRU cache of hot [PoolSummary] values scoped to a single active Site session. */
internal class SessionPoolCache(maxEntries: Int = DEFAULT_MAX_POOLS) {
    private val entries = SessionLruCache<Long, PoolSummary>(maxEntries)

    fun get(poolId: Long): PoolSummary? = entries.get(poolId)

    fun put(pool: PoolSummary) = entries.put(pool.id, pool)

    fun putAll(pools: Iterable<PoolSummary>) {
        entries.mutate { map ->
            for (pool in pools) {
                map[pool.id] = pool
            }
        }
    }

    fun clear() = entries.clear()

    companion object {
        const val DEFAULT_MAX_POOLS = 128
    }
}
