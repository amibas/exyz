package net.exyz.app.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.PoolSummary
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
}
