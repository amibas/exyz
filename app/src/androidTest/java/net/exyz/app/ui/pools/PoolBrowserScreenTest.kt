package net.exyz.app.ui.pools

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSortOrder
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.state.PoolBrowserController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class PoolBrowserScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun poolWaitIsDelayedAndRefreshKeepsTheCardInPlace() {
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val next = kotlinx.coroutines.CompletableDeferred<Unit>()
        var reads = 0
        val controller = PoolBrowserController(CoroutineScope(Dispatchers.Unconfined), loadPools = { _, _, _ ->
            if (++reads == 1) first.await() else next.await()
            listOf(pool(1, "chapter_one", emptyList()))
        })
        val label = context.getString(R.string.pools_loading)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.onNodeWithContentDescription(label).assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onAllNodesWithContentDescription(label).assertCountEquals(1)
        composeRule.runOnIdle { first.complete(Unit) }
        composeRule.mainClock.advanceTimeBy(300)
        val card = composeRule.onNodeWithText("chapter one")
        val before = card.fetchSemanticsNode().boundsInRoot
        composeRule.runOnIdle { controller.refresh() }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onNodeWithContentDescription(label).assertIsDisplayed()
        assertEquals(before, card.fetchSemanticsNode().boundsInRoot)
        composeRule.runOnIdle { next.complete(Unit) }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onNodeWithContentDescription(label).assertDoesNotExist()
        assertEquals(before, card.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun rendersFormattedPoolCardAndMetadata() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(PoolSummary(1, "chapter_one", "A short description", "series", true, 4, emptyList())) },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.onNodeWithText("chapter one").assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.pools_series)).assertCountEquals(2)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.pools_post_count, 4, 4)).assertIsDisplayed()
        composeRule.onNodeWithText("A short description").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pools_cover_placeholder)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pools_end)).assertIsDisplayed()
    }

    @Test
    fun showsRetryActionWhenLoadingFails() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> throw java.io.IOException("network") },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.onNodeWithText(context.getString(R.string.retry)).assertIsDisplayed()
    }

    @Test
    fun searchTargetAndSearchTextUpdateQuery() {
        val queries = mutableListOf<PoolBrowserQuery>()
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { query, _, _ -> queries += query; emptyList() },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pool_search_description").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolSearchTarget.DESCRIPTION, controller.state.value.query.searchTarget)

        composeRule.onNodeWithTag("pool_search_name").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolSearchTarget.NAME, controller.state.value.query.searchTarget)

        val beforeTyping = queries.size
        composeRule.onNodeWithTag("pool_search_field").performTextInput("moon")
        composeRule.waitForIdle()
        assertEquals("moon", controller.state.value.query.searchText)
        assertEquals(beforeTyping, queries.size)

        composeRule.onNodeWithContentDescription(context.getString(R.string.pools_search_submit)).performClick()
        composeRule.waitForIdle()
        assertEquals(beforeTyping + 1, queries.size)
        assertEquals("moon", queries.last().searchText)

        composeRule.onNodeWithContentDescription(context.getString(R.string.pools_search_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals("", controller.state.value.query.searchText)
        assertEquals(beforeTyping + 2, queries.size)
        assertEquals("", queries.last().searchText)
    }

    @Test
    fun keyboardSearchActionSubmitsTrimmedQuery() {
        val queries = mutableListOf<PoolBrowserQuery>()
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { query, _, _ -> queries += query; emptyList() },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pool_search_field").performTextInput(" moon ")
        composeRule.waitForIdle()
        val beforeSubmit = queries.size
        composeRule.onNodeWithTag("pool_search_field").performImeAction()
        composeRule.waitForIdle()
        assertEquals(beforeSubmit + 1, queries.size)
        assertEquals("moon", queries.last().searchText)
        assertEquals("moon", controller.state.value.query.searchText)
    }

    @Test
    fun tappingPoolCardInvokesOpenPool() {
        val target = pool(1, "chapter_one", emptyList())
        var opened: PoolSummary? = null
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(target) },
        )
        composeRule.setContent { PoolBrowserScreen(controller) { opened = it } }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("chapter one").performClick()
        composeRule.runOnIdle { assertEquals(target, opened) }
    }

    @Test
    fun showsEmptyStateWhenNoPoolsAreReturned() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> emptyList() },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.pools_empty)).assertIsDisplayed()
    }

    @Test
    fun loadMoreErrorRowRetriesAndAppendsNextPage() {
        var failPageTwo = true
        var pageTwoRequests = 0
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            pageLimit = 1,
            loadPools = { _, page, _ ->
                when (page) {
                    1 -> listOf(pool(1, "chapter_one", emptyList()))
                    2 -> {
                        pageTwoRequests += 1
                        if (failPageTwo) {
                            failPageTwo = false
                            throw IOException("network")
                        }
                        listOf(pool(2, "chapter_two", emptyList()))
                    }
                    else -> emptyList()
                }
            },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.waitForIdle()
        val reason = composeRule.onNodeWithText(context.getString(R.string.append_network))
        val detail = composeRule.onNodeWithText(context.getString(R.string.network_error))
        detail.assertDoesNotExist()
        reason.assertIsDisplayed().performClick()
        detail.assertIsDisplayed()
        reason.performClick()
        detail.assertDoesNotExist()
        assertEquals(1, pageTwoRequests)
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("chapter two").assertIsDisplayed()
        assertEquals(2, pageTwoRequests)
    }

    @Test
    fun retainedPoolsStillRetryARefreshFromPageOne() {
        val pages = mutableListOf<Int>()
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, page, _ ->
                pages += page
                when (pages.size) {
                    1 -> listOf(pool(1, "chapter_one", emptyList()))
                    2 -> throw IOException("limited")
                    else -> listOf(pool(2, "chapter_two", emptyList()))
                }
            },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.onNodeWithText("chapter one").assertIsDisplayed()
        composeRule.runOnIdle { controller.refresh() }
        composeRule.onNodeWithText("chapter one").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.append_limited)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.limited)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.onNodeWithText("chapter two").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(listOf(1, 1, 1), pages) }
    }

    @Test
    fun categoryAndSortControlsUpdateQuery() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> emptyList() },
        )
        composeRule.setContent { PoolBrowserScreen(controller, PoolReadingPolicy(true, Blacklist(""))) {} }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("pool_category_COLLECTION").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolCategoryFilter.COLLECTION, controller.state.value.query.category)

        composeRule.onNodeWithTag("pool_category_SERIES").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolCategoryFilter.SERIES, controller.state.value.query.category)

        composeRule.onNodeWithTag("pool_category_ALL").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolCategoryFilter.ALL, controller.state.value.query.category)

        composeRule.onNodeWithTag("pool_sort_selector").assertIsDisplayed()
        composeRule.onNodeWithText(
            context.getString(R.string.pools_sort_label, context.getString(R.string.pools_sort_updated)),
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("pool_sort_selector").performClick()
        composeRule.onNodeWithTag("pool_sort_POST_COUNT").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolSortOrder.POST_COUNT, controller.state.value.query.sortOrder)
        composeRule.onNodeWithText(
            context.getString(R.string.pools_sort_label, context.getString(R.string.pools_sort_post_count)),
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("pool_sort_selector").performClick()
        composeRule.onNodeWithTag("pool_sort_CREATED_AT").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolSortOrder.CREATED_AT, controller.state.value.query.sortOrder)

        composeRule.onNodeWithTag("pool_sort_selector").performClick()
        composeRule.onNodeWithTag("pool_sort_NAME").performClick()
        composeRule.waitForIdle()
        assertEquals(PoolSortOrder.NAME, controller.state.value.query.sortOrder)
    }

    @Test
    fun rendersCoverWhenSafeAndBlacklistPassAndPlaceholderOtherwise() {
        val pools = listOf(
            pool(1, "chapter_one", listOf(1)),
            pool(2, "chapter_two", listOf(2)),
        )
        val posts = mapOf(
            1L to post(1, rating = "s", preview = "https://img.example.org/1.jpg"),
            2L to post(2, rating = "s", tags = listOf("blocked"), preview = "https://img.example.org/2.jpg"),
        )
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> pools },
            loadPosts = { query ->
                query.removePrefix("id:").split(',').mapNotNull { posts[it.toLong()] }
            },
        )
        composeRule.setContent {
            PoolBrowserScreen(controller, PoolReadingPolicy(true, Blacklist("blocked"))) {}
        }
        composeRule.waitForIdle()
        val coverOne = context.getString(R.string.pools_cover_description, "chapter one")
        val coverTwo = context.getString(R.string.pools_cover_description, "chapter two")
        val placeholder = context.getString(R.string.pools_cover_placeholder)
        composeRule.onNodeWithContentDescription(coverOne).assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription(coverTwo).assertCountEquals(0)
        composeRule.onNode(androidx.compose.ui.test.hasText(placeholder) and androidx.compose.ui.test.hasText("chapter two"))
            .assertIsDisplayed()
    }

    @Test
    fun changingSafeModeReevaluatesDisplayedCover() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(pool(1, "chapter_one", listOf(1))) },
            loadPosts = { listOf(post(1, rating = "e", preview = "https://img.example.org/1.jpg")) },
        )
        var safe by mutableStateOf(false)
        composeRule.setContent {
            PoolBrowserScreen(controller, PoolReadingPolicy(safe, Blacklist(""))) {}
        }
        composeRule.waitForIdle()
        val coverOne = context.getString(R.string.pools_cover_description, "chapter one")
        composeRule.onNodeWithContentDescription(coverOne).assertIsDisplayed()

        composeRule.runOnIdle { safe = true }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription(coverOne).assertCountEquals(0)
        composeRule.onNodeWithText(context.getString(R.string.pools_cover_placeholder)).assertIsDisplayed()
    }

    private fun pool(id: Long, name: String, postIds: List<Int>) = PoolSummary(
        id = id,
        name = name,
        description = "",
        category = "series",
        isActive = true,
        postCount = postIds.size.toLong(),
        postIds = postIds.map(Int::toLong),
    )

    private fun post(
        id: Long,
        rating: String,
        preview: String,
        tags: List<String> = emptyList(),
    ) = Post(
        id = id,
        preview = preview,
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf("Artist"),
        tags = tags,
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
