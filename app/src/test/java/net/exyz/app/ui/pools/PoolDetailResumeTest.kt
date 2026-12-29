package net.exyz.app.ui.pools

import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.state.PoolDetailUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PoolDetailResumeTest {
    private val pool = PoolSummary(
        id = 7,
        name = "pool",
        description = "",
        category = "series",
        isActive = true,
        postCount = 4,
        postIds = listOf(1, 2, 3, 4),
    )

    @Test
    fun distantTargetRemainsRequestedWhenItsNeighborIsAvailableAfterTimeout() {
        val hundred = pool.copy(postCount = 100, postIds = (1L..100L).toList())
        val saved = ReadingProgress(Site.E621, 7, 65, 64, 100, false, 1)
        val first = state(*(1L..12L).toList().toLongArray(), endReached = false).copy(pool = hundred)
        assertEquals(65L, resolvePoolResumeTarget(hundred, first, saved))
        val partial = first.copy(
            visiblePosts = first.visiblePosts + post(66), loadedPosts = first.loadedPosts + post(66),
            failedIds = setOf(65),
        )
        assertEquals(65L, resolvePoolResumeTarget(hundred, partial, saved))
    }
    @Test
    fun unfinishedProgressResumesAtSavedLoadedPost() {
        val state = state(1, 2, 3, 4)
        val progress = ReadingProgress(Site.E621, 7, 3, 2, 4, false, 10)

        assertEquals(3L, resolvePoolResumeTarget(pool, state, progress))
    }

    @Test
    fun partiallyLoadedPoolKeepsSavedPostAsDeferredResumeTarget() {
        val state = state(1, endReached = false)
        val progress = ReadingProgress(Site.E621, 7, 4, 3, 4, false, 10)

        assertEquals(4L, resolvePoolResumeTarget(pool, state, progress))
    }

    @Test
    fun exhaustedGridDoesNotTurnAnOmittedSavedPageIntoAConfirmedAbsence() {
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 4, false, 10)
        val exhausted = state(1, 3, 4).copy(omittedIds = setOf(2L))
        assertEquals(2L, resolvePoolResumeTarget(pool, exhausted, progress))
    }
    @Test
    fun fullyLoadedFilteredSavedPostFallsForwardThenBack() {
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 2, false, 10)
        assertEquals(3L, resolvePoolResumeTarget(pool, state(1, 3), progress))

        val atEnd = progress.copy(lastPostId = 4, lastPageIndex = 3)
        assertEquals(3L, resolvePoolResumeTarget(pool, state(1, 3), atEnd))
    }

    @Test
    fun missingOrCompletedProgressStartsAtFirstVisiblePost() {
        val state = state(2, 4)
        assertEquals(2L, resolvePoolResumeTarget(pool, state, null))
        assertEquals(
            2L,
            resolvePoolResumeTarget(
                pool,
                state,
                ReadingProgress(Site.E621, 7, 4, 3, 2, true, 10),
            ),
        )
    }

    @Test
    fun noVisiblePostsHasNoResumeTarget() {
        assertNull(resolvePoolResumeTarget(pool, state(endReached = true), null))
    }

    @Test
    fun partialLoadResumesPastFilteredOrDeletedSavedPost() {
        val state = state(1, 3, endReached = false).copy(loadedPosts = listOf(post(1), post(2), post(3)))
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 4, false, 10)
        assertEquals(3L, resolvePoolResumeTarget(pool, state, progress))
        assertEquals(3L, resolvePoolResumeTarget(pool, state, progress.copy(lastPostId = 99)))
    }

    @Test
    fun offlineFallbackUsesOriginalPositionsThroughDownloadGaps() {
        val offline = pool.copy(postIds = listOf(1, 3))
        val saved = ReadingProgress(Site.E621, 7, 99, 5, 12, false, 10)
        assertEquals(3L, resolvePoolResumeTarget(offline, state(1, 3), saved, mapOf(1L to 0, 3L to 9)))
    }

    private fun state(vararg ids: Long, endReached: Boolean = true): PoolDetailUiState = PoolDetailUiState(
        pool = pool,
        site = Site.E621,
        loadedPosts = ids.map(::post),
        visiblePosts = ids.map(::post),
        endReached = endReached,
    )

    private fun post(id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
        video = "",
        ext = "png",
        width = 1,
        height = 1,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
