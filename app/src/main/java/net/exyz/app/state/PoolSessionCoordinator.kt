package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import net.exyz.app.data.BridgeException
import net.exyz.app.data.toPoolOnlineErrorEvidence
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import java.util.concurrent.atomic.AtomicLong

internal enum class PoolQueryKind {
    POOL_SUMMARY,
    POST_BATCH,
    SINGLE_POST,
}

/**
 * Identity for raw metadata singleflight queries inside a single [SiteSession] (A1).
 * Deliberately excludes content policy so safe-mode/blacklist flips reuse raw metadata.
 */
internal data class PoolQueryKey(
    val site: Site,
    val accountEpoch: Long,
    val kind: PoolQueryKind,
    val key: String,
    val poolId: Long? = null,
    val orderVersion: Long? = null,
)

internal data class PoolBatchFetchResult(
    val postsById: Map<Long, Post>,
    val omittedIds: Set<Long> = emptySet(),
    val failedIds: Set<Long> = emptySet(),
    val error: Throwable? = null,
) {
    companion object {
        fun from(ids: List<Long>, posts: List<Post>, site: Site): PoolBatchFetchResult {
            val byId = posts.asReversed().filter { it.site == site && it.id in ids }.associateBy(Post::id)
            return PoolBatchFetchResult(byId, ids.toSet() - byId.keys)
        }
    }

    fun withConfirmation(post: Post) = copy(
        postsById = postsById + (post.id to post),
        omittedIds = omittedIds - post.id,
        failedIds = failedIds - post.id,
    )

    fun failed(id: Long): Boolean = error != null && id !in postsById && id !in omittedIds &&
        (failedIds.isEmpty() || id in failedIds)
}

/**
 * Site-session coordinator owning:
 * - A1 singleflight raw metadata fetches with ref-counted waiter isolation,
 * - C2 post-cache reuse with batched fetch of only missing IDs,
 * - D2 frozen per-reading-session [PoolOrderSnapshot] versions, and
 * - generation/epoch/order guards that discard late responses even when cancel loses the race.
 */
internal class PoolSessionCoordinator(
    private val session: SiteSession,
    private val scope: CoroutineScope,
) {
    private class InFlight(
        val deferred: Deferred<Any?>,
        val cacheVersion: Long,
        var waiters: Int = 0,
        var published: Boolean = false,
    )

    private val lock = Any()
    private val inFlight = HashMap<PoolQueryKey, InFlight>()
    private class Visit(val pool: PoolSummary, val snapshot: PoolOrderSnapshot) {
        val batches = mutableMapOf<List<Long>, PoolBatchFetchResult>()
    }
    private val visits = HashMap<Long, Visit>()
    private val nextOrderVersion = AtomicLong(0L)
    val deniedIds = session.postCache.withheldIds

    fun freezeOrderSnapshot(pool: PoolSummary, forceRefresh: Boolean = false): PoolOrderSnapshot =
        synchronized(lock) {
            val existing = visits[pool.id]?.snapshot
            if (!forceRefresh && existing != null && existing.orderKnown) {
                return existing
            }
            val version = nextOrderVersion.incrementAndGet()
            val snapshot = PoolOrderSnapshot.from(pool, session.site, version)
            visits[pool.id] = Visit(pool, snapshot)
            snapshot
        }

    fun currentOrderSnapshot(poolId: Long): PoolOrderSnapshot? =
        synchronized(lock) { visits[poolId]?.snapshot }

    fun currentOrderVersion(poolId: Long): Long? =
        currentOrderSnapshot(poolId)?.orderVersion

    fun restoreVisit(poolId: Long, seed: (PoolSummary, Map<List<Long>, PoolBatchFetchResult>) -> Unit): Long? =
        synchronized(lock) {
            val visit = visits[poolId]?.takeIf { it.pool.orderKnown } ?: return null
            seed(visit.pool, visit.batches)
            visit.snapshot.orderVersion
        }

    fun clearOrderSnapshot(poolId: Long) {
        synchronized(lock) { visits.remove(poolId) }
    }

    suspend fun loadPoolSummary(
        poolId: Long,
        requestSession: Long = session.epoch.get(),
        forceRefresh: Boolean = false,
    ): PoolSummary {
        if (!forceRefresh) {
            session.poolCache.get(poolId)?.takeIf { it.orderKnown }?.let { return it }
        }
        val auth = session.credentials.get()
        val origin = currentOrderVersion(poolId)
        val key = PoolQueryKey(session.site, requestSession, PoolQueryKind.POOL_SUMMARY, poolId.toString(), poolId, origin)
        return awaitSingleflight(key, requestSession, poolId, origin, publish = { result, _ ->
            result.getOrNull()?.takeIf { it.orderKnown }?.let(session.poolCache::put)
        }) {
            session.galleryGateway.poolSummary(poolId, auth) { requestSession == session.epoch.get() }
        }
    }

    suspend fun loadPosts(
        ids: List<Long>,
        poolId: Long? = null,
        expectedOrderVersion: Long? = null,
        requestSession: Long = session.epoch.get(),
        bypassCache: Boolean = false,
    ): PoolBatchFetchResult {
        val orderedDistinct = ids.distinct()
        if (orderedDistinct.isEmpty()) return PoolBatchFetchResult(emptyMap())
        verifyCurrent(requestSession, poolId, expectedOrderVersion)

        val readVersion = session.postCache.revocationVersion()
        // Re-read after the await. The cache may have rejected this response in favor of newer metadata.
        fun currentPosts(): Map<Long, Post> = buildMap {
            for (id in orderedDistinct) {
                if (id in deniedIds.value || session.postCache.revokedSince(id, readVersion)) continue
                val post = session.postCache.get(id, requireSite = true) ?: continue
                if (post.site == session.site) put(id, post)
            }
        }
        val cached = LinkedHashMap<Long, Post>()
        val missing = ArrayList<Long>()
        val revoked = session.postCache.revokedIds.value
        for (id in orderedDistinct) {
            val hit = if (!bypassCache && id !in revoked && id !in deniedIds.value) {
                session.postCache.get(id, requireSite = true)?.takeIf { it.site == session.site }
            } else {
                null
            }
            if (hit != null) cached[id] = hit else missing += id
        }
        fun rememberBatch(result: PoolBatchFetchResult): PoolBatchFetchResult = synchronized(lock) {
            verifyCurrent(requestSession, poolId, expectedOrderVersion)
            if (expectedOrderVersion != null) visits[poolId]?.batches?.put(orderedDistinct, result)
            result
        }
        if (missing.isEmpty()) return rememberBatch(PoolBatchFetchResult(cached))

        val canonicalMissing = missing.sorted()
        val missingSet = canonicalMissing.toHashSet()
        val auth = session.credentials.get()
        val query = canonicalMissing.joinToString(",", prefix = "id:")
        val key = PoolQueryKey(session.site, requestSession, PoolQueryKind.POST_BATCH, query, poolId, expectedOrderVersion)

        return try {
            awaitSingleflight(key, requestSession, poolId, expectedOrderVersion, publish = { result, cacheVersion ->
                result.onSuccess { matched ->
                    session.postCache.publishBatch(matched.values, missingSet - matched.keys, cacheVersion)
                }.onFailure { error ->
                    if (error.toPoolOnlineErrorEvidence() is PoolOnlineEvidence.AccessDenied) {
                        session.postCache.publishBatch(emptyList(), missingSet, cacheVersion)
                    }
                }
            }) {
                val loaded = session.galleryGateway.search(
                    tags = query,
                    page = 1,
                    limit = maxOf(40, canonicalMissing.size),
                    credentials = auth,
                ) {
                    requestSession == session.epoch.get()
                }
                val matched = LinkedHashMap<Long, Post>()
                for (post in loaded) {
                    if (post.site == session.site && post.id in missingSet) {
                        matched.putIfAbsent(post.id, post)
                    }
                }
                matched
            }
            val merged = currentPosts()
            rememberBatch(PoolBatchFetchResult(merged, omittedIds = orderedDistinct.toSet() - merged.keys))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val retained = currentPosts()
            val failed = orderedDistinct.toSet() - retained.keys
            rememberBatch(PoolBatchFetchResult(retained, failedIds = failed, error = error.takeIf { failed.isNotEmpty() }))
        }
    }

    suspend fun confirmSinglePost(
        postId: Long,
        requestSession: Long = session.epoch.get(),
        poolId: Long? = null,
        expectedOrderVersion: Long? = null,
    ): PoolOnlineEvidence {
        verifyCurrent(requestSession, poolId, expectedOrderVersion)
        val auth = session.credentials.get()
        val key = PoolQueryKey(session.site, requestSession, PoolQueryKind.SINGLE_POST, postId.toString(), poolId, expectedOrderVersion)
        return try {
            val post = awaitSingleflight(key, requestSession, poolId, expectedOrderVersion, publish = { result, cacheVersion ->
                result.onSuccess { confirmed ->
                    session.postCache.acceptDetail(confirmed, cacheVersion)
                    if (expectedOrderVersion != null) {
                        visits[poolId]?.batches?.entries?.forEach { entry ->
                            if (postId in entry.key) entry.setValue(entry.value.withConfirmation(confirmed))
                        }
                    }
                }.onFailure { error ->
                    if (error is BridgeException.Denied || error is BridgeException.NotFound) session.postCache.revoke(postId, version = cacheVersion)
                }
            }) {
                session.galleryGateway.postDetail(postId, auth) {
                    requestSession == session.epoch.get()
                }.post
            }
            PoolOnlineEvidence.Available(post)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            error.toPoolOnlineErrorEvidence(singlePost = true)
        }
    }

    fun clear() {
        val toCancel = synchronized(lock) {
            val copy = inFlight.values.map(InFlight::deferred)
            inFlight.clear()
            visits.clear()
            copy
        }
        toCancel.forEach { it.cancel() }
    }

    private fun verifyCurrent(requestSession: Long, poolId: Long?, expectedOrderVersion: Long?) {
        if (requestSession != session.epoch.get()) {
            throw CancellationException("Stale Site session")
        }
        if (poolId != null && expectedOrderVersion != null && currentOrderVersion(poolId) != expectedOrderVersion) {
            throw CancellationException("Stale Pool order snapshot")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> awaitSingleflight(
        key: PoolQueryKey,
        requestSession: Long,
        poolId: Long?,
        expectedOrderVersion: Long?,
        publish: (Result<T>, Long) -> Unit = { _, _ -> },
        work: suspend () -> T,
    ): T {
        val entry = synchronized(lock) {
            verifyCurrent(requestSession, poolId, expectedOrderVersion)
            val existing = inFlight[key]?.takeIf { it.deferred.isActive }
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                val cacheVersion = session.postCache.beginPoolRequest()
                val deferred = scope.async<Any?> { work() }
                val created = InFlight(deferred, cacheVersion, waiters = 1)
                inFlight[key] = created
                created
            }
        }
        return try {
            val result = runCatching { entry.deferred.await() as T }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            // A shared query can outlive its first caller. Only a current waiter can publish it.
            session.cacheIfCurrent(requestSession) {
                synchronized(lock) {
                    verifyCurrent(requestSession, poolId, expectedOrderVersion)
                    if (!entry.published) {
                        publish(result, entry.cacheVersion)
                        entry.published = true
                    }
                }
            }
            result.getOrThrow()
        } finally {
            var cancelUpstream: Deferred<Any?>? = null
            synchronized(lock) {
                entry.waiters--
                if (entry.waiters <= 0 && inFlight[key] === entry) {
                    inFlight.remove(key)
                    cancelUpstream = entry.deferred
                }
            }
            cancelUpstream?.cancel()
        }
    }
}

internal fun parsePoolIdBatchQuery(query: String): List<Long>? {
    if (!query.startsWith("id:")) return null
    val body = query.removePrefix("id:")
    if (body.isBlank()) return emptyList()
    val ids = ArrayList<Long>()
    for (part in body.split(",")) {
        val parsed = part.trim().toLongOrNull() ?: return null
        ids += parsed
    }
    return ids
}
