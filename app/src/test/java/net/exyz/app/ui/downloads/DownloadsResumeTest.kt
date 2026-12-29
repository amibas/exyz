package net.exyz.app.ui.downloads

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.data.PoolMembership
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.evaluateDownloadedPool
import net.exyz.app.data.withSelections
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolPageStatus
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.ui.pools.resolveDownloadedPoolPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsResumeTest {
    @Test
    fun unfinishedProgressResumesAgainstOrderedCompletedLocalPosts() {
        val records = listOf(
            record(10, 2, DownloadState.DONE),
            record(11, 0, DownloadState.DONE),
            record(12, 1, DownloadState.DONE),
        )
        val progress = ReadingProgress(Site.E621, 9, 11, 0, 3, false, 20)

        assertEquals(11L, resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(false, Blacklist(""))))
    }

    @Test
    fun completedOrMissingProgressFallsBackToFirstEligibleCompletedPost() {
        val records = listOf(
            record(10, 0, DownloadState.FAILED),
            record(11, 1, DownloadState.DONE),
            record(12, 2, DownloadState.DONE),
        )

        assertEquals(11L, resolveDownloadedPoolPost(records, null, PoolReadingPolicy(false, Blacklist(""))))
        assertEquals(
            11L,
            resolveDownloadedPoolPost(
                records,
                ReadingProgress(Site.E621, 9, 12, 2, 2, true, 20),
                PoolReadingPolicy(false, Blacklist("")),
            ),
        )
    }

    @Test
    fun filteredOrUnavailableSavedPostFallsForwardAndEmptyEligibleHasNoTarget() {
        val records = listOf(
            record(10, 0, DownloadState.DONE, rating = "e", tags = emptyList()),
            record(11, 1, DownloadState.DONE, tags = emptyList()),
            record(12, 2, DownloadState.DONE, localUri = null, tags = emptyList()),
        )
        val progress = ReadingProgress(Site.E621, 9, 10, 0, 2, false, 20)

        assertEquals(11L, resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist(""))))
        assertNull(resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("wolf"))))
    }

    @Test
    fun missingLocalFileIsExcludedEvenWhenRecordIsDoneWithUri() {
        val records = listOf(
            record(10, 0, DownloadState.DONE, localUri = "file:///deleted/10.png"),
            record(11, 1, DownloadState.DONE, localUri = "file:///ok/11.png"),
        )
        val progress = ReadingProgress(Site.E621, 9, 10, 0, 2, false, 20)

        val readableCheck: (DownloadRecord) -> Boolean = { it.postId != 10L }
        assertEquals(
            11L,
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("")), fileReadable = readableCheck),
        )
        assertNull(
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("")), fileReadable = { false }),
        )
    }

    @Test
    fun tightenedAccessDenialRevocationAndUnavailableMetadataRulesWithholdLocalCopies() {
        val records = listOf(
            record(10, 0, DownloadState.DONE, tags = listOf("comic"), width = null, height = null),
            record(11, 1, DownloadState.DONE, tags = listOf("comic"), width = 800, height = 600),
        )
        val progress = ReadingProgress(Site.E621, 9, 10, 0, 2, false, 20)

        assertNull(
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist(""), siteAccessDenied = true)),
        )
        assertEquals(
            11L,
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist(""), revokedIds = setOf(10L))),
        )
        val withheld = PoolReadingPolicy(true, Blacklist(""), deniedIds = setOf(10L))
        val decision = evaluateDownloadedPool(records, progress, withheld) { true }
        assertEquals(PoolPageStatus.UNKNOWN, decision?.decisionFor(10)?.status)
        assertNull(decision?.selected)
        assertEquals(11L, decision?.alternative?.postId)
        // Missing score/favorites/uploader fields must fail closed instead of comparing against 0/empty.
        assertNull(resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("score:>10"))))
        assertNull(resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("favcount:>5"))))
        assertNull(resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("uploader:blocked_user"))))
        assertNull(resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("userid:42"))))
        assertEquals(10L, resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("wolf score:>10"))))
        assertNull(resolveDownloadedPoolPost(records.map { it.copy(ext = "") }, progress, PoolReadingPolicy(true, Blacklist("type:gif"))))
        assertNull(
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("userid:42"), blockAuthors = true)),
        )
        // Missing dimensions fail closed for post 10 while post 11 with width=800 passes width:<500.
        assertEquals(
            11L,
            resolveDownloadedPoolPost(records, progress, PoolReadingPolicy(true, Blacklist("width:<500"))),
        )
    }

    @Test
    fun partialDownloadOfThirtyOutOfHundredKeepsOriginalPositionAndUnfinishedStatus() {
        val records = (0 until 30).map { slot ->
            record(100L + slot, slot, DownloadState.DONE, poolPostCount = 100)
        }
        val progress = ReadingProgress(Site.E621, 9, 129L, 29, 100, false, 20)
        val decision = requireNotNull(evaluateDownloadedPool(
            records, progress, PoolReadingPolicy(safe = true, rules = Blacklist(""), offlineOnly = true),
        ) { true })
        assertEquals(129L, decision.selected?.postId)
        assertEquals(29, decision.selected?.slot)
        assertFalse(decision.canCompleteSelected)
        assertEquals(PoolPageStatus.READABLE, decision.decisionFor(129L)?.status)
        assertEquals(PoolPageReason.LOCAL_OFFLINE, decision.decisionFor(129L)?.reason)
        val policy = PoolReadingPolicy(true, Blacklist(""), offlineOnly = true)
        val unknown = records.map { it.copy(poolPostCount = null) }
        assertFalse(requireNotNull(evaluateDownloadedPool(unknown, progress, policy) { true }).canCompleteSelected)
        val sparse = records.take(2) + records.last().copy(poolPosition = 99)
        assertFalse(requireNotNull(evaluateDownloadedPool(sparse, progress, policy) { true }).canCompleteSelected)
    }

    @Test
    fun sharedPostResumesBySelectedPoolAndIgnoresTheOtherPoolsMark() {
        val shared = record(99, 0, DownloadState.DONE, tags = listOf("target"))
            .withSelections(
                standalone = false,
                memberships = listOf(
                    PoolMembership(42, "Pool A", 1, 3),
                    PoolMembership(43, "Pool B", 0, 2),
                ),
            )
        val first = record(10, 0, DownloadState.DONE).withSelections(false, listOf(PoolMembership(42, "Pool A", 0, 3)))
        val inA = downloadedPoolRecords(listOf(first, shared), Site.E621, 42)
        val inB = downloadedPoolRecords(listOf(first, shared), Site.E621, 43)
        val savedB = ReadingProgress(Site.E621, 43, 99, 0, 2, false, 20)
        assertEquals(10L, resolveDownloadedPoolPost(inA, savedB, PoolReadingPolicy(true, Blacklist(""))))
        assertEquals(99L, resolveDownloadedPoolPost(inB, savedB, PoolReadingPolicy(true, Blacklist(""))))
        assertEquals(99L, resolveDownloadedPoolPost(inA, savedB.copy(poolId = 42, lastPageIndex = 1), PoolReadingPolicy(true, Blacklist(""))))
    }

    private fun record(
        postId: Long,
        position: Int,
        state: DownloadState,
        rating: String? = "s",
        localUri: String? = "file:///post",
        tags: List<String> = listOf("comic"),
        width: Int? = 400,
        height: Int? = 400,
        poolPostCount: Int? = null,
    ) = DownloadRecord(
        site = Site.E621.id,
        postId = postId,
        filename = "$postId.png",
        mime = "image/png",
        sourceUrl = "https://example.test/$postId.png",
        rating = rating,
        tags = tags,
        ext = "png",
        location = DownloadLocation.PRIVATE,
        state = state,
        localUri = localUri,
        poolId = 9,
        poolPosition = position,
        poolPostCount = poolPostCount,
        width = width,
        height = height,
    )
}
