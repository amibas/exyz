package net.exyz.app.ui

import android.os.Bundle
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Rule
import org.junit.Test

class PostPredictiveBackCharacterizationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun cancelledPreviewKeepsDetailAndReportsDurableWrites() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("#11").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("#11").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { g.history().any { it.postId == 11L } }
        val beforeHistory = g.history()
        val beforeStack = g.stack.toList()
        val beforeProgress = g.progress()
        compose.runOnIdle {
            val dispatcher = compose.activity.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, .1f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(80f, 0f, .4f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("postNavigation.cancelledPreview", "stackBefore=$beforeStack stackAfter=${g.stack.toList()} historyBefore=$beforeHistory historyAfter=${g.history()} progressBefore=$beforeProgress progressAfter=${g.progress()} subscriptions=${g.subscriptions()}")
        })
        compose.onNodeWithText("#11").assertExists()
    }
}
