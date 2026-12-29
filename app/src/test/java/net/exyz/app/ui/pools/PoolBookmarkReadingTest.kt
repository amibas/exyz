package net.exyz.app.ui.pools

import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.model.PoolReadingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMembership
import net.exyz.app.data.withSelections
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolPageStatus
import net.exyz.app.model.PoolReadingDecision
import net.exyz.app.state.postBatch
import net.exyz.app.state.PoolDetailController
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class PoolBookmarkReadingTest {
    private val pool = PoolSummary(42, "comic", "", "series", true, 4, listOf(10, 11, 12, 13))
    private val progress = ReadingProgress(Site.E621, 42, 11, 1, 4, false, 100)
    private val rules = Blacklist("blocked")

    @Test
    fun detailAndQuickReadAgreeOnPage65AcrossOmissionsFiltersAndOutages() = runBlocking {
        val hundred = pool.copy(postCount = 100, postIds = (1L..100L).toList())
        val saved = progress.copy(lastPostId = 65, lastPageIndex = 64, totalPosts = 100)
        val copy = download(65, 64).copy(poolPostCount = 100)
        val targetBatch = (61L..72L).toList()
        suspend fun checkCase(
            expected: Long?,
            reason: PoolPageReason,
            confirmation: PoolOnlineEvidence? = null,
            hidden: LongRange = LongRange.EMPTY,
            timeout: Boolean = false,
        ) {
            val batches = mutableListOf<List<Long>>()
            val singles = mutableListOf<Long>()
            fun fetch(ids: List<Long>): List<Post> {
                batches += ids
                if (timeout && 65L in ids) throw java.net.SocketTimeoutException()
                return ids.reversed().filterNot { it == 65L && confirmation != null }
                    .map { post(it, rating = if (it in hidden) "e" else "s") }
            }
            fun confirm(id: Long): PoolOnlineEvidence {
                singles += id
                return requireNotNull(confirmation)
            }
            fun verify(start: Long?, decision: PoolReadingDecision) {
                assertEquals(reason.name, expected, start)
                assertEquals(reason, decision.decisionFor(65)?.reason)
                assertEquals(64, decision.decisionFor(65)?.page?.slot)
                assertEquals(if (confirmation == null) emptyList<Long>() else listOf(65L), singles)
                assertEquals(targetBatch, batches.first())
                if (expected == 64L) assertEquals(listOf(61L, 73L, 85L, 97L), batches.map { it.first() })
                else assertEquals(1, batches.size)
                if (expected == null) {
                    assertEquals(PoolPageStatus.UNKNOWN, decision.decisionFor(65)?.status)
                    assertEquals(65L, decision.unresolvedTarget?.postId)
                    assertEquals(66L, decision.alternative?.postId)
                }
            }
            val detail = PoolDetailController(
                CoroutineScope(Dispatchers.Unconfined),
                loadBatch = postBatch { fetch(it.removePrefix("id:").split(',').map(String::toLong)) },
                confirmSinglePost = { id, _ -> confirm(id) },
                loadLocalEvidence = { mapOf(65L to copy.toPoolLocalEvidence(true)) },
            )
            detail.setPolicy(PoolReadingPolicy(true, rules))
            detail.open(hundred, Site.E621)
            assertEquals((1L..12L).toList(), detail.state.value.visiblePosts.map(Post::id))
            batches.clear()
            val start = detail.resolveStart(saved)
            verify(start, (detail.state.value.startDecision ?: detail.state.value.decision)!!)
            batches.clear()
            singles.clear()
            lateinit var decision: PoolReadingDecision
            val quick = resolvePoolBookmarkStart(
                hundred, listOf(copy), saved, PoolReadingPolicy(true, rules), confirmSinglePost = ::confirm,
                onDecision = { decision = it }, loadBatch = { PoolBatchFetchResult.from(it, fetch(it), Site.E621) },
            )
            verify(quick?.startPostId, decision)
        }
        checkCase(65, PoolPageReason.ONLINE_MEDIA)
        checkCase(65, PoolPageReason.ONLINE_MEDIA, PoolOnlineEvidence.Available(post(65)))
        checkCase(null, PoolPageReason.OMITTED_IN_BATCH, PoolOnlineEvidence.TransientError("timeout"))
        checkCase(66, PoolPageReason.ACCESS_DENIED, PoolOnlineEvidence.AccessDenied())
        checkCase(66, PoolPageReason.CONFIRMED_ABSENT, PoolOnlineEvidence.ConfirmedAbsent)
        checkCase(66, PoolPageReason.FILTERED_SAFE_MODE, hidden = 65L..65L)
        checkCase(64, PoolPageReason.FILTERED_SAFE_MODE, hidden = 65L..100L)
        checkCase(65, PoolPageReason.LOCAL_FALLBACK, timeout = true)
    }
    @Test
    fun refusedBatchLeavesTheSavedPageUnresolvedWithAnExplicitAlternative() = runBlocking {
        var decision: PoolReadingDecision? = null
        val opened = resolvePoolBookmarkStart(
            pool, listOf(download(11, 1)), progress, PoolReadingPolicy(true, rules),
            displayUri = { error("Refusal prohibits the local copy") },
            onDecision = { decision = it },
            loadBatch = {
                PoolBatchFetchResult(
                    mapOf(12L to post(12)), failedIds = setOf(10, 11, 13), error = net.exyz.app.data.BridgeException.Denied(),
                )
            },
        )
        assertNull(opened)
        assertEquals(11L, decision?.unresolvedTarget?.postId)
        assertEquals(12L, decision?.alternative?.postId)
    }

    @Test
    fun mediaLessPostCannotWinResumeOrBeOfferedAsAnAlternative() = runBlocking {
        val missing = post(11).copy(preview = "", sample = "", original = "", video = "")
        val valid = post(12).copy(preview = "https://example.test/12.png")
        val opened = resolvePoolBookmarkStart(pool, emptyList(), progress, PoolReadingPolicy(true, rules)) { PoolBatchFetchResult.from(it, listOf(missing, valid), Site.E621) }
        assertEquals(12L, opened?.startPostId)
    }

    @Test
    fun successfulSummaryWithoutAnOrderCannotSelectTheDownloadedSubset() = runBlocking {
        var decision: PoolReadingDecision? = null
        val summary = pool.copy(postIds = emptyList(), summaryOnly = true)
        val route = resolvePoolBookmarkStart(
            summary, listOf(download(11, 1)), progress, PoolReadingPolicy(true, rules),
            onDecision = { decision = it }, displayUri = { error("An unresolved order cannot authorize offline reading") },
        ) { error("No batch without an order") }
        assertNull(route)
        assertEquals(net.exyz.app.model.PoolReadOutcome.LOADING, decision?.outcome)
    }

    @Test
    fun quickReadRequestsOnlyTheSavedBatchAndStopsAtTheFirstPermittedPost() = runBlocking {
        val hundred = pool.copy(postCount = 100, postIds = (1L..100L).toList())
        val saved = progress.copy(lastPostId = 65, lastPageIndex = 64, totalPosts = 100)
        val requests = mutableListOf<List<Long>>()
        val start = resolvePoolBookmarkStart(hundred, emptyList(), saved, PoolReadingPolicy(true, rules)) { ids ->
            requests += ids
            PoolBatchFetchResult.from(ids, ids.reversed().map(::post), Site.E621)
        }
        assertEquals(AppRoute.PoolReader(42, 65), start)
        assertEquals(listOf((61L..72L).toList()), requests)
    }

    @Test
    fun quickReadMovesPastTheSavedPageWhenItIsHidden() = runBlocking {
        val posts = listOf(post(10), post(11, rating = "e"), post(12, tags = listOf("blocked")), post(13))
        val start = resolvePoolBookmarkStart(pool, emptyList(), progress, PoolReadingPolicy(true, rules)) { PoolBatchFetchResult.from(it, posts, Site.E621) }
        assertEquals(AppRoute.PoolReader(42, 13), start)
        assertEquals(10L, resolvePoolBookmarkStart(pool, emptyList(), progress.copy(completed = true), PoolReadingPolicy(true, rules)) { PoolBatchFetchResult.from(it, posts, Site.E621) }?.startPostId)
    }

    @Test
    fun quickReadUsesOnlyCompletedEligibleDownloadsForTheActiveSiteWhenOffline() = runBlocking {
        val records = listOf(
            download(13, 3),
            download(10, 0),
            download(11, 1).copy(state = DownloadState.DOWNLOADING),
            download(12, 2).copy(tags = listOf("blocked")),
            download(11, 1).copy(site = Site.BLEP.id),
        )
        val local = downloadedPoolRecords(records, Site.E621, pool.id)
        val expected = AppRoute.PoolReader(42, 13, offlineOnly = true)
        assertEquals(expected, resolvePoolBookmarkStart(null, local, progress, PoolReadingPolicy(true, rules)) { error("Offline") })
        // With a known order the incomplete target stays retryable even when the entire batch fails.
        var decision: net.exyz.app.model.PoolReadingDecision? = null
        assertNull(resolvePoolBookmarkStart(pool, local, progress, PoolReadingPolicy(true, rules), onDecision = { decision = it }) {
            throw IOException("Offline")
        })
        assertEquals(11L, decision?.unresolvedTarget?.postId)
        assertEquals(13L, decision?.alternative?.postId)
        assertEquals(10L, resolvePoolBookmarkStart(null, local, null, PoolReadingPolicy(true, rules)) { error("Offline") }?.startPostId)
    }

    @Test
    fun offlineBookmarkSkipsMissingFileAtSavedPosition() = runBlocking {
        val start = resolvePoolBookmarkStart(
            null, listOf(download(11, 1), download(13, 3)), progress, PoolReadingPolicy(true, rules),
            displayUri = { record -> record.localUri.takeIf { record.postId == 13L } },
        ) { error("Offline") }
        assertEquals(AppRoute.PoolReader(42, 13, offlineOnly = true), start)
    }

    @Test
    fun offlineBookmarksUseTheSelectedPoolsPositionAndSkipHiddenSharedPages() = runBlocking {
        val shared = download(12, 1).copy(tags = listOf("shared")).withSelections(
            standalone = true,
            memberships = listOf(PoolMembership(42, "A", 1, 3), PoolMembership(43, "B", 0, 2)),
        )
        val records = listOf(
            download(14, 1).withSelections(false, listOf(PoolMembership(43, "B", 1, 2))),
            shared, download(13, 2), download(11, 0),
        )
        val a = downloadedPoolRecords(records, Site.E621, 42)
        val b = downloadedPoolRecords(records, Site.E621, 43)
        assertEquals(listOf(11L, 12L, 13L), a.map { it.postId })
        assertEquals(listOf(12L, 14L), b.map { it.postId })
        val saved = progress.copy(lastPostId = 12, totalPosts = 3)
        assertEquals(AppRoute.PoolReader(42, 12, true), resolvePoolBookmarkStart(null, a, saved, PoolReadingPolicy(true, rules)) { error("Offline") })
        assertEquals(AppRoute.PoolReader(43, 12, true), resolvePoolBookmarkStart(null, b, null, PoolReadingPolicy(true, rules)) { error("Offline") })
        assertEquals(14L, resolvePoolBookmarkStart(null, b, null, PoolReadingPolicy(true, Blacklist("shared"))) { error("Offline") }?.startPostId)
    }

    @Test
    fun filteredOnlineMetadataTakesPrecedenceOverAnOlderDownload() = runBlocking {
        val onlyPage = pool.copy(postCount = 1, postIds = listOf(10))
        val start = resolvePoolBookmarkStart(onlyPage, listOf(download(10, 0)), null, PoolReadingPolicy(true, rules)) {
            PoolBatchFetchResult.from(it, listOf(post(10, rating = "e")), Site.E621)
        }
        assertNull(start)
    }

    @Test
    fun duplicateIdsStillAllowOfflineFallbackAfterAllRequestsFail() = runBlocking {
        val duplicate = pool.copy(postIds = listOf(10, 10, 13))
        val records = listOf(download(10, 0), download(13, 3))
        assertEquals(13L, resolvePoolBookmarkStart(duplicate, records, progress, PoolReadingPolicy(true, rules)) { throw IOException("Offline") }?.startPostId)
        assertNull(resolvePoolBookmarkStart(duplicate, records, progress, PoolReadingPolicy(true, rules)) { PoolBatchFetchResult.from(it, emptyList(), Site.E621) })
    }

    @Test
    fun onlineProgressChoosesTheNextOriginalOfflinePosition() = runBlocking {
        val records = listOf(download(10, 0), download(12, 4), download(13, 8))
        val savedOnline = progress.copy(lastPostId = 99, lastPageIndex = 5)
        assertEquals(13L, resolvePoolBookmarkStart(null, records, savedOnline, PoolReadingPolicy(true, rules)) { error("Offline") }?.startPostId)
    }

    @Test
    fun quickReadConfirmsOmittedTargetOnceAndWithholdsLocalCopyWhenInconclusive() = runBlocking {
        val confirmations = mutableListOf<Long>()
        val targetPool = pool.copy(postIds = listOf(10L, 11L, 12L, 13L))
        val local = listOf(download(11L, 1))
        var recorded: net.exyz.app.model.PoolReadingDecision? = null

        val inconclusive = resolvePoolBookmarkStart(
            pool = targetPool,
            downloads = local,
            progress = progress,
            PoolReadingPolicy(true, rules),
            confirmSinglePost = { id ->
                confirmations += id
                net.exyz.app.model.PoolOnlineEvidence.TransientError("timeout")
            },
            onDecision = { recorded = it },
        ) {
            PoolBatchFetchResult.from(it, listOf(post(10L), post(13L)), Site.E621) // omits 11 and 12
        }
        assertNull(inconclusive)
        assertEquals(listOf(11L), confirmations)
        assertEquals(11L, recorded?.unresolvedTarget?.postId)
        assertEquals(13L, recorded?.alternative?.postId)
        assertEquals(
            net.exyz.app.model.PoolPageStatus.UNKNOWN,
            recorded?.decisionFor(11L)?.status,
        )

        // When confirmation returns ConfirmedAbsent, #48 stops at unknown omitted 12 without fanning out.
        confirmations.clear()
        val afterAbsent = resolvePoolBookmarkStart(
            pool = targetPool,
            downloads = local,
            progress = progress,
            PoolReadingPolicy(true, rules),
            confirmSinglePost = { id ->
                confirmations += id
                net.exyz.app.model.PoolOnlineEvidence.ConfirmedAbsent
            },
            onDecision = { recorded = it },
        ) {
            PoolBatchFetchResult.from(it, listOf(post(10L), post(13L)), Site.E621) // omits 11 and 12
        }
        assertNull(afterAbsent)
        assertEquals(listOf(11L), confirmations)
        assertEquals(12L, recorded?.unresolvedTarget?.postId)
        assertEquals(13L, recorded?.alternative?.postId)
    }

    @Test
    fun quickReadDoesNotSilentlyAdvancePastTimeoutWhenAnotherPageIsKnownReadable() = runBlocking {
        val targetPool = pool.copy(postCount = 100, postIds = (1L..100L).toList())
        val targetProgress = progress.copy(lastPostId = 65L, lastPageIndex = 64, totalPosts = 100)
        var recorded: net.exyz.app.model.PoolReadingDecision? = null
        val start = resolvePoolBookmarkStart(
            pool = targetPool,
            downloads = listOf(download(66L, 65)),
            progress = targetProgress,
            PoolReadingPolicy(true, rules),
            onDecision = { recorded = it },
        ) {
            throw IOException("timeout")
        }
        assertNull(start)
        assertEquals(65L, recorded?.unresolvedTarget?.postId)
        assertEquals(66L, recorded?.alternative?.postId)
    }

    @Test
    fun outageCannotExposeDeniedOrInsufficientDownloadsEvenWhenAnotherPageIsReadable() = runBlocking {
        val target = download(11, 1)
        val neighbor = download(12, 2)
        val blocked = listOf(
            target.copy(rating = "e"), target.copy(rating = null), target.copy(tags = emptyList()),
            target.copy(tags = listOf("blocked")), target.copy(site = Site.BLEP.id),
        )
        for (record in blocked) {
            assertNull(resolvePoolBookmarkStart(pool, listOf(record, neighbor), progress, PoolReadingPolicy(true, rules)) {
                throw IOException("timeout")
            })
        }
        assertNull(resolvePoolBookmarkStart(pool, listOf(target), progress, PoolReadingPolicy(true, rules), displayUri = { null }) {
            throw IOException("timeout")
        })
        assertNull(resolvePoolBookmarkStart(pool, listOf(target), progress, PoolReadingPolicy(true, Blacklist("score:>5"))) {
            throw IOException("timeout")
        })
        assertNull(resolvePoolBookmarkStart(pool, listOf(target), progress, PoolReadingPolicy(true, Blacklist("userid:77"), blockAuthors = true)) {
            throw IOException("timeout")
        })
        assertNull(resolvePoolBookmarkStart(pool, listOf(target), progress, PoolReadingPolicy(true, rules, deniedIds = setOf(11))) {
            throw IOException("timeout")
        })
        assertNull(resolvePoolBookmarkStart(pool, listOf(target), progress, PoolReadingPolicy(true, rules, siteAccessDenied = true)) {
            error("Site access denied")
        })
    }

    @Test
    fun partialBatchFailureRetainsOnlineNeighborAndOnlyFallsBackForTheFailedIds() = runBlocking {
        val partial = PoolBatchFetchResult(
            postsById = mapOf(12L to post(12)), failedIds = setOf(10L, 11L), omittedIds = setOf(13L),
            error = java.net.SocketTimeoutException(),
        )
        var decision: net.exyz.app.model.PoolReadingDecision? = null
        val route = resolvePoolBookmarkStart(
            pool, listOf(download(11, 1), download(13, 3)), progress, PoolReadingPolicy(true, rules),
            loadBatch = { partial }, onDecision = { decision = it },
        )
        assertEquals(AppRoute.PoolReader(42, 11), route)
        assertEquals(listOf(11L, 12L), decision?.readable?.map { it.postId })
        assertEquals(net.exyz.app.model.PoolPageSource.ONLINE, decision?.decisionFor(12)?.source)
        assertEquals(net.exyz.app.model.PoolPageReason.OMITTED_IN_BATCH, decision?.decisionFor(13)?.reason)
    }

    @Test
    fun partialOutageDoesNotReplaceCachedOnlineMetadataWithStaleLocalMedia() = runBlocking {
        val result = PoolBatchFetchResult(
            postsById = mapOf(11L to post(11, rating = "e")), failedIds = setOf(10L, 12L, 13L),
            error = IOException("timeout"),
        )
        val route = resolvePoolBookmarkStart(
            pool, listOf(download(11, 1), download(12, 2)), progress, PoolReadingPolicy(true, rules),
            loadBatch = { result },
        )
        assertEquals(AppRoute.PoolReader(42, 12), route)
    }

    @Test
    fun unavailableCopyCannotReplaceAnOmissionOrAConfirmedRefusal() = runBlocking {
        val saved = listOf(download(11, 1))
        val only = pool.copy(postIds = listOf(11), postCount = 1)
        for (refusal in listOf(
            net.exyz.app.model.PoolOnlineEvidence.AccessDenied(),
            net.exyz.app.model.PoolOnlineEvidence.ConfirmedAbsent,
            net.exyz.app.model.PoolOnlineEvidence.Deleted,
        )) {
            val opened = resolvePoolBookmarkStart(
                only, saved, progress, PoolReadingPolicy(true, rules), confirmSinglePost = { refusal },
                displayUri = { error("no local access after confirmed refusal") },
            ) { PoolBatchFetchResult.from(it, emptyList(), Site.E621) }
            assertNull(opened)
        }
    }

    @Test
    fun quickReadIgnoresBatch404And410WithoutFallingBackToOffline() = runBlocking {
        val targetPool = pool.copy(postCount = 2, postIds = listOf(10L, 11L))
        val local = listOf(download(10L, 0), download(11L, 1))
        assertNull(
            resolvePoolBookmarkStart(targetPool, local, progress.copy(lastPostId = 10L, lastPageIndex = 0), PoolReadingPolicy(true, rules)) {
                throw net.exyz.app.data.BridgeException.NotFound()
            },
        )
        assertNull(
            resolvePoolBookmarkStart(targetPool, local, progress.copy(lastPostId = 10L, lastPageIndex = 0), PoolReadingPolicy(true, rules)) {
                throw net.exyz.app.data.BridgeException.PageLimit()
            },
        )
    }

    private fun download(id: Long, position: Int) = DownloadRecord(
        site = Site.E621.id, postId = id, filename = "$id.jpg", mime = "image/jpeg", sourceUrl = "",
        tags = listOf("comic"), rating = "s", poolId = pool.id, poolPosition = position,
        state = DownloadState.DONE, localUri = "content://local/$id",
    )

    private fun post(id: Long, rating: String = "s", tags: List<String> = emptyList()) = Post(
        id = id, preview = "", sample = "", original = "https://example.test/$id.jpg", video = "", ext = "jpg", width = 1, height = 1,
        score = 0, favorites = 0, rating = rating, artists = emptyList(), tags = tags, description = "",
        favorited = false, site = Site.E621,
    )
}
