package net.exyz.app.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSortOrder
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolBrowserControllerTest {
    private val pool = PoolSummary(1, "chapter_one", "summary", "series", true, 2, listOf(4, 5))

    @Test
    fun defaultsToUpdatedAllNameQuery() {
        val controller = PoolBrowserController(CoroutineScope(Dispatchers.Unconfined), loadPools = { _, _, _ -> emptyList() })
        val state = controller.state.value
        assertEquals("NAME", state.query.searchTarget.name)
        assertEquals("ALL", state.query.category.name)
        assertEquals("UPDATED_AT", state.query.sortOrder.name)
    }

    @Test
    fun appendsUniquePoolsAndMarksShortPageAsEnd() = runBlocking {
        val controller = PoolBrowserController(CoroutineScope(Dispatchers.Unconfined), pageLimit = 2, loadPools = { _, page, _ ->
            if (page == 1) listOf(pool, pool.copy(id = 2)) else listOf(pool.copy(id = 3))
        })
        controller.refresh()
        controller.loadMore()
        assertEquals(listOf(1L, 2L, 3L), controller.state.value.pools.map { it.id })
        assertTrue(controller.state.value.endReached)
    }

    @Test
    fun refreshClearsPreviousResults() = runBlocking {
        val controller = PoolBrowserController(CoroutineScope(Dispatchers.Unconfined), loadPools = { _, _, _ -> listOf(pool) })
        controller.refresh()
        assertEquals(1, controller.state.value.pools.size)
        controller.resetForSite()
        assertTrue(controller.state.value.pools.isEmpty())
        assertEquals(0, controller.state.value.page)
    }

    @Test
    fun queryMutationsResetToFirstPageAndUseUpdatedQuery() {
        fun newController(requests: MutableList<Pair<PoolBrowserQuery, Int>>) = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            pageLimit = 1,
            loadPools = { query, page, _ ->
                requests += query to page
                listOf(pool.copy(id = page * 100L + requests.size))
            },
        )

        val searchRequests = mutableListOf<Pair<PoolBrowserQuery, Int>>()
        val search = newController(searchRequests)
        search.refresh()
        search.loadMore()
        assertEquals(2, search.state.value.page)
        search.setSearchText("moon")
        assertEquals("moon", search.state.value.query.searchText)
        assertEquals(1, search.state.value.page)
        assertEquals(1, search.state.value.pools.size)
        assertEquals(searchRequests.last(), search.state.value.query to 1)
        search.loadMore()
        assertEquals(2, search.state.value.page)
        search.submitSearch()
        assertEquals(1, search.state.value.page)
        assertEquals(1, search.state.value.pools.size)

        val targetRequests = mutableListOf<Pair<PoolBrowserQuery, Int>>()
        val target = newController(targetRequests)
        target.refresh()
        target.loadMore()
        target.setSearchTarget(PoolSearchTarget.DESCRIPTION)
        assertEquals(PoolSearchTarget.DESCRIPTION, target.state.value.query.searchTarget)
        assertEquals(1, target.state.value.page)
        assertEquals(1, target.state.value.pools.size)

        val categoryRequests = mutableListOf<Pair<PoolBrowserQuery, Int>>()
        val category = newController(categoryRequests)
        category.refresh()
        category.loadMore()
        category.setCategory(PoolCategoryFilter.COLLECTION)
        assertEquals(PoolCategoryFilter.COLLECTION, category.state.value.query.category)
        assertEquals(1, category.state.value.page)
        assertEquals(1, category.state.value.pools.size)

        val sortRequests = mutableListOf<Pair<PoolBrowserQuery, Int>>()
        val sort = newController(sortRequests)
        sort.refresh()
        sort.loadMore()
        sort.setSortOrder(PoolSortOrder.POST_COUNT)
        assertEquals(PoolSortOrder.POST_COUNT, sort.state.value.query.sortOrder)
        assertEquals(1, sort.state.value.page)
        assertEquals(1, sort.state.value.pools.size)
    }

    @Test
    fun ignoresStaleListResponseAfterQueryChange() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val controller = PoolBrowserController(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            loadPools = { query, _, _ ->
                if (query.category == PoolCategoryFilter.ALL) {
                    started.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    listOf(pool.copy(id = 1))
                } else {
                    listOf(pool.copy(id = 2))
                }
            },
        )
        controller.refresh()
        started.await()
        controller.setCategory(PoolCategoryFilter.COLLECTION)
        assertEquals(listOf(2L), controller.state.value.pools.map { it.id })
        gate.complete(Unit)
        assertEquals(listOf(2L), controller.state.value.pools.map { it.id })
        assertEquals(PoolCategoryFilter.COLLECTION, controller.state.value.query.category)
    }

    @Test
    fun loadsCoversInBatchesAndReevaluatesOnFilterChangeWithoutRefetching() = runBlocking {
        val coverPool = pool(postIds = listOf(1, 2))
        val posts = mapOf(
            1L to post(1, rating = "e", preview = "https://img.example.org/1-e.jpg"),
            2L to post(2, rating = "s", preview = "https://img.example.org/2-s.jpg"),
        )
        val queries = mutableListOf<String>()
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(coverPool) },
            loadPosts = { query ->
                queries += query
                query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
            },
        )

        controller.refresh()
        assertEquals("https://img.example.org/1-e.jpg", controller.state.value.covers[1L])

        controller.setCoverFilter(safe = true, rules = Blacklist(""))
        assertEquals("https://img.example.org/2-s.jpg", controller.state.value.covers[1L])
        assertEquals(listOf("id:1,2"), queries)
    }

    @Test
    fun clearsCoversOnQueryChangeAndDiscardsStaleCoverFetch() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var coverRequests = 0
        val controller = PoolBrowserController(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(pool(postIds = listOf(1))) },
            loadPosts = {
                coverRequests++
                if (coverRequests == 1) {
                    started.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    listOf(post(1, preview = "https://img.example.org/stale.jpg"))
                } else {
                    listOf(post(1, preview = "https://img.example.org/fresh.jpg"))
                }
            },
        )

        controller.refresh()
        started.await()
        controller.setCategory(PoolCategoryFilter.COLLECTION)
        assertEquals("https://img.example.org/fresh.jpg", controller.state.value.covers[1L])

        gate.complete(Unit)
        assertEquals("https://img.example.org/fresh.jpg", controller.state.value.covers[1L])

        controller.setCoverFilter(safe = true, rules = Blacklist(""))
        assertEquals("https://img.example.org/fresh.jpg", controller.state.value.covers[1L])
        assertEquals(2, coverRequests)
    }

    @Test
    fun queryChangeClearsPreviousCovers() = runBlocking {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(pool(postIds = listOf(1))) },
            loadPosts = { listOf(post(1)) },
        )
        controller.refresh()
        assertEquals(1, controller.state.value.covers.size)
        controller.setSortOrder(PoolSortOrder.NAME)
        assertEquals(1, controller.state.value.covers.size)
        controller.resetForSite()
        assertTrue(controller.state.value.covers.isEmpty())
    }

    private fun pool(postIds: List<Int>) = PoolSummary(
        id = 1,
        name = "chapter_one",
        description = "summary",
        category = "series",
        isActive = true,
        postCount = postIds.size.toLong(),
        postIds = postIds.map(Int::toLong),
    )

    private fun post(
        id: Long,
        rating: String = "s",
        preview: String = "https://img.example.org/$id-preview.jpg",
    ) = Post(
        id = id,
        preview = preview,
        sample = "https://img.example.org/$id-sample.jpg",
        original = "https://img.example.org/$id-original.jpg",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf("Artist"),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
