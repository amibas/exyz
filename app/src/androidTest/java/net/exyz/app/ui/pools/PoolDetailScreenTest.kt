package net.exyz.app.ui.pools

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import net.exyz.app.state.PoolDetailController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class PoolDetailScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun rendersHeaderMetadataAndCollapsibleRichDescription() {
        val pool = PoolSummary(
            id = 9,
            name = "chapter_one",
            description = "Intro paragraph\n[quote]Quoted line[/quote]\n[section,expanded=Notes]Section body[/section]",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(1, 2, 3),
            updatedAt = "2026-01-02T03:04:05Z",
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = { listOf(post(1), post(2), post(3)) },
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, back = {}, openPost = {})
            }
        }

        composeRule.onNodeWithText("chapter one").assertIsDisplayed()
        composeRule.onNodeWithText("Series").assertIsDisplayed()
        composeRule.onNodeWithText("3 posts").assertIsDisplayed()
        composeRule.onNodeWithText("Updated", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.description_title)).assertIsDisplayed()
        composeRule.onNodeWithText("Intro paragraph").assertIsDisplayed()
        composeRule.onNodeWithText("Quoted line").assertIsDisplayed()
        composeRule.onNodeWithText("Notes").assertIsDisplayed()
        composeRule.onNodeWithText("Section body").assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.tag_collapse)).performClick()
        composeRule.onNodeWithText("Intro paragraph").assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.tag_expand)).performClick()
        composeRule.onNodeWithText("Intro paragraph").assertIsDisplayed()
    }

    @Test
    fun rendersPostsInPoolOrderAndOpensArtworkDetail() {
        val pool = PoolSummary(
            id = 11,
            name = "ordered_pool",
            description = "",
            category = "collection",
            isActive = true,
            postCount = 3,
            postIds = listOf(3, 1, 2),
        )
        val posts = listOf(post(1), post(2), post(3))
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = { posts },
        )
        var openedPost: Long? = null

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    display = GalleryDisplaySettings(
                        columns = 2,
                        imageHeightPercent = 70,
                        uniformImageHeight = true,
                    ),
                    back = {},
                    openPost = { openedPost = it.id },
                )
            }
        }

        composeRule.onNodeWithText("Collection").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.description_title)).assertDoesNotExist()
        composeRule.onNodeWithText("Artist 3").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()

        val first = composeRule.onNodeWithText("Artist 3").fetchSemanticsNode().boundsInRoot
        val second = composeRule.onNodeWithText("Artist 1").fetchSemanticsNode().boundsInRoot
        val third = composeRule.onNodeWithText("Artist 2").fetchSemanticsNode().boundsInRoot
        assertComesBefore(first, second)
        assertComesBefore(second, third)

        composeRule.onNodeWithText("Artist 1").performClick()
        composeRule.runOnIdle { assertEquals(1L, openedPost) }
    }

    @Test
    fun showsFilteredEmptyStateAndLoadsNextBatchWhenMoreRemain() {
        val pool = PoolSummary(
            id = 12,
            name = "filtered_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 2,
            postIds = listOf(1, 2),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = { query ->
                query.removePrefix("id:").split(",").map { id ->
                    post(id.toLong(), rating = if (id == "1") "e" else "s")
                }
            },
            batchSize = 1,
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    safe = true,
                    back = {},
                    openPost = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_filtered_partial)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_load_more)).performClick()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()
    }

    @Test
    fun showsRetryOnBatchErrorAndRetriesFailedBatch() {
        val pool = PoolSummary(
            id = 13,
            name = "retry_pool",
            description = "",
            category = "collection",
            isActive = true,
            postCount = 2,
            postIds = listOf(1, 2),
        )
        var fail = true
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = {
                if (fail) throw IOException("network")
                listOf(post(1), post(2))
            },
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, back = {}, openPost = {})
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_error)).assertIsDisplayed()
        composeRule.runOnIdle { fail = false }
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()
    }

    private fun assertComesBefore(first: Rect, second: Rect) {
        val before = first.top < second.top - 1f ||
            (kotlin.math.abs(first.top - second.top) <= 1f && first.left < second.left)
        assertTrue("expected $first before $second", before)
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
        artists = listOf("Artist $id"),
        tags = tags,
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
