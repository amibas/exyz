package net.exyz.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolBookmarkProgressTest {
    private val bookmark = PoolBookmark(Site.E621, 5, "story", "", "series", 10, null, 1, 1)

    @Test
    fun completedBookmarkOffersRestartAndUnstartedBookmarkOffersStart() {
        val completed = ReadingProgress(Site.E621, 5, 110, 9, 6, true, 10)
        assertEquals(PoolBookmarkProgress.Completed, bookmark.readingStatus(completed))
        assertEquals(PoolBookmarkProgress.NotStarted, bookmark.readingStatus(null))
    }

    @Test
    fun currentPageUsesFullPoolOrderingWhenEarlierPostsAreFiltered() {
        val reading = ReadingProgress(Site.E621, 5, 108, 7, 6, false, 10)
        assertEquals(PoolBookmarkProgress.InProgress(8, 10), bookmark.readingStatus(reading))
    }

    @Test
    fun progressFromAnotherSiteOrPoolDoesNotAppearOnCard() {
        val reading = ReadingProgress(Site.BLEP, 5, 102, 1, 6, false, 10)
        assertEquals(PoolBookmarkProgress.NotStarted, bookmark.readingStatus(reading))
        assertEquals(PoolBookmarkProgress.NotStarted, bookmark.readingStatus(reading.copy(site = Site.E621, poolId = 4)))
        assertTrue(bookmark.readingStatus(reading.copy(site = Site.E621)) is PoolBookmarkProgress.InProgress)
    }
}
