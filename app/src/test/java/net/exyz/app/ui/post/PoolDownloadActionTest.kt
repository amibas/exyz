package net.exyz.app.ui.post

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.PoolDownloadReady
import net.exyz.app.data.PoolDownloadFeedback
import net.exyz.app.data.PoolStartResult
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PoolDownloadActionTest {
    private fun action(
        loadPool: suspend (Long) -> ArtworkPool? = { null },
        loadRelated: suspend (String) -> List<Post>,
        safe: Boolean = false,
        rules: Blacklist = Blacklist(""),
        needsStoragePermission: suspend (List<Post>) -> Boolean = { false },
        startPool: suspend (PoolDownloadReady) -> PoolStartResult = { PoolStartResult(0, 0) },
        requestStoragePermission: ((Boolean) -> Unit) -> Unit = { it(true) },
        report: (PoolDownloadFeedback) -> Unit = {},
    ) = PoolDownloadAction(
        scope = CoroutineScope(Dispatchers.Unconfined),
        loadPool = loadPool,
        loadRelated = loadRelated,
        policy = { PoolReadingPolicy(safe, rules) },
        needsStoragePermission = needsStoragePermission,
        startPool = startPool,
        requestStoragePermission = requestStoragePermission,
        report = report,
        io = Dispatchers.Unconfined,
    )

    @Test
    fun ignoresDuplicateTapsWhilePreparingAndQueuesFilteredPostsInOrder() {
        val gate = CompletableDeferred<Unit>()
        val queries = mutableListOf<String>()
        val feedbacks = mutableListOf<PoolDownloadFeedback>()
        var startCalls = 0
        var started: Triple<Long, String, List<Long>>? = null
        val pool = ArtworkPool("Trail", listOf(3, 1, 2))
        var loadPoolCalls = 0
        val subject = action(
            loadPool = { loadPoolCalls++; error("must reuse known pool") },
            loadRelated = { query ->
                queries += query
                gate.await()
                listOf(post(2), post(1, rating = "e"), post(3, tags = listOf("fox")))
            },
            safe = true,
            rules = Blacklist("fox"),
            startPool = { ready ->
                val (poolId, pool, posts) = ready
                val name = pool.name
                startCalls++
                started = Triple(poolId, name, posts.map { it.id })
                PoolStartResult(posts.size, 0)
            },
            report = { feedbacks += it },
        )

        subject.download(poolId = 7, knownPool = pool)
        assertTrue(subject.loading)
        subject.download(poolId = 7, knownPool = pool)
        assertEquals(1, queries.size)

        gate.complete(Unit)

        assertFalse(subject.loading)
        assertEquals(0, loadPoolCalls)
        assertEquals(1, startCalls)
        assertEquals(Triple(7L, "Trail", listOf(2L)), started)
        assertEquals(
            listOf<PoolDownloadFeedback>(PoolDownloadFeedback(R.plurals.download_pool_queued, listOf(1), quantity = 1)),
            feedbacks,
        )
    }

    @Test
    fun requestsLegacyPermissionBeforeEnqueueingAndReportsPermissionDenial() {
        val pending = mutableListOf<(Boolean) -> Unit>()
        var startCalls = 0
        val feedbacks = mutableListOf<PoolDownloadFeedback>()
        val subject = action(
            loadRelated = { listOf(post(1)) },
            needsStoragePermission = { true },
            startPool = { startCalls++; PoolStartResult(0, 0) },
            requestStoragePermission = { pending += it },
            report = { feedbacks += it },
        )

        subject.download(poolId = 5, knownPool = ArtworkPool("P", listOf(1)))
        assertTrue(subject.loading)
        assertEquals(1, pending.size)
        assertEquals(0, startCalls)

        pending.single().invoke(false)

        assertFalse(subject.loading)
        assertEquals(1, startCalls)
        assertEquals(listOf<PoolDownloadFeedback>(PoolDownloadFeedback(R.string.download_permission)), feedbacks)
    }

    @Test
    fun enqueuesAfterPermissionGranted() {
        val pending = mutableListOf<(Boolean) -> Unit>()
        val feedbacks = mutableListOf<PoolDownloadFeedback>()
        val subject = action(
            loadRelated = { listOf(post(1)) },
            needsStoragePermission = { true },
            startPool = { PoolStartResult(it.posts.size, 0) },
            requestStoragePermission = { pending += it },
            report = { feedbacks += it },
        )

        subject.download(poolId = 5, knownPool = ArtworkPool("P", listOf(1)))
        pending.single().invoke(true)

        assertFalse(subject.loading)
        assertEquals(
            listOf<PoolDownloadFeedback>(PoolDownloadFeedback(R.plurals.download_pool_queued, listOf(1), quantity = 1)),
            feedbacks,
        )
    }

    @Test
    fun reportsLoadFailureAndResetsLoadingWhenPoolCannotBeLoaded() {
        val feedbacks = mutableListOf<PoolDownloadFeedback>()
        val subject = action(
            loadPool = { throw IOException("network") },
            loadRelated = { error("must not fetch posts") },
            report = { feedbacks += it },
        )

        subject.download(poolId = 6)

        assertFalse(subject.loading)
        assertEquals(
            listOf<PoolDownloadFeedback>(PoolDownloadFeedback(R.string.download_pool_load_failed)),
            feedbacks,
        )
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
