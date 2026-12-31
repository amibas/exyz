package net.exyz.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PostPredictiveBackCharacterizationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun cancelledPreviewKeepsDetailAndReportsDurableWrites(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        val card = hasText("#11") and hasClickAction()
        val detail = compose.onNodeWithText(compose.activity.getString(R.string.hint_post))
        compose.waitUntil(10_000) { compose.onNode(card).isDisplayed() }
        compose.onNode(card).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { detail.isDisplayed() && g.history().any { it.postId == 11L } }
        val beforeHistory = g.history()
        val beforeStack = g.stack.toList()
        val beforeProgress = g.progress()
        val dispatcher = compose.runOnIdle { compose.activity.navigationEventDispatcher }
        val input = DirectNavigationEventInput()
        compose.runOnIdle { dispatcher.addInput(input) }
        try {
            compose.runOnIdle { input.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT)) }
            compose.runOnIdle { input.backProgressed(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = .5f)) }
            compose.waitUntil(10_000) { dispatcher.transitionState.value is NavigationEventTransitionState.InProgress }
            compose.runOnIdle { input.backCancelled() }
            compose.waitForIdle()
            detail.assertIsDisplayed()
            compose.onNodeWithText("#11").assertIsDisplayed()
            compose.onNode(card).assertDoesNotExist()
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("postNavigation.cancelledPreview", "stackBefore=$beforeStack stackAfter=${g.stack.toList()} historyBefore=$beforeHistory historyAfter=${g.history()} progressBefore=$beforeProgress progressAfter=${g.progress()} subscriptions=${g.subscriptions()}")
            })
            assertEquals(beforeStack, g.stack.toList())
            assertEquals(beforeHistory, g.history())
            assertEquals(beforeProgress, g.progress())
            compose.runOnIdle { input.backCompleted() }
            compose.waitUntil(10_000) { compose.onNode(card).isDisplayed() }
            detail.assertDoesNotExist()
        } finally {
            compose.runOnIdle { dispatcher.removeInput(input) }
        }
    }
}
