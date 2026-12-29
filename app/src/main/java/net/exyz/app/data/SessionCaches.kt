package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    // A stale gallery, local snapshot or navigation callback can outlive the last detail reader.
    private val revoked = MutableStateFlow<Set<Long>>(emptySet())
    val revokedIds = revoked.asStateFlow()
    // Even after a successful retry, pages started before a denial carry stale metadata.
    private var revocationVersion = 0L
    private val revocationVersions = mutableMapOf<Long, Long>()
    private val writeVersions = mutableMapOf<Long, Long>()
    private val denied = mutableSetOf<Long>()
    private val filtered = mutableMapOf<Long, MutableSet<Post>>()

    fun revocationVersion(): Long = entries.read { revocationVersion }

    fun revokedSince(postId: Long, version: Long): Boolean = entries.read {
        version != revocationVersion && (revocationVersions[postId] ?: 0L) > version
    }

    fun confirmScore(postId: Long, score: Int) = confirmedScores.put(postId, score)

    fun get(postId: Long): Post? {
        val post = entries.get(postId) ?: return null
        val score = confirmedScores.get(postId) ?: return post
        return if (post.score == score) post else post.copy(score = score)
    }

    fun put(post: Post) = entries.mutate { map ->
        if (post.id !in revoked.value && post.id !in revocationVersions) map[post.id] = post
    }

    fun put(post: Post, version: Long) = entries.mutate { map ->
        if (post.id !in revoked.value && (writeVersions[post.id] ?: 0L) <= version) map[post.id] = post
    }

    fun revoke(postId: Long, filteredPost: Post? = null) = entries.mutate { map ->
        map.remove(postId)
        revocationVersions[postId] = ++revocationVersion
        writeVersions[postId] = revocationVersion
        if (filteredPost != null) filtered.getOrPut(postId) { mutableSetOf() }.add(filteredPost) else denied.add(postId)
        if (postId !in revoked.value) revoked.value += postId
    }

    fun allowFiltered(postId: Long, version: Long, permitted: (Post) -> Boolean): Boolean {
        var restored = false
        entries.mutate {
            val evidence = filtered[postId]
            if ((revocationVersions[postId] ?: 0L) <= version && evidence != null &&
                postId !in denied && evidence.all(permitted)) {
                filtered.remove(postId)
                writeVersions[postId] = ++revocationVersion
                revoked.value -= postId
                restored = true
            }
        }
        return restored
    }

    fun newerThan(postId: Long, version: Long): Boolean = entries.read {
        (writeVersions[postId] ?: 0L) > version
    }

    fun acceptDetail(post: Post, version: Long = Long.MAX_VALUE) = entries.mutate { map ->
        if ((writeVersions[post.id] ?: 0L) > version) throw CancellationException("Stale Post confirmation")
        map[post.id] = post
        if (post.id in revoked.value) {
            revocationVersions[post.id] = ++revocationVersion
            writeVersions[post.id] = revocationVersion
        }
        denied.remove(post.id)
        filtered.remove(post.id)
        if (post.id in revoked.value) revoked.value -= post.id
    }

    fun putAll(posts: Iterable<Post>, version: Long = 0L) {
        entries.mutate { map ->
            val blocked = revoked.value
            for (post in posts) {
                if (post.id !in blocked && (writeVersions[post.id] ?: 0L) <= version) map[post.id] = post
            }
        }
    }

    fun clear() {
        entries.mutate { map ->
            map.clear()
            revocationVersions.clear()
            writeVersions.clear()
            denied.clear()
            filtered.clear()
            revocationVersion = 0L
            revoked.value = emptySet()
        }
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
