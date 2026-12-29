package net.exyz.app.ui.pools

import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.state.PoolDetailController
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
    fun distantTargetRemainsRequestedWhenItsNeighborIsAvailableAfterTimeout() = runBlocking {
        val hundred = pool.copy(postCount = 100, postIds = (1L..100L).toList())
        val saved = ReadingProgress(Site.E621, 7, 65, 64, 100, false, 1)
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), { ids, _ ->
            if (65L in ids) PoolBatchFetchResult(mapOf(66L to post(66)), error = java.net.SocketTimeoutException())
            else PoolBatchFetchResult(ids.associateWith(::post))
        })
        controller.open(hundred, Site.E621)
        assertEquals(65L, controller.resumeTarget(saved))
        assertNull(controller.resolveStart(saved))
        assertEquals(65L, controller.resumeTarget(saved))
    }
    @Test
    fun unfinishedProgressResumesAtSavedLoadedPost() {
        val state = state(1, 2, 3, 4)
        val progress = ReadingProgress(Site.E621, 7, 3, 2, 4, false, 10)

        assertEquals(3L, state.resumeTarget(progress))
    }

    @Test
    fun partiallyLoadedPoolKeepsSavedPostAsDeferredResumeTarget() {
        val state = state(1, endReached = false)
        val progress = ReadingProgress(Site.E621, 7, 4, 3, 4, false, 10)

        assertEquals(4L, state.resumeTarget(progress))
    }

    @Test
    fun exhaustedGridDoesNotTurnAnOmittedSavedPageIntoAConfirmedAbsence() {
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 4, false, 10)
        val exhausted = state(1, 3, 4, omitted = setOf(2L))
        assertEquals(2L, exhausted.resumeTarget(progress))
    }
    @Test
    fun fullyLoadedFilteredSavedPostFallsForwardThenBack() {
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 2, false, 10)
        assertEquals(3L, state(1, 3).resumeTarget(progress))

        val atEnd = progress.copy(lastPostId = 4, lastPageIndex = 3)
        assertEquals(3L, state(1, 3).resumeTarget(atEnd))
    }

    @Test
    fun missingOrCompletedProgressStartsAtFirstVisiblePost() {
        val state = state(2, 4)
        assertEquals(2L, state.resumeTarget(null))
        assertEquals(
            2L,
            state.resumeTarget(
                ReadingProgress(Site.E621, 7, 4, 3, 2, true, 10),
            ),
        )
    }

    @Test
    fun noVisiblePostsHasNoResumeTarget() {
        assertNull(state().resumeTarget(null))
    }

    @Test
    fun partialLoadResumesPastFilteredOrDeletedSavedPost() {
        val state = state(1, 3, endReached = false)
        val progress = ReadingProgress(Site.E621, 7, 2, 1, 4, false, 10)
        assertEquals(3L, state.resumeTarget(progress))
        assertEquals(3L, state.resumeTarget(progress.copy(lastPostId = 99)))
    }

    @Test
    fun offlineFallbackUsesOriginalPositionsThroughDownloadGaps() {
        val offline = pool.copy(postIds = listOf(1, 3))
        val saved = ReadingProgress(Site.E621, 7, 99, 5, 12, false, 10)
        val controller = state(1, 3)
        controller.open(offline, Site.E621, localPosts = listOf(post(1), post(3)))
        assertEquals(3L, controller.resumeTarget(saved, mapOf(1L to 0, 3L to 9)))
    }

    private fun state(vararg ids: Long, endReached: Boolean = true, omitted: Set<Long> = emptySet<Long>()): PoolDetailController {
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), { batch, _ ->
            val posts = (batch - omitted).associateWith { id -> post(id).copy(rating = if (id in ids) "s" else "e") }
            PoolBatchFetchResult(posts, omitted)
        }, batchSize = if (endReached) 4 else ids.max().toInt())
        controller.setPolicy(PoolReadingPolicy(true, Blacklist("")))
        controller.open(pool, Site.E621)
        return controller
    }

    private fun post(id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://example.test/$id.png",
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
