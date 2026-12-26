package net.exyz.app.data

import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post

/** Bounded LRU cache of hot [Post] values scoped to a single active Site session. */
internal class SessionPostCache(private val maxEntries: Int = DEFAULT_MAX_POSTS) {
    private val entries = object : LinkedHashMap<Long, Post>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Post>?) = size > maxEntries
    }

    fun get(postId: Long): Post? = synchronized(entries) { entries[postId] }

    fun put(post: Post) {
        synchronized(entries) { entries[post.id] = post }
    }

    fun putAll(posts: Iterable<Post>) {
        synchronized(entries) {
            for (post in posts) {
                entries[post.id] = post
            }
        }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    companion object {
        const val DEFAULT_MAX_POSTS = 512
    }
}

/** Bounded LRU cache of hot [PoolSummary] values scoped to a single active Site session. */
internal class SessionPoolCache(private val maxEntries: Int = DEFAULT_MAX_POOLS) {
    private val entries = object : LinkedHashMap<Long, PoolSummary>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, PoolSummary>?) = size > maxEntries
    }

    fun get(poolId: Long): PoolSummary? = synchronized(entries) { entries[poolId] }

    fun put(pool: PoolSummary) {
        synchronized(entries) { entries[pool.id] = pool }
    }

    fun putAll(pools: Iterable<PoolSummary>) {
        synchronized(entries) {
            for (pool in pools) {
                entries[pool.id] = pool
            }
        }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    companion object {
        const val DEFAULT_MAX_POOLS = 128
    }
}
