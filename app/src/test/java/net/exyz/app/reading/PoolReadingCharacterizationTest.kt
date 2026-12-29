package net.exyz.app.reading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.BridgeException
import net.exyz.app.data.BridgeJson
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMembership
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.WireErrorDto
import net.exyz.app.data.WirePostDto
import net.exyz.app.data.passesContentFilter
import net.exyz.app.data.toDomain
import net.exyz.app.data.withSelections
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.state.PoolDetailController
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.resolveDownloadedPoolPost
import net.exyz.app.ui.pools.resolvePoolBookmarkStart
import net.exyz.app.ui.pools.resolvePoolResumeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Characterizes current production behavior and verified gaps at #149's confirmed seams
 * without modifying production code. Each test records either a preserved invariant or an
 * intentional correction targeted by #156/#157/#158.
 */
class PoolReadingCharacterizationTest {
    @Test
    fun wireFormatCannotExpressDeletedFlagOrBatchOmissionReason() {
        // Rust blep-api and floofgens-api parse `deleted: bool`, but WirePost omits it across JNI.
        val dto = BridgeJson.decodeFromString<WirePostDto>(
            """{"id":42,"rating":"s","tags":["comic"],"deleted":true}""",
        )
        val domain = dto.toDomain(Site.E621)
        assertEquals(42L, domain.id)
        // Domain Post has no deleted/hidden/accessStatus field; omission in search returns empty list.
        val error = BridgeException.from(WireErrorDto("not_found"))
        assertTrue(error is BridgeException.NotFound)
        val denied = BridgeException.from(WireErrorDto("denied"))
        assertTrue(denied is BridgeException.Denied)
        val limited = BridgeException.from(WireErrorDto("limited", httpStatus = 429))
        assertTrue(limited is BridgeException.Limited)
    }

    @Test
    fun characterizesPoolMetadataLoaderPermanentErrorMessageMismatch() = runBlocking {
        // Current defect: PoolMetadataLoader checks `error.message in setOf("auth","denied",...)`,
        // but BridgeException.Denied().message is "Request denied by the Site" (only Auth matches "auth").
        val cases = listOf(
            BridgeException.Auth() to 1,
            BridgeException.Denied() to 2, // retried today; #156/#157 should treat as permanent refusal
            BridgeException.NotFound() to 2, // retried today; should fail immediately as permanent absence
        )
        for ((err, expectedCalls) in cases) {
            var calls = 0
            PoolMetadataLoader.load(ArtworkPool("P", listOf(1L)), loadRelated = {
                calls++
                throw err
            })
            assertEquals(err::class.simpleName, expectedCalls, calls)
        }
    }

    @Test
    fun characterizesBookmarkSummaryConflatedWithEmptyPoolInCurrentController() {
        val summary = PoolSummary(
            id = 10,
            name = "Saved comic",
            description = "",
            category = "series",
            isActive = true,
            postCount = 100,
            postIds = emptyList(), // Bookmark summary lacks ordered Post IDs.
        )
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = { emptyList() })
        controller.open(summary, Site.E621)
        // Current behavior: conflates unknown order with empty Pool (corrected in #157).
        assertTrue(controller.state.value.poolEmpty)
        assertTrue(controller.state.value.endReached)
        // Oracle contract: must remain unresolved LOADING.
        val oracle = PoolReadingOracle(emptyList(), orderKnown = false, declaredCount = 100).read()
        assertEquals(PoolReadingOracle.Outcome.LOADING, oracle.outcome)
    }

    @Test
    fun characterizesBookmarkQuickReadFullSequentialScanAndNoPerPageFallback() = runBlocking {
        val ids = (1L..100L).toList()
        val pool = PoolSummary(7, "Hundred", "", "series", true, 100, ids)
        val progress = ReadingProgress(Site.E621, 7, lastPostId = 65L, lastPageIndex = 64, totalPosts = 100, false, 1)
        val local = listOf(download(poolId = 7, postId = 65L, position = 64))
        val queries = mutableListOf<String>()

        val result = resolvePoolBookmarkStart(pool, local, progress, safe = true, rules = Blacklist("")) { query ->
            queries += query
            val batchIds = query.removePrefix("id:").split(",").map(String::toLong)
            if (65L in batchIds) throw IOException("timeout")
            batchIds.map(::post)
        }

        // Current behavior: scans all 9 batches (retried target batch twice = 10 requests)
        // and skips offline fallback for 65 AND the whole failed batch 61..72, landing on 73!
        assertEquals(10, queries.size)
        assertEquals(AppRoute.PoolReader(7, 73L, offlineOnly = false), result)
        assertFalse(queries.first().contains("65"))

        // Oracle contract: target batch 61..72 requested directly; timeout falls back to eligible local 65.
        val evidence = ids.associateWith { id ->
            when (id) {
                in 1L..12L -> PoolReadingOracle.PageEvidence(online = PoolReadingOracle.OnlineState.AVAILABLE("s"))
                65L -> PoolReadingOracle.PageEvidence(
                    online = PoolReadingOracle.OnlineState.TRANSIENT_ERROR("timeout"),
                    local = PoolReadingOracle.LocalState.COMPLETE("s", setOf("comic"), fileReadable = true),
                )
                else -> PoolReadingOracle.PageEvidence(online = PoolReadingOracle.OnlineState.NOT_LOADED)
            }
        }
        val oracle = PoolReadingOracle(ids, evidenceById = evidence).read(PoolReadingOracle.Mark(65L, 64))
        assertEquals(60 until 72, PoolReadingOracle.batchRangeFor(64, 100))
        assertEquals(PoolReadingOracle.Page(65L, 64), oracle.selected)
        assertEquals(PoolReadingOracle.Reason.LOCAL_FALLBACK, oracle.decisions[64].reason)
    }

    @Test
    fun characterizesCurrentResumeTargetOptimisticallyDeferringUnloadedSavedPost() {
        val ids = (1L..100L).toList()
        val pool = PoolSummary(7, "Hundred", "", "series", true, 100, ids)
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = { q ->
            q.removePrefix("id:").split(",").map { post(it.toLong()) }
        })
        controller.open(pool, Site.E621)
        val progress = ReadingProgress(Site.E621, 7, lastPostId = 65L, lastPageIndex = 64, totalPosts = 100, false, 1)
        // Current behavior: returns 65 even though only 1..12 are loaded.
        assertEquals(65L, resolvePoolResumeTarget(pool, controller.state.value, progress))
        // Oracle contract: keeps 65 unresolved and targets batch 60 until 72.
        val oracle = PoolReadingOracle(
            ids,
            facts = ids.associateWith { if (it <= 12L) PoolReadingOracle.Fact.ONLINE else PoolReadingOracle.Fact.UNKNOWN },
        ).read(PoolReadingOracle.Mark(65L, 64))
        assertNull(oracle.selected)
        assertEquals(PoolReadingOracle.Page(65L, 64), oracle.unresolvedTarget)
        assertEquals(60 until 72, oracle.targetBatch)
    }

    @Test
    fun characterizesBookmarkQuickReadEmptyBatchOmissionAsNull() = runBlocking {
        val pool = PoolSummary(7, "Dup", "", "series", true, 3, listOf(10L, 10L, 13L))
        val progress = ReadingProgress(Site.E621, 7, lastPostId = 10L, lastPageIndex = 0, totalPosts = 3, false, 1)
        // Current behavior: returns null when successful batch omits every ID.
        assertNull(resolvePoolBookmarkStart(pool, emptyList(), progress, true, Blacklist("")) { emptyList() })
        // Oracle contract: omitted IDs stay UNKNOWN with individual confirmation suggested.
        val oracle = PoolReadingOracle(
            listOf(10L, 10L, 13L),
            facts = mapOf(10L to PoolReadingOracle.Fact.OMITTED, 13L to PoolReadingOracle.Fact.OMITTED),
        ).read(PoolReadingOracle.Mark(10L, 0))
        assertEquals(PoolReadingOracle.Outcome.FAILED, oracle.outcome)
        assertEquals(PoolReadingOracle.Status.UNKNOWN, oracle.decisions[0].status)
        assertTrue(PoolReadingOracle.Action.RetryTarget(PoolReadingOracle.Page(10L, 0), individualConfirm = true) in oracle.actions)
    }

    @Test
    fun characterizesDownloadMetadataFilterAndSharedPoolPositions() {
        val legacyNoMeta = download(poolId = 1, postId = 5, position = 0).copy(rating = null, tags = emptyList())
        assertFalse(legacyNoMeta.passesContentFilter(safeOnly = true, rules = Blacklist("")))
        assertFalse(legacyNoMeta.passesContentFilter(safeOnly = false, rules = Blacklist("wolf")))
        assertTrue(legacyNoMeta.passesContentFilter(safeOnly = false, rules = Blacklist("")))

        // Shared Post retains independent original positions across two Pools (#138/#139 compatibility).
        val shared = download(poolId = 10, postId = 99, position = 29).withSelections(
            standalone = false,
            memberships = listOf(
                PoolMembership(10, "A", poolPosition = 29, poolPostCount = 100),
                PoolMembership(20, "B", poolPosition = 0, poolPostCount = 5),
            ),
        )
        val inA = downloadedPoolRecords(listOf(shared), Site.E621, 10)
        val inB = downloadedPoolRecords(listOf(shared), Site.E621, 20)
        assertEquals(29, inA.single().poolPosition)
        assertEquals(0, inB.single().poolPosition)
        assertEquals(99L, resolveDownloadedPoolPost(inA, null, true, Blacklist("")))
        assertEquals(99L, resolveDownloadedPoolPost(inB, null, true, Blacklist("")))
    }

    @Test
    fun characterizesConnectionRequestsCachingCancellationFailure() = runBlocking {
        val cache = ArtworkConnectionsCache(CoroutineScope(Dispatchers.Unconfined))
        var calls = 0
        try {
            cache.searches.await("id:1,2", {
                calls++
                throw CancellationException("caller left")
            })
        } catch (_: CancellationException) {
            // expected
        }
        // Current defect: cancellation failure stays stored unless caller passes retry = true.
        val cached = cache.searches["id:1,2"]
        assertTrue(cached != null && cached.isFailure)
        val repeated = cache.searches.await("id:1,2", {
            calls++
            listOf(post(1), post(2))
        })
        assertTrue(repeated.isFailure)
        assertEquals(1, calls)
    }

    private fun post(id: Long) = Post(
        id = id, preview = "", sample = "", original = "https://example.test/$id.png", video = "",
        ext = "png", width = 100, height = 100, score = 0, favorites = 0, rating = "s",
        artists = emptyList(), tags = listOf("comic"), description = "", favorited = false, site = Site.E621,
    )

    private fun download(poolId: Long, postId: Long, position: Int) = DownloadRecord(
        site = Site.E621.id, postId = postId, filename = "$postId.png", mime = "image/png",
        sourceUrl = "https://example.test/$postId.png", rating = "s", tags = listOf("comic"),
        poolId = poolId, poolPosition = position, state = DownloadState.DONE,
        localUri = "file:///local/$postId.png",
    )
}
