package net.exyz.app.ui.downloads

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.ui.pools.resolveDownloadedPoolPost
import org.junit.Assert.assertEquals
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

        assertEquals(11L, resolveDownloadedPoolPost(records, progress, false, Blacklist("")))
    }

    @Test
    fun completedOrMissingProgressFallsBackToFirstEligibleCompletedPost() {
        val records = listOf(
            record(10, 0, DownloadState.FAILED),
            record(11, 1, DownloadState.DONE),
            record(12, 2, DownloadState.DONE),
        )

        assertEquals(11L, resolveDownloadedPoolPost(records, null, false, Blacklist("")))
        assertEquals(
            11L,
            resolveDownloadedPoolPost(
                records,
                ReadingProgress(Site.E621, 9, 12, 2, 2, true, 20),
                false,
                Blacklist(""),
            ),
        )
    }

    @Test
    fun filteredOrUnavailableSavedPostFallsForwardAndEmptyEligibleHasNoTarget() {
        val records = listOf(
            record(10, 0, DownloadState.DONE, rating = "e"),
            record(11, 1, DownloadState.DONE),
            record(12, 2, DownloadState.DONE, localUri = null),
        )
        val progress = ReadingProgress(Site.E621, 9, 10, 0, 2, false, 20)

        assertEquals(11L, resolveDownloadedPoolPost(records, progress, true, Blacklist("")))
        assertNull(resolveDownloadedPoolPost(records, progress, true, Blacklist("wolf")))
    }

    private fun record(
        postId: Long,
        position: Int,
        state: DownloadState,
        rating: String? = "s",
        localUri: String? = "file:///post",
    ) = DownloadRecord(
        site = Site.E621.id,
        postId = postId,
        filename = "$postId.png",
        mime = "image/png",
        sourceUrl = "https://example.test/$postId.png",
        rating = rating,
        ext = "png",
        location = DownloadLocation.PRIVATE,
        state = state,
        localUri = localUri,
        poolId = 9,
        poolPosition = position,
    )
}
