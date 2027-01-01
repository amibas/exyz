package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import net.exyz.app.R
import net.exyz.app.ui.pools.toPoolLocalEvidence
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolPageStatus
import net.exyz.app.model.PoolReadOutcome
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.ReadingProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PoolDetailControllerTest {
    private fun pool(ids: List<Long>, id: Long = 1L) = PoolSummary(
        id = id,
        name = "chapter_one",
        description = "",
        category = "series",
        isActive = true,
        postCount = ids.size.toLong(),
        postIds = ids,
    )

    private fun post(id: Long, rating: String = "s", tags: List<String> = emptyList()) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://example.test/$id.png",
        video = "",
        ext = "png",
        width = 400,
        height = 400,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = emptyList(),
        tags = tags,
        description = "",
        favorited = false,
    )

    @Test
    fun availableDownloadsDoNotReplaceUnresolvedPoolOrder() {
        val summary = pool(emptyList()).copy(postCount = 100, summaryOnly = true)
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { error("offline") })
        controller.open(summary, Site.E621, localPosts = listOf(post(65)))
        val state = controller.state.value
        assertEquals(summary, state.pool)
        assertFalse(state.poolEmpty)
        assertEquals(listOf(65L), state.visiblePosts.map(Post::id))
        assertFalse(state.decision!!.canCompleteSelected)
    }

    @Test
    fun loadsBatchesIncrementallyAndReordersPostsToPoolOrder() {
        val queries = mutableListOf<String>()
        val ids = listOf(5L, 1L, 5L, 2L, 3L, 4L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L)
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                val requested = query.removePrefix("id:").split(",").map(String::toLong)
                requested.reversed().map(::post)
            },
            batchSize = 12,
        )

        controller.open(pool(ids), Site.E621)

        val firstBatch = listOf(5L, 1L, 2L, 3L, 4L, 6L, 7L, 8L, 9L, 10L, 11L, 12L)
        assertEquals(listOf("id:" + firstBatch.joinToString(",")), queries)
        assertEquals(firstBatch, controller.state.value.loadedPosts.map { it.id })
        assertEquals(firstBatch, controller.state.value.visiblePosts.map { it.id })
        assertFalse(controller.state.value.endReached)
        assertFalse(controller.state.value.loading)

        controller.loadMore()

        assertEquals("id:13", queries.last())
        assertEquals(firstBatch + 13L, controller.state.value.loadedPosts.map { it.id })
        assertEquals(firstBatch + 13L, controller.state.value.visiblePosts.map { it.id })
        assertTrue(controller.state.value.endReached)
        assertEquals(2, queries.size)

        controller.loadMore()
        assertEquals(2, queries.size)
    }

    @Test
    fun filtersPostsDynamicallyBySafeModeAndBlacklist() {
        val posts = mapOf(
            1L to post(1, rating = "e", tags = listOf("fox")),
            2L to post(2, rating = "s", tags = listOf("slime")),
            3L to post(3, rating = "s", tags = listOf("fox")),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                query.removePrefix("id:").split(",").map { id -> posts.getValue(id.toLong()) }
            },
        )
        val rules = Blacklist("slime")
        controller.setPolicy(PoolReadingPolicy(safe = true, rules = rules))
        controller.open(pool(listOf(3, 1, 2)), Site.E621)

        assertEquals(listOf(3L, 1L, 2L), controller.state.value.loadedPosts.map { it.id })
        assertEquals(listOf(3L), controller.state.value.visiblePosts.map { it.id })

        controller.setPolicy(PoolReadingPolicy(safe = false, rules = rules))
        assertEquals(listOf(3L, 1L), controller.state.value.visiblePosts.map { it.id })

        controller.setPolicy(PoolReadingPolicy(safe = true, rules = Blacklist("")))
        assertEquals(listOf(3L, 2L), controller.state.value.visiblePosts.map { it.id })

        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist("")))
        assertEquals(listOf(3L, 1L, 2L), controller.state.value.visiblePosts.map { it.id })
    }

    @Test
    fun gridOutcomesKeepPagingAndSelectiveRetryIndependentOfReadability() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val queries = mutableListOf<String>()
        var fail = true
        val controller = PoolDetailController(scope, postBatch { query ->
            queries += query
            when (query) {
                "id:1" -> listOf(post(1, "e"))
                "id:2" -> listOf(post(2))
                else -> if (fail) throw IOException("timeout") else listOf(post(3))
            }
        }, batchSize = 1)
        fun outcome() = controller.state.value.outcome
        val summary = pool(emptyList()).copy(postCount = 3, summaryOnly = true)
        controller.open(summary, Site.E621)
        assertEquals(PoolReadOutcome.LOADING, outcome())
        controller.open(summary, Site.E621, localPosts = emptyList())
        assertEquals(PoolReadOutcome.OFFLINE_UNAVAILABLE, outcome())
        controller.open(pool(emptyList()), Site.E621)
        assertEquals(PoolReadOutcome.EMPTY_POOL, outcome())
        controller.setPolicy(PoolReadingPolicy(true, Blacklist("")))
        controller.open(pool(listOf(1, 2, 3)), Site.E621)
        assertEquals(PoolReadOutcome.FILTERED_ALL, outcome())
        assertTrue(controller.state.value.hasMore)
        controller.loadMore()
        assertEquals(PoolReadOutcome.READY, outcome())
        controller.loadMore()
        assertEquals(PoolReadOutcome.PARTIAL, outcome())
        assertEquals(listOf(2L), controller.state.value.visiblePosts.map(Post::id))
        fail = false
        controller.retry()
        assertEquals(PoolReadOutcome.READY, outcome())
        assertEquals(listOf("id:1", "id:2", "id:3", "id:3"), queries)
        fail = true
        controller.open(pool(listOf(3)), Site.E621)
        assertEquals(PoolReadOutcome.FAILED, outcome())
    }
    @Test
    fun distinguishesEmptyPoolFromFilteredPostsAndAllowsLoadingMore() {
        var emptyCalls = 0
        val empty = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { emptyCalls++; emptyList() },
        )
        empty.open(pool(emptyList()), Site.E621)
        assertTrue(empty.state.value.poolEmpty)
        assertFalse(empty.state.value.filteredEmpty)
        assertTrue(empty.state.value.endReached)
        assertFalse(empty.state.value.loading)
        assertEquals(0, emptyCalls)

        val queries = mutableListOf<String>()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                query.removePrefix("id:").split(",").map { post(it.toLong(), rating = "e").copy(site = Site.BLEP) }
            },
            batchSize = 2,
        )
        controller.setPolicy(PoolReadingPolicy(safe = true, rules = Blacklist("")))
        controller.open(pool(listOf(1, 2, 3, 4)), Site.BLEP)

        assertEquals(listOf(1L, 2L), controller.state.value.loadedPosts.map { it.id })
        assertTrue(controller.state.value.visiblePosts.isEmpty())
        assertTrue(controller.state.value.filteredEmpty)
        assertFalse(controller.state.value.endReached)
        assertTrue(controller.state.value.hasMore)
        assertFalse(controller.state.value.poolEmpty)

        controller.loadMore()

        assertEquals(listOf(1L, 2L, 3L, 4L), controller.state.value.loadedPosts.map { it.id })
        assertTrue(controller.state.value.visiblePosts.isEmpty())
        assertTrue(controller.state.value.filteredEmpty)
        assertTrue(controller.state.value.endReached)
        assertEquals(2, queries.size)

        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist("")))
        assertEquals(listOf(1L, 2L, 3L, 4L), controller.state.value.visiblePosts.map { it.id })
        assertFalse(controller.state.value.filteredEmpty)
    }

    @Test
    fun lateCancellationCannotOverwriteANewerRetry() = runBlocking {
        val releaseCancellation = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val retry = CompletableDeferred<List<Post>>()
        var attempts = 0
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { query ->
            if (query != "id:2") listOf(post(query.removePrefix("id:").toLong()))
            else when (++attempts) {
                1 -> throw IOException("timeout")
                2 -> try {
                    CompletableDeferred<List<Post>>().await()
                } catch (error: CancellationException) {
                    cancelled.complete(Unit)
                    withContext(NonCancellable) { releaseCancellation.await() }
                    throw error
                }
                else -> retry.await()
            }
        }, batchSize = 1)
        controller.open(pool(listOf(1, 2, 3)), Site.E621)
        controller.loadMore()
        controller.retry()
        assertEquals(3L, controller.resolveStart(ReadingProgress(Site.E621, 1, 3, 2, 3, false, 10)))
        assertTrue(cancelled.isCompleted)
        controller.retry()
        releaseCancellation.complete(Unit)
        assertTrue(controller.state.value.loadingMore)
        assertTrue(controller.state.value.appending)
        assertNull(controller.state.value.error)
        controller.retry()
        assertEquals(3, attempts)
        retry.complete(listOf(post(2)))
        assertEquals(listOf(1L, 2L, 3L), controller.state.value.visiblePosts.map(Post::id))
        assertFalse(controller.state.value.loadingMore)
    }

    @Test
    fun readingJumpRestoresInterruptedAppendFailureAndKeepsItsRetryInTheFooter() = runBlocking {
        val queries = mutableListOf<String>()
        val result = CompletableDeferred<List<Post>>()
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { query ->
            queries += query
            if (query == "id:2") {
                if (queries.size == 2) throw IOException("denied")
                result.await()
            } else listOf(post(query.removePrefix("id:").toLong()))
        }, batchSize = 1)
        controller.open(pool(listOf(1, 2, 3)), Site.E621)
        controller.loadMore()
        assertEquals(R.string.denied, controller.state.value.error)
        controller.retry()
        assertTrue(controller.state.value.loadingMore)
        assertTrue(controller.state.value.appending)

        val saved = ReadingProgress(Site.E621, 1, 3, 2, 3, false, 10)
        assertEquals(3L, controller.resolveStart(saved))
        assertFalse(controller.state.value.loadingMore)
        assertEquals(R.string.denied, controller.state.value.error)
        assertTrue(controller.state.value.appending)
        assertEquals(listOf(1L, 3L), controller.state.value.visiblePosts.map(Post::id))

        controller.retry()
        assertNull(controller.state.value.error)
        assertTrue(controller.state.value.loadingMore)
        assertTrue(controller.state.value.appending)
        result.complete(listOf(post(2)))
        assertEquals(listOf("id:1", "id:2", "id:2", "id:3", "id:2"), queries)
        assertEquals(listOf(1L, 2L, 3L), controller.state.value.visiblePosts.map(Post::id))
        assertFalse(controller.state.value.appending)
    }

    @Test
    fun retryingATargetedFailureWithVisiblePostsDoesNotBecomeAnAppend() = runBlocking {
        val result = CompletableDeferred<List<Post>>()
        var fail = true
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { query ->
            if (query == "id:3") {
                if (fail) throw IOException("timeout")
                result.await()
            } else listOf(post(1))
        }, batchSize = 1)
        controller.open(pool(listOf(1, 2, 3)), Site.E621)
        assertNull(controller.resolveStart(ReadingProgress(Site.E621, 1, 3, 2, 3, false, 10)))
        controller.clearStartRecovery()
        assertEquals(R.string.network_error, controller.state.value.error)
        assertFalse(controller.state.value.appending)
        fail = false
        controller.retry()
        assertTrue(controller.state.value.loadingMore)
        assertFalse(controller.state.value.appending)
        result.complete(listOf(post(3)))
        assertEquals(listOf(1L, 3L), controller.state.value.visiblePosts.map(Post::id))
    }

    @Test
    fun retryingADistantTargetLeavesAnEarlierBatchFailureActionable() = runBlocking {
        val queries = mutableListOf<String>()
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { query ->
            queries += query
            if (query != "id:1" && queries.count { it == query } == 1) throw IOException("timeout")
            listOf(post(query.removePrefix("id:").toLong()))
        }, batchSize = 1)
        controller.open(pool(listOf(1, 2, 3)), Site.E621)
        controller.loadMore()
        val saved = ReadingProgress(Site.E621, 1, 3, 2, 3, false, 10)
        assertNull(controller.resolveStart(saved))
        assertEquals(3L, controller.resolveStart(saved, retryUnresolved = true))
        assertTrue(controller.state.value.appending)
        assertEquals(PoolReadOutcome.PARTIAL, controller.state.value.outcome)
        assertEquals(R.string.network_error, controller.state.value.error)
        controller.retry()
        assertEquals(listOf(1L, 2L, 3L), controller.state.value.visiblePosts.map(Post::id))
        assertEquals(listOf("id:1", "id:2", "id:3", "id:3", "id:2"), queries)
        assertEquals(PoolReadOutcome.READY, controller.state.value.outcome)
    }
    @Test
    fun retryRetriesOnlyTheFailedBatchAndPreservesLoadedPosts() {
        val queries = mutableListOf<String>()
        var failSecondBatch = true
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                val ids = query.removePrefix("id:").split(",").map(String::toLong)
                if (ids.contains(3L) && failSecondBatch) {
                    failSecondBatch = false
                    throw IOException("boom")
                }
                ids.reversed().map(::post)
            },
            batchSize = 2,
        )

        controller.open(pool(listOf(1, 2, 3, 4, 5)), Site.E621)
        assertEquals(listOf(1L, 2L), controller.state.value.loadedPosts.map { it.id })
        assertNull(controller.state.value.error)

        controller.loadMore()
        assertEquals(R.string.network_error, controller.state.value.error)
        assertEquals(listOf(1L, 2L), controller.state.value.loadedPosts.map { it.id })
        assertEquals(listOf(1L, 2L), controller.state.value.visiblePosts.map { it.id })
        assertFalse(controller.state.value.endReached)
        val failedQuery = queries.last()

        controller.retry()
        assertNull(controller.state.value.error)
        assertEquals(listOf(1L, 2L, 3L, 4L), controller.state.value.loadedPosts.map { it.id })
        assertEquals(failedQuery, queries.last())
        assertEquals(3, queries.size)
        assertEquals(1, queries.count { it.startsWith("id:1,2") })
        assertFalse(controller.state.value.endReached)

        controller.loadMore()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), controller.state.value.loadedPosts.map { it.id })
        assertTrue(controller.state.value.endReached)
        assertEquals(4, queries.size)
    }

    @Test
    fun cancelsStaleFetchesWhenPoolOrSiteChanges() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val firstResult = CompletableDeferred<List<Post>>()
        val secondResult = CompletableDeferred<List<Post>>()
        var calls = 0
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { _ ->
                calls += 1
                when (calls) {
                    1 -> {
                        firstStarted.complete(Unit)
                        withContext(NonCancellable) { firstResult.await() }
                    }
                    2 -> {
                        secondStarted.complete(Unit)
                        withContext(NonCancellable) { secondResult.await() }
                    }
                    else -> listOf(post(4).copy(site = Site.BLEP), post(3).copy(site = Site.BLEP))
                }
            },
            batchSize = 2,
        )

        controller.open(pool(listOf(1, 2), id = 10), Site.E621)
        assertTrue(firstStarted.isCompleted)

        controller.open(pool(listOf(3, 4), id = 20), Site.E621)
        assertTrue(secondStarted.isCompleted)

        controller.open(pool(listOf(3, 4), id = 20), Site.BLEP)
        assertEquals(20L, controller.state.value.pool?.id)
        assertEquals(Site.BLEP, controller.state.value.site)
        assertEquals(listOf(3L, 4L), controller.state.value.loadedPosts.map { it.id })
        assertFalse(controller.state.value.loading)

        firstResult.complete(listOf(post(1), post(2)))
        secondResult.complete(listOf(post(3), post(4)))
        yield()

        assertEquals(20L, controller.state.value.pool?.id)
        assertEquals(Site.BLEP, controller.state.value.site)
        assertEquals(listOf(3L, 4L), controller.state.value.loadedPosts.map { it.id })
        assertEquals(3, calls)
    }

    @Test
    fun rethrowsCancellationWithoutRecordingBatchError() {
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { throw CancellationException("cancelled") },
        )
        controller.open(pool(listOf(1)), Site.E621)
        assertNull(controller.state.value.error)
        assertTrue(controller.state.value.loadedPosts.isEmpty())
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test
    fun sessionCancellationClearsLoadingAndLoadingMore() {
        val controller = PoolDetailController(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                if (query.contains("3")) throw CancellationException("session changed")
                query.removePrefix("id:").split(",").map { post(it.toLong()) }
            },
            batchSize = 2,
        )
        controller.open(pool(listOf(1, 2, 3, 4)), Site.E621)
        assertEquals(listOf(1L, 2L), controller.state.value.loadedPosts.map { it.id })
        assertFalse(controller.state.value.loading)

        controller.loadMore()
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.loadingMore)
        assertNull(controller.state.value.error)
        assertEquals(listOf(1L, 2L), controller.state.value.loadedPosts.map { it.id })
    }

    @Test
    fun mapsBatchFailureToLocalizedErrorResource() {
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { throw IOException("not_found") },
        )
        controller.open(pool(listOf(1)), Site.E621)
        assertEquals(R.string.not_found, controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }

    @Test
    fun tracksTriStateOmissionsFailuresAndPolicyInsideFrozenOrder() {
        var calls = 0
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                calls++
                val ids = query.removePrefix("id:").split(",").map(String::toLong)
                if (ids.contains(3L)) throw IOException("timeout")
                listOf(
                    post(1L, rating = "s").copy(site = Site.E621, uploaderId = 7L, uploaderName = "authorA"),
                    post(1L, rating = "e").copy(site = Site.E621), // duplicate in response; first must win
                    post(99L, rating = "s").copy(site = Site.E621), // unrequested; must be ignored
                    post(2L, rating = "s").copy(site = Site.BLEP), // wrong site; must be ignored as omitted
                )
            },
            batchSize = 2,
        )
        controller.open(pool(listOf(1L, 2L, 3L, 4L)), Site.E621)
        val afterFirst = controller.state.value
        assertEquals(listOf(1L), afterFirst.loadedPosts.map { it.id })
        assertEquals(PoolReadOutcome.PARTIAL, afterFirst.outcome)
        assertEquals(PoolPageStatus.READABLE, afterFirst.decision?.decisionFor(1L)?.status)
        assertEquals(PoolPageStatus.UNKNOWN, afterFirst.decision?.decisionFor(2L)?.status)
        assertEquals(PoolPageReason.OMITTED_IN_BATCH, afterFirst.decision?.decisionFor(2L)?.reason)

        // Calling open with a reordered Pool preserves the frozen reading-session order.
        val versionBefore = afterFirst.orderVersion
        controller.open(pool(listOf(4L, 3L, 2L, 1L)), Site.E621, keepFrozenOrder = true)
        assertEquals(versionBefore, controller.state.value.orderVersion)
        assertEquals(listOf(1L, 2L, 3L, 4L), controller.state.value.decision?.orderedIds)

        // Policy/revocation changes take effect immediately with zero extra batch fetches.
        val callsBeforePolicy = calls
        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist("username:authorA"), blockAuthors = true))
        assertEquals(PoolPageReason.FILTERED_AUTHOR, controller.state.value.decision?.decisionFor(1L)?.reason)
        assertTrue(controller.state.value.visiblePosts.isEmpty())
        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist(""), revokedIds = setOf(1L)))
        assertEquals(PoolPageReason.REVOKED, controller.state.value.decision?.decisionFor(1L)?.reason)
        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist("")))
        assertEquals(callsBeforePolicy, calls)

        // Later batch failure coexists with already-loaded readable page 1.
        controller.loadMore()
        val afterFail = controller.state.value
        assertEquals(PoolReadOutcome.PARTIAL, afterFail.outcome)
        assertEquals(listOf(1L), afterFail.visiblePosts.map { it.id })
        assertEquals(PoolPageReason.TRANSIENT_FAILURE, afterFail.decision?.decisionFor(3L)?.reason)
        assertEquals(R.string.network_error, afterFail.error)
    }

    @Test
    fun startReadingSearchesPastFilteredFirstBatchAndStopsAtFirstReadableBatch() = runBlocking {
        val queries = mutableListOf<String>()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                query.removePrefix("id:").split(",").map { raw ->
                    val id = raw.toLong()
                    post(id, rating = if (id >= 5L) "s" else "e")
                }
            },
            batchSize = 2,
        )
        controller.setPolicy(PoolReadingPolicy(safe = true, rules = Blacklist("")))
        controller.open(pool((1L..8L).toList()), Site.E621)

        assertTrue(controller.state.value.visiblePosts.isEmpty())
        assertTrue(controller.state.value.filteredEmpty)
        assertTrue(controller.state.value.hasMore)

        val start = controller.resolveStart(progress = null)
        assertEquals(5L, start)
        assertEquals(listOf("id:1,2", "id:3,4", "id:5,6"), queries)
        assertEquals(listOf(5L, 6L), controller.state.value.visiblePosts.map(Post::id))
        assertTrue(controller.state.value.hasMore)
        assertFalse(controller.state.value.resolvingStart)
    }

    @Test
    fun policyTightenedDuringRetryHidesLoadedAndIncomingPagesImmediately() = runBlocking {
        val retry = CompletableDeferred<List<Post>>()
        var attempts = 0
        fun pages(first: Long) = listOf(
            post(first, rating = "e"), post(first + 1, tags = listOf("blocked")),
            post(first + 2).copy(uploaderId = 17), post(first + 3), post(first + 4),
        )
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), batchSize = 5, loadBatch = postBatch {
            when (++attempts) {
                1 -> pages(1)
                2 -> throw IOException("timeout")
                else -> retry.await()
            }
        })
        controller.open(pool((1L..10L).toList()), Site.E621)
        controller.loadMore()
        assertEquals(PoolReadOutcome.PARTIAL, controller.state.value.outcome)
        controller.retry()
        assertTrue(controller.state.value.loadingMore)
        assertEquals((1L..5L).toList(), controller.state.value.visiblePosts.map(Post::id))
        controller.setPolicy(PoolReadingPolicy(
            safe = true, rules = Blacklist("blocked\nuserid:17"), blockAuthors = true, revokedIds = setOf(4, 9),
        ))
        assertEquals(listOf(5L), controller.state.value.visiblePosts.map(Post::id))
        retry.complete(pages(6))
        val ready = controller.state.value
        assertEquals(listOf(5L, 10L), ready.visiblePosts.map(Post::id))
        assertEquals(PoolPageReason.FILTERED_SAFE_MODE, ready.decision?.decisionFor(6)?.reason)
        assertEquals(PoolPageReason.FILTERED_BLACKLIST, ready.decision?.decisionFor(7)?.reason)
        assertEquals(PoolPageReason.FILTERED_AUTHOR, ready.decision?.decisionFor(8)?.reason)
        assertEquals(PoolPageReason.REVOKED, ready.decision?.decisionFor(9)?.reason)
        assertEquals(3, attempts)
        assertNull(ready.error)
    }
    @Test
    fun userRequestedStartCancelsSpeculativeLoadMoreAndPreservesCursor() = runBlocking {
        val batch1Started = CompletableDeferred<Unit>()
        val batch1Canceled = CompletableDeferred<Boolean>()
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PoolDetailController(
            scope,
            loadBatch = postBatch { query ->
                queries += query
                if (query == "id:13,14,15,16,17,18,19,20,21,22,23,24" && !batch1Canceled.isCompleted) {
                    batch1Started.complete(Unit)
                    try {
                        CompletableDeferred<List<Post>>().await()
                    } catch (ce: CancellationException) {
                        batch1Canceled.complete(true)
                        throw ce
                    }
                }
                query.removePrefix("id:").split(",").map { post(it.toLong()) }
            },
            batchSize = 12,
        )
        controller.open(pool((1L..100L).toList()), Site.E621)
        assertEquals((1L..12L).toList(), controller.state.value.visiblePosts.map(Post::id))

        controller.loadMore()
        assertTrue(batch1Started.isCompleted)
        assertTrue(controller.state.value.loadingMore)

        val start = controller.resolveStart(ReadingProgress(Site.E621, 1L, 65L, 64, 100, false, 1L))
        assertEquals(65L, start)
        assertTrue(batch1Canceled.isCompleted)
        assertFalse(controller.state.value.loadingMore)
        assertFalse(controller.state.value.resolvingStart)
        assertEquals("id:61,62,63,64,65,66,67,68,69,70,71,72", queries[2])

        // Sequential cursor stayed at batch 1 (13..24).
        controller.loadMore()
        assertEquals("id:13,14,15,16,17,18,19,20,21,22,23,24", queries.last())
        assertEquals((1L..24L) + (61L..72L), controller.state.value.visiblePosts.map(Post::id))
    }

    @Test
    fun confirmsOmittedResumeTargetAtMostOnceWithoutFanOutAndNeverSkipsUnknownCandidate() = runBlocking {
        val confirmations = mutableListOf<Long>()
        val queries = mutableListOf<String>()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                val ids = query.removePrefix("id:").split(",").map(String::toLong)
                // Omit both 65 and 66; return 67 and all others in the batch.
                ids.filter { it != 65L && it != 66L }.map(::post)
            },
            batchSize = 12,
            confirmSinglePost = { id, _ ->
                confirmations += id
                net.exyz.app.model.PoolOnlineEvidence.ConfirmedAbsent
            },
        )
        controller.open(pool((1L..100L).toList()), Site.E621)
        val progress = ReadingProgress(Site.E621, 1L, 65L, 64, 100, false, 1L)

        val start = controller.resolveStart(progress)
        // Must confirm 65 once, NEVER fan out to 66, and NEVER silently skip unknown 66 to 67.
        assertNull(start)
        assertEquals(listOf(65L), confirmations)
        val recovery = controller.state.value.startDecision
        assertEquals(66L, recovery?.unresolvedTarget?.postId)
        assertEquals(67L, recovery?.alternative?.postId)
        assertEquals(true, controller.state.value.decision?.decisionFor(65L)?.confirmedIndividual)
        assertEquals(false, controller.state.value.decision?.decisionFor(66L)?.confirmedIndividual)
        assertEquals(PoolPageReason.OMITTED_IN_BATCH, controller.state.value.decision?.decisionFor(66L)?.reason)
        assertEquals(67L, controller.resolveStart(progress, retryUnresolved = true))
        assertEquals(listOf(65L, 66L), confirmations)
    }

    @Test
    fun inconclusiveConfirmationKeepsTargetUnknownAndConfirmedUnreadableFallsForwardThenBackward() = runBlocking {
        val confirmations = mutableListOf<Long>()
        var confirmResult: net.exyz.app.model.PoolOnlineEvidence =
            net.exyz.app.model.PoolOnlineEvidence.TransientError("network")
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                val ids = query.removePrefix("id:").split(",").map(String::toLong)
                ids.filter { it != 65L }.map { id ->
                    // Make forward pages 66..72 filtered so fallback checks backward to 64 when confirmed.
                    post(id, rating = if (id in 66L..72L) "e" else "s")
                }
            },
            batchSize = 12,
            confirmSinglePost = { id, _ ->
                confirmations += id
                confirmResult
            },
        )
        controller.setPolicy(PoolReadingPolicy(safe = true, rules = Blacklist("")))
        controller.open(pool((1L..72L).toList()), Site.E621)
        val progress = ReadingProgress(Site.E621, 1L, 65L, 64, 72, false, 1L)

        // First attempt: inconclusive -> stays UNKNOWN(OMITTED_IN_BATCH), does NOT fall back to 64.
        assertNull(controller.resolveStart(progress))
        assertEquals(listOf(65L), confirmations)
        val firstRecovery = controller.state.value.startDecision
        assertEquals(65L, firstRecovery?.unresolvedTarget?.postId)
        assertEquals(64L, firstRecovery?.alternative?.postId)
        assertEquals(PoolPageStatus.UNKNOWN, controller.state.value.decision?.decisionFor(65L)?.status)
        assertEquals(PoolPageReason.OMITTED_IN_BATCH, controller.state.value.decision?.decisionFor(65L)?.reason)

        // Second attempt: confirmed absent -> #48 searches forward (66..72 filtered), then backward to 64.
        confirmResult = net.exyz.app.model.PoolOnlineEvidence.ConfirmedAbsent
        assertEquals(64L, controller.resolveStart(progress))
        assertEquals(listOf(65L, 65L), confirmations)
        assertNull(controller.state.value.startDecision)
    }

    @Test
    fun timeoutOnTargetWithKnownReadableAlternativePreservesPagesAndRetriesOnlyFailedBatch() = runBlocking {
        val queries = mutableListOf<String>()
        var failTarget = true
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = { ids, _ ->
                queries += "id:" + ids.joinToString(",")
                if (65L in ids && failTarget) {
                    PoolBatchFetchResult(
                        postsById = mapOf(66L to post(66L)),
                        failedIds = ids.filter { it != 66L }.toSet(),
                        error = net.exyz.app.data.BridgeException.Network("timeout"),
                    )
                } else {
                    PoolBatchFetchResult(postsById = ids.associateWith(::post))
                }
            },
            batchSize = 12,
        )
        controller.open(pool((1L..100L).toList()), Site.E621)
        val progress = ReadingProgress(Site.E621, 1L, 65L, 64, 100, false, 1L)

        // Page 65 times out while page 66 is known readable: do NOT silently open 66.
        assertNull(controller.resolveStart(progress))
        val recovery = controller.state.value.startDecision
        assertEquals(65L, recovery?.unresolvedTarget?.postId)
        assertEquals(66L, recovery?.alternative?.postId)
        assertFalse(controller.state.value.appending)
        // Already loaded pages 1..12 remain usable.
        assertEquals((1L..12L).toList() + 66L, controller.state.value.visiblePosts.map(Post::id))

        // Tightening policy updates alternative immediately (page 66 filtered -> nearest readable is 12) with zero extra fetch.
        val queriesBeforePolicy = queries.size
        controller.setPolicy(
            PoolReadingPolicy(safe = true, rules = Blacklist("id:66")),
        )
        assertEquals(12L, controller.state.value.startDecision?.alternative?.postId)
        assertEquals(queriesBeforePolicy, queries.size)

        // Relaxing policy restores alternative, and retry retries ONLY batch 61..72 (not 1..12).
        controller.setPolicy(PoolReadingPolicy(safe = false, rules = Blacklist("")))
        assertEquals(66L, controller.state.value.startDecision?.alternative?.postId)
        failTarget = false
        assertEquals(65L, controller.resolveStart(progress, retryUnresolved = true))
        assertNull(controller.state.value.startDecision)
        assertNull(controller.state.value.error)
        assertEquals(1, queries.count { it.startsWith("id:1,2,") })
        assertEquals(2, queries.count { it.startsWith("id:61,62,") })
    }

    @Test
    fun outageOpensOnlyVerifiedPagesAndKeepsTheMissingNeighborRetryable() = runBlocking {
        val record = net.exyz.app.data.DownloadRecord(
            site = Site.E621.id, postId = 65, filename = "65.png", mime = "image/png", sourceUrl = "",
            state = net.exyz.app.data.DownloadState.DONE, localUri = "file:///65.png", rating = "s",
            tags = listOf("comic"), poolId = 1, poolPosition = 4,
        )
        var filePresent = true
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                if (query.startsWith("id:61,")) throw java.net.SocketTimeoutException()
                query.removePrefix("id:").split(",").map { post(it.toLong()) }
            },
            loadLocalEvidence = { ids ->
                if (65L in ids) mapOf(65L to record.toPoolLocalEvidence(filePresent)) else emptyMap()
            },
        )
        controller.open(pool((1L..100L).toList()), Site.E621)
        val saved = ReadingProgress(Site.E621, 1, 65, 64, 100, false, 1)
        assertEquals(65L, controller.resolveStart(saved))
        val target = controller.state.value.decision?.decisionFor(65)
        assertEquals(PoolPageReason.LOCAL_FALLBACK, target?.reason)
        assertEquals(64, target?.page?.slot)
        assertNull(controller.resolveStart(saved.copy(lastPostId = 66, lastPageIndex = 65)))
        val recovery = controller.state.value.startDecision!!
        assertEquals(66L, recovery.unresolvedTarget?.postId)
        assertEquals(65L, recovery.alternative?.postId)
        filePresent = false
        assertNull(controller.resolveStart(saved))
        assertEquals(65L, controller.state.value.startDecision?.unresolvedTarget?.postId)
    }

    @Test
    fun retryAfterAnAccessDenialCannotOpenTheStaleCopyOnTimeout() = runBlocking {
        var error: IOException = net.exyz.app.data.BridgeException.Denied()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { throw error },
            loadLocalEvidence = { mapOf(13L to net.exyz.app.model.PoolLocalEvidence.Complete("s", setOf("comic"))) },
        )
        controller.open(pool(listOf(13L)), Site.E621)
        error = java.net.SocketTimeoutException()
        controller.retry()
        assertNull(controller.resolveStart(ReadingProgress(Site.E621, 1, 13, 0, 1, false, 1)))
        assertEquals(PoolPageReason.ACCESS_DENIED, controller.state.value.decision?.decisionFor(13)?.reason)
    }

    @Test
    fun onlyTemporaryBatchFailuresCanExposeAStoredPage() = runBlocking {
        val copy = net.exyz.app.model.PoolLocalEvidence.Complete("s", setOf("comic"), downloadMetadata = true)
        var failure: Throwable = net.exyz.app.data.BridgeException.PageLimit()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { throw failure },
            loadLocalEvidence = { mapOf(13L to copy) },
        )
        val saved = ReadingProgress(Site.E621, 1, 13, 0, 1, false, 1)
        for (error in listOf(
            net.exyz.app.data.BridgeException.PageLimit(),
            net.exyz.app.data.BridgeException.NotFound(),
            net.exyz.app.data.BridgeException.Denied(),
            net.exyz.app.data.BridgeException.Auth(),
            net.exyz.app.data.BridgeException.Decode("bad data"),
            net.exyz.app.data.BridgeException.BadRequest("bad request"),
            net.exyz.app.data.BridgeException.Unsupported(),
            IllegalArgumentException("invalid"),
        )) {
            failure = error
            controller.close()
            controller.open(pool(listOf(13L)), Site.E621)
            assertNull(error.message, controller.resolveStart(saved))
        }
        for (error in listOf(
            net.exyz.app.data.BridgeException.Limited(429, null),
            net.exyz.app.data.BridgeException.Limited(503, null),
            net.exyz.app.data.BridgeException.Network(),
            java.net.SocketTimeoutException(),
        )) {
            failure = error
            controller.close()
            controller.open(pool(listOf(13L)), Site.E621)
            assertEquals(13L, controller.resolveStart(saved))
        }
    }

    @Test
    fun retryAfterBatchRefusalCanConfirmAnOmittedTargetWithoutSkippingIt() = runBlocking {
        var denied = true
        var confirmations = 0
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            postBatch { if (denied) throw net.exyz.app.data.BridgeException.Denied() else listOf(post(66)) },
            confirmSinglePost = { id, _ ->
                confirmations++
                net.exyz.app.model.PoolOnlineEvidence.Available(post(id))
            },
        )
        controller.open(pool(listOf(65, 66)), Site.E621)
        val saved = ReadingProgress(Site.E621, 1, 65, 0, 2, false, 1)
        assertNull(controller.resolveStart(saved))
        assertEquals(65L, controller.state.value.startDecision?.unresolvedTarget?.postId)
        denied = false
        assertEquals(65L, controller.resolveStart(saved, retryUnresolved = true))
        assertEquals(1, confirmations)
    }

    @Test
    fun singleElementBatchNotFoundAndPageLimitAreNotTreatedAsConfirmedDeletion() = runBlocking {
        var nextError: Throwable = net.exyz.app.data.BridgeException.NotFound()
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { throw nextError },
            batchSize = 1,
        )
        controller.open(pool(listOf(13L)), Site.E621)
        val notFoundDecision = controller.state.value.decision?.decisionFor(13L)
        assertEquals(PoolPageStatus.UNKNOWN, notFoundDecision?.status)
        assertEquals(PoolPageReason.TRANSIENT_FAILURE, notFoundDecision?.reason)
        assertEquals(false, notFoundDecision?.confirmedIndividual)

        nextError = net.exyz.app.data.BridgeException.PageLimit()
        controller.open(pool(listOf(14L)), Site.E621)
        val pageLimitDecision = controller.state.value.decision?.decisionFor(14L)
        assertEquals(PoolPageStatus.UNKNOWN, pageLimitDecision?.status)
        assertEquals(PoolPageReason.TRANSIENT_FAILURE, pageLimitDecision?.reason)
        assertEquals(false, pageLimitDecision?.confirmedIndividual)
    }

    @Test
    fun adjacentPostsStepsInPoolReadingOrder() {
        val posts = listOf(post(3), post(1), post(2))
        assertEquals(null to posts[1], adjacentPosts(posts, 3))
        assertEquals(posts[0] to posts[2], adjacentPosts(posts, 1))
        assertEquals(posts[1] to null, adjacentPosts(posts, 2))
        assertEquals(null to null, adjacentPosts(posts, 99))
    }
}

internal fun postBatch(fetch: suspend (String) -> List<Post>): suspend (List<Long>, Long) -> net.exyz.app.state.PoolBatchFetchResult =
    { ids, _ ->
        val posts = fetch(ids.joinToString(",", prefix = "id:"))
        PoolBatchFetchResult.from(ids, posts, posts.firstOrNull()?.site ?: Site.E621)
    }
