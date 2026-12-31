package net.exyz.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import net.exyz.app.R
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GalleryBarReturnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun discoveryRestoresHiddenAndShownBar() = roundTrip(AppRoute.Browse)

    @Test fun searchRestoresItsOwnBarAfterAnotherSearch() = roundTrip(AppRoute.Search("fox"))

    private fun roundTrip(origin: AppRoute): Unit = PostNavigationFixture().use { gallery ->
        gallery.order = (11L..45L).toList()
        gallery.settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(layoutMode = GalleryLayoutMode.GRID, columns = 2)) }
        gallery.pageMode(false)
        gallery.start(origin)
        compose.setContent { gallery.Show() }
        fun card(id: Int) = compose.onNode(hasText("#$id") and hasClickAction())
        fun assertBar(shown: Boolean) {
            val items = compose.onAllNodes(hasText(compose.activity.getString(R.string.popular)) and hasClickAction())
            assertEquals(shown, items.fetchSemanticsNodes().indices.any { items[it].isDisplayed() })
        }
        fun scrollTo(index: Int) {
            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("#", substring = true)))
                .performScrollToIndex(index)
            card(11 + index).assertIsDisplayed()
        }
        fun visit(id: Int, shown: Boolean) {
            assertBar(shown)
            val before = card(id).fetchSemanticsNode().boundsInRoot
            card(id).performSemanticsAction(SemanticsActions.OnClick)
            val detail = compose.onNodeWithText(compose.activity.getString(R.string.hint_post))
            compose.waitUntil(10_000) { detail.isDisplayed() }
            if (origin is AppRoute.Search && !shown) {
                val tag = "tag $id"
                compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .performScrollToNode(hasText(tag))
                compose.onNodeWithText(tag).performScrollTo().performClick()
                compose.waitUntil(10_000) { card(11).isDisplayed() }
                assertBar(true)
                compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.waitUntil(10_000) { detail.isDisplayed() }
            }
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).performClick()
            compose.waitUntil(10_000) { card(id).isDisplayed() }
            assertBar(shown)
            assertEquals(before, card(id).fetchSemanticsNode().boundsInRoot)
        }
        compose.waitUntil(10_000) { card(11).isDisplayed() }
        assertBar(true)
        scrollTo(12)
        visit(23, shown = false)
        // A nonzero anchor can also have a visible bar after scrolling back up.
        scrollTo(6)
        visit(17, shown = true)
    }
}
