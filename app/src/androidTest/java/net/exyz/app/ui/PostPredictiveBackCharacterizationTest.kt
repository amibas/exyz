package net.exyz.app.ui

import android.database.ContentObserver
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PostPredictiveBackCharacterizationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun appearanceSwitchControlsPreviewWithoutChangingBackStackBehavior(): Unit = PostNavigationFixture().use { g ->
        g.start(AppRoute.Account)
        compose.setContent { g.Show() }
        val appearance = compose.onNodeWithText(compose.activity.getString(R.string.appearance))
        val toggle = compose.onNodeWithText(compose.activity.getString(R.string.predictive_back_animation))
        appearance.performScrollTo().performClick()
        toggle.performScrollTo().assertIsOn()
        val original = listOf(AppRoute.Browse, AppRoute.Account, AppRoute.Settings(SettingsSection.Appearance))
        val dispatcher = compose.runOnIdle { compose.activity.navigationEventDispatcher }
        val input = DirectNavigationEventInput()
        compose.runOnIdle { dispatcher.addInput(input) }
        fun dragBack() {
            compose.runOnIdle { input.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT)) }
            compose.runOnIdle { input.backProgressed(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = .5f)) }
            compose.waitForIdle()
        }
        try {
            toggle.performClick().assertIsOff()
            val restingBounds = toggle.fetchSemanticsNode().boundsInRoot
            dragBack()
            assertEquals(restingBounds, toggle.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText(compose.activity.getString(R.string.gallery_display_settings)).assertDoesNotExist()
            compose.runOnIdle { input.backCancelled() }
            toggle.assertIsOff()
            assertEquals(original, g.stack.toList())
            dragBack()
            compose.runOnIdle { input.backCompleted() }
            appearance.assertIsDisplayed()
            assertEquals(original.dropLast(1), g.stack.toList())
            appearance.performClick()
            toggle.performScrollTo().assertIsOff().performClick().assertIsOn()
            val left = toggle.fetchSemanticsNode().boundsInRoot.left
            dragBack()
            val displacement = toggle.fetchSemanticsNode().boundsInRoot.left - left
            val width = compose.activity.window.decorView.width.toFloat()
            check(kotlin.math.abs(displacement - width * .5f) < 3f) {
                "Halfway back gesture moved $displacement px, expected ${width * .5f} px"
            }
            compose.runOnIdle { input.backCancelled() }
            toggle.assertIsOn()
            assertEquals(original, g.stack.toList())
        } finally {
            compose.runOnIdle { dispatcher.removeInput(input) }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun systemZeroScalePausesPreviewWithoutOverwritingAppPreference(): Unit = PostNavigationFixture().use { g ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val originalScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val dispatcher = compose.runOnIdle { compose.activity.navigationEventDispatcher }
        val input = DirectNavigationEventInput()
        compose.runOnIdle { dispatcher.addInput(input) }
        try {
            setAnimatorDurationScale(1f)
            g.start(AppRoute.Account)
            compose.setContent { g.Show() }
            val appearance = compose.onNodeWithText(compose.activity.getString(R.string.appearance))
            val toggle = compose.onNodeWithText(compose.activity.getString(R.string.predictive_back_animation))
            appearance.performScrollTo().performClick()
            toggle.performScrollTo().assertIsOn()
            val restingLeft = toggle.fetchSemanticsNode().boundsInRoot.left
            fun dragBack() {
                compose.runOnIdle { input.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT)) }
                compose.runOnIdle { input.backProgressed(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = .5f)) }
                compose.waitForIdle()
            }
            val previousPage = compose.onNodeWithText(compose.activity.getString(R.string.gallery_display_settings))
            fun assertPreview(enabled: Boolean) {
                dragBack()
                if (enabled) {
                    check(toggle.fetchSemanticsNode().boundsInRoot.left > restingLeft)
                } else {
                    assertEquals(restingLeft, toggle.fetchSemanticsNode().boundsInRoot.left)
                    previousPage.assertDoesNotExist()
                }
                compose.runOnIdle { input.backCancelled() }
                assertEquals(restingLeft, toggle.fetchSemanticsNode().boundsInRoot.left)
            }
            assertPreview(true)
            setAnimatorDurationScale(0f)
            assertPreview(false)
            toggle.assertIsOn()
            setAnimatorDurationScale(1f)
            assertPreview(true)
            toggle.assertIsOn().performClick().assertIsOff()
            setAnimatorDurationScale(0f)
            assertPreview(false)
            setAnimatorDurationScale(1f)
            assertPreview(false)
            toggle.assertIsOff().performClick().assertIsOn()
            assertPreview(true)
            toggle.assertIsOn()
        } finally {
            try {
                compose.runOnIdle { dispatcher.removeInput(input) }
            } finally {
                setAnimatorDurationScale(originalScale)
            }
        }
    }

    private fun setAnimatorDurationScale(scale: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        if (Settings.Global.getFloat(resolver, key, 1f) == scale) return
        // Wait for the main-thread change notification before draining Compose work.
        val changed = CountDownLatch(1)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                if (Settings.Global.getFloat(resolver, key, 1f) == scale) changed.countDown()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        try {
            val command = instrumentation.uiAutomation.executeShellCommand("settings put global $key $scale")
            ParcelFileDescriptor.AutoCloseInputStream(command).use { check(it.readBytes().isEmpty()) { "Unexpected output from settings put" } }
            check(changed.await(5, TimeUnit.SECONDS)) { "No animator scale notification for $scale" }
        } finally {
            resolver.unregisterContentObserver(observer)
        }
        compose.waitForIdle()
    }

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
