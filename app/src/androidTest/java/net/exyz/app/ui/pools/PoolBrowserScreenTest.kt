package net.exyz.app.ui.pools

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.model.PoolSummary
import net.exyz.app.state.PoolBrowserController
import org.junit.Rule
import org.junit.Test

class PoolBrowserScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersFormattedPoolCardAndMetadata() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> listOf(PoolSummary(1, "chapter_one", "A short description", "series", true, 4, emptyList())) },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.onNodeWithText("chapter one").assertIsDisplayed()
        composeRule.onNodeWithText("Series").assertIsDisplayed()
        composeRule.onNodeWithText("4 posts").assertIsDisplayed()
        composeRule.onNodeWithText("A short description").assertIsDisplayed()
        composeRule.onNodeWithText("End of pools").assertIsDisplayed()
    }

    @Test
    fun showsRetryActionWhenLoadingFails() {
        val controller = PoolBrowserController(
            CoroutineScope(Dispatchers.Unconfined),
            loadPools = { _, _, _ -> throw java.io.IOException("network") },
        )
        composeRule.setContent { PoolBrowserScreen(controller) {} }
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
    }
}
