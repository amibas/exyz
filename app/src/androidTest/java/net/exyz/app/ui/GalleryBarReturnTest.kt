package net.exyz.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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

    @Test fun discoveryRestoresKeyboardFocusOnly() = roundTrip(AppRoute.Browse, keyboard = true)

    @Test fun searchRestoresKeyboardFocusOnly() = roundTrip(AppRoute.Search("fox"), keyboard = true)

    @Test fun narrowLargeTextKeepsClippedAnchorWhenKeyboardFocusReturns() =
        clippedAnchor(AppRoute.Browse, paginated = false)

    @Test fun narrowLargeTextKeepsManualSearchAnchorWhenKeyboardFocusReturns() =
        clippedAnchor(AppRoute.Search("fox"), paginated = true)

    private fun clippedAnchor(origin: AppRoute, paginated: Boolean): Unit = PostNavigationFixture().use { gallery ->
        gallery.order = (101L..135L).toList()
        gallery.settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(layoutMode = GalleryLayoutMode.GRID, columns = 2)) }
        gallery.pageMode(paginated)
        gallery.start(origin)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides Density(2.625f, 2f)) {
                Box(Modifier.requiredSize(320.dp, 891.dp)) { gallery.Show() }
            }
        }
        fun card(id: Int) = compose.onNode(hasText("#$id") and hasClickAction())
        compose.waitUntil(10_000) { card(101).isDisplayed() }
        val grid = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("#", substring = true)))
        val target = card(115)
        val anchor = card(113)
        grid.performScrollToIndex(14)
        compose.waitUntil(10_000) { target.isDisplayed() }
        compose.runOnIdle { check(input.requestInputMode(InputMode.Keyboard)) }
        target.performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }
        target.assertIsFocused()
        // Place the focused card near the lower edge, inside the grid's reserved bottom padding.
        grid.performScrollToIndex(12)
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 73f)) }
        fun offset() = anchor.fetchSemanticsNode().positionInRoot.y - grid.fetchSemanticsNode().positionInRoot.y
        val before = offset()
        anchor.assertIsDisplayed()
        check(before < 0f) { "Expected a clipped leading row, got $before" }
        val position = target.fetchSemanticsNode().positionInRoot
        target.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        val detail = compose.onNodeWithText(compose.activity.getString(R.string.hint_post))
        compose.waitUntil(10_000) { detail.isDisplayed() }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(10_000) { target.isDisplayed() }
        target.assertIsFocused()
        assertEquals(before, offset())
        assertEquals(position, target.fetchSemanticsNode().positionInRoot)
    }

    private fun roundTrip(origin: AppRoute, keyboard: Boolean = false): Unit = PostNavigationFixture().use { gallery ->
        gallery.order = (11L..45L).toList()
        gallery.settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(layoutMode = GalleryLayoutMode.GRID, columns = 2)) }
        gallery.pageMode(false)
        gallery.start(origin)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            gallery.Show()
        }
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
            if (keyboard) {
                compose.runOnIdle { check(input.requestInputMode(InputMode.Keyboard)) }
                card(id).performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }
                card(id).assertIsFocused().performKeyInput { pressKey(Key.Enter) }
            } else {
                card(id).performTouchInput { click() }
            }
            val detail = compose.onNodeWithText(compose.activity.getString(R.string.hint_post))
            compose.waitUntil(10_000) { detail.isDisplayed() }
            if (origin is AppRoute.Search && !shown) {
                val tag = "tag $id"
                compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .performScrollToNode(hasText(tag))
                val tagAction = compose.onNodeWithText(tag).performScrollTo()
                if (keyboard) {
                    tagAction.performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }
                    tagAction.performKeyInput { pressKey(Key.Enter) }
                } else tagAction.performClick()
                compose.waitUntil(10_000) { card(11).isDisplayed() }
                assertBar(true)
                compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.waitUntil(10_000) { detail.isDisplayed() }
            }
            if (keyboard) {
                compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            } else {
                compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).performClick()
            }
            compose.waitUntil(10_000) { card(id).isDisplayed() }
            if (keyboard) card(id).assertIsFocused() else card(id).assertIsNotFocused()
            assertBar(shown)
            assertEquals(before, card(id).fetchSemanticsNode().boundsInRoot)
        }
        compose.waitUntil(10_000) { card(11).isDisplayed() }
        assertBar(true)
        scrollTo(12)
        visit(25, shown = false)
        // A nonzero anchor can also have a visible bar after scrolling back up.
        scrollTo(6)
        visit(19, shown = true)
    }
}
