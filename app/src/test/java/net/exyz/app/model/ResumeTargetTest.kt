package net.exyz.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeTargetTest {
    @Test
    fun missingProgressStartsAtFirstVisiblePost() {
        assertEquals(2L, resolveResumeTarget(listOf(1, 2, 3), listOf(2, 3), null))
    }

    @Test
    fun completedProgressStartsAtFirstVisiblePost() {
        val progress = ReadingProgress(Site.E621, 9, 3, 2, 4, true, 100)
        assertEquals(1L, resolveResumeTarget(listOf(1, 2, 3), listOf(1, 2), progress))
    }

    @Test
    fun visibleLastPostWins() {
        val progress = ReadingProgress(Site.E621, 9, 2, 1, 3, false, 100)
        assertEquals(2L, resolveResumeTarget(listOf(1, 2, 3), listOf(1, 2, 3), progress))
    }

    @Test
    fun filteredPostFallsForwardThenBackward() {
        val progress = ReadingProgress(Site.E621, 9, 2, 1, 4, false, 100)
        assertEquals(4L, resolveResumeTarget(listOf(1, 2, 3, 4), listOf(1, 4), progress))

        val atEnd = progress.copy(lastPostId = 4, lastPageIndex = 3)
        assertEquals(1L, resolveResumeTarget(listOf(1, 2, 3, 4), listOf(1), atEnd))
    }

    @Test
    fun removedPostUsesSavedPageIndex() {
        val progress = ReadingProgress(Site.E621, 9, 99, 2, 3, false, 100)
        assertEquals(5L, resolveResumeTarget(listOf(1, 2, 4, 5), listOf(1, 4, 5), progress))
    }

    @Test
    fun emptyVisibleListHasNoResumeTarget() {
        val progress = ReadingProgress(Site.E621, 9, 2, 1, 3, false, 100)
        assertNull(resolveResumeTarget(listOf(1, 2, 3), emptyList(), progress))
    }

    @Test
    fun settledEligiblePageUsesFullPoolIndexAndVisibleCompletion() {
        assertEquals(
            PoolPageSettlement(postId = 4, pageIndex = 3, totalPosts = 2, completed = true),
            settlePoolPage(listOf(1, 2, 3, 4), listOf(1, 4), 4),
        )
    }

    @Test
    fun hiddenOrUnavailableSettledPageDoesNotRecordProgress() {
        assertNull(settlePoolPage(listOf(1, 2, 3), listOf(1, 3), 2))
        assertNull(settlePoolPage(listOf(1, 2, 3), listOf(1, 3), 99))
    }
}
