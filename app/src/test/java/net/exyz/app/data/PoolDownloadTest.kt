package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PoolDownloadTest {
    @Test
    fun reusesKnownPoolWithoutLoadingMetadataAndFiltersPosts() = runBlocking {
        val known = ArtworkPool("Trail", listOf(3, 1, 2))
        var loadPoolCalls = 0
        val result = PoolDownloads.prepare(
            poolId = 7,
            knownPool = known,
            loadPool = { loadPoolCalls++; error("must not load pool") },
            loadRelated = { query ->
                assertEquals("id:3,1,2", query)
                listOf(post(2), post(1, rating = "e"), post(3, tags = listOf("fox")))
            },
            policy = PoolReadingPolicy(true, Blacklist("fox")),
        )

        val ready = (result as PoolDownloadPreparation.Ready).ready
        assertEquals(0, loadPoolCalls)
        assertEquals(7L, ready.poolId)
        assertEquals(listOf(2L), ready.posts.map { it.id })
        assertEquals(0, ready.failedCount)
    }

    @Test
    fun fallsBackToLoadingPoolWhenKnownPoolHasNoPostIds() = runBlocking {
        var loadPoolCalls = 0
        val result = PoolDownloads.prepare(
            poolId = 8,
            knownPool = ArtworkPool("Stale", emptyList()),
            loadPool = { id ->
                loadPoolCalls++
                assertEquals(8L, id)
                ArtworkPool("Fresh", listOf(1))
            },
            loadRelated = { listOf(post(1)) },
            policy = PoolReadingPolicy(false, Blacklist("")),
        )

        assertTrue(result is PoolDownloadPreparation.Ready)
        assertEquals(1, loadPoolCalls)
        assertEquals(listOf(1L), (result as PoolDownloadPreparation.Ready).ready.posts.map { it.id })
    }

    @Test
    fun reportsLoadFailureWhenPoolCannotBeLoaded() = runBlocking {
        val result = PoolDownloads.prepare(
            poolId = 9,
            knownPool = null,
            loadPool = { throw IOException("network") },
            loadRelated = { emptyList() },
            policy = PoolReadingPolicy(false, Blacklist("")),
        )

        assertEquals(
            PoolDownloadFeedback(R.string.download_pool_load_failed),
            (result as PoolDownloadPreparation.Failed).feedback,
        )
    }

    @Test
    fun reportsEmptyAndMetadataFailureFeedback() = runBlocking {
        val filtered = PoolDownloads.prepare(
            poolId = 1,
            knownPool = ArtworkPool("P", listOf(1)),
            loadPool = { error("unused") },
            loadRelated = { listOf(post(1, rating = "e")) },
            policy = PoolReadingPolicy(true, Blacklist("")),
        )
        assertEquals(
            PoolDownloadFeedback(R.string.download_pool_empty),
            (filtered as PoolDownloadPreparation.Failed).feedback,
        )

        val failed = PoolDownloads.prepare(
            poolId = 1,
            knownPool = ArtworkPool("P", listOf(1, 2)),
            loadPool = { error("unused") },
            loadRelated = { throw IOException("network") },
            policy = PoolReadingPolicy(false, Blacklist("")),
        )
        assertEquals(
            PoolDownloadFeedback(R.plurals.download_pool_metadata_failed, listOf(2), quantity = 2),
            (failed as PoolDownloadPreparation.Failed).feedback,
        )
    }

    @Test
    fun queuedFeedbackCoversPartialMetadataAndDeniedPermission() {
        val partial = PoolDownloadReady(1, ArtworkPool("P", listOf(1)), listOf(post(1)), failedCount = 2)
        assertEquals(
            PoolDownloadFeedback(R.plurals.download_pool_metadata_warning, listOf(2, 1, 0), quantity = 2),
            PoolDownloads.queuedFeedback(partial, permissionGranted = true, result = PoolStartResult(1, 0)),
        )

        val complete = PoolDownloadReady(1, ArtworkPool("P", listOf(1)), listOf(post(1)), failedCount = 0)
        assertEquals(
            PoolDownloadFeedback(R.string.download_permission),
            PoolDownloads.queuedFeedback(complete, permissionGranted = false, result = PoolStartResult(0, 0)),
        )
        assertEquals(
            PoolDownloadFeedback(R.plurals.download_pool_queued, listOf(1), quantity = 1),
            PoolDownloads.queuedFeedback(complete, permissionGranted = true, result = PoolStartResult(1, 0)),
        )
    }

    @Test
    fun feedbackCountsQueuedAndReusedPagesAlongsideMetadataFailures() {
        val partial = PoolDownloadReady(1, ArtworkPool("P", listOf(1, 2)), listOf(post(1)), failedCount = 1)
        assertEquals(
            PoolDownloadFeedback(R.plurals.download_pool_metadata_warning, listOf(1, 0, 1), quantity = 1),
            PoolDownloads.queuedFeedback(partial, permissionGranted = false, result = PoolStartResult(0, 1)),
        )
        val complete = partial.copy(failedCount = 0)
        assertEquals(
            PoolDownloadFeedback(R.string.download_pool_permission_denied, listOf(0, 1, 1, 0)),
            PoolDownloads.queuedFeedback(complete, permissionGranted = false, result = PoolStartResult(0, 1, 1)),
        )
        assertEquals(
            PoolDownloadFeedback(R.string.download_pool_reused, listOf(0, 1)),
            PoolDownloads.queuedFeedback(complete, permissionGranted = true, result = PoolStartResult(0, 1)),
        )
    }

    @Test
    fun cancellationDuringPreparationIsRethrown() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                PoolDownloads.prepare(
                    poolId = 1,
                    knownPool = ArtworkPool("P", listOf(1)),
                    loadPool = { error("unused") },
                    loadRelated = { throw CancellationException("stop") },
                    policy = PoolReadingPolicy(false, Blacklist("")),
                )
            }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                PoolDownloads.prepare(
                    poolId = 1,
                    knownPool = null,
                    loadPool = { throw CancellationException("stop") },
                    loadRelated = { emptyList() },
                    policy = PoolReadingPolicy(false, Blacklist("")),
                )
            }
        }
    }

    private fun post(id: Long, rating: String = "s", tags: List<String> = emptyList()) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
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
        site = Site.E621,
    )
}
