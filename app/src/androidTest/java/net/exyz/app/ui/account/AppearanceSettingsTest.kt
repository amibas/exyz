package net.exyz.app.ui.account

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class AppearanceSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var input: InputModeManager
    private val gallery = PoolGalleryFixture()
    private val context get() = compose.activity
    private fun text(id: Int) = hasText(context.getString(id))
    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @After fun close() = gallery.close()

    private fun open(width: Int = 411, scale: Float = 1f) {
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(width.dp)) { gallery.Show(AppRoute.Settings(SettingsSection.Appearance)) }
            }
        }
    }

    @Test fun narrowLargeTextOpensSingleChoiceWithCurrentMode() {
        open(320, 2f)
        val button = role(Role.Button) and text(R.string.theme)
        compose.onNode(button and text(R.string.theme_dark)).performClick()
        compose.onNode(text(R.string.theme_dark) and role(Role.RadioButton)).assertIsSelected()
        compose.onNode(text(R.string.theme_light) and role(Role.RadioButton)).performClick()
        compose.onNode(button and text(R.string.theme_light)).assertIsDisplayed()
    }

    @Test fun ordinaryWidthShowsAllModesAndFiveNamedChoicesInline() {
        open()
        compose.onNode(text(R.string.system)).assertIsDisplayed().performClick().assertIsSelected()
        compose.onNode(text(R.string.theme_light)).assertIsDisplayed()
        compose.onNode(text(R.string.theme_dark)).assertIsDisplayed()
        val choices = listOf(R.string.demo_theme_aurora, R.string.demo_theme_peach, R.string.demo_theme_e621,
            R.string.demo_theme_blep, R.string.demo_theme_floofgens)
        for (id in choices) {
            val name = context.getString(id)
            compose.onNode(hasContentDescription(name) and role(Role.RadioButton))
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                .performTouchInput { click(center) }.assertIsSelected()
            compose.onNodeWithText(name).assertIsDisplayed()
            for (other in choices - id) {
                compose.onNodeWithContentDescription(context.getString(other)).assertIsNotSelected()
            }
        }
    }

    @Test fun navigationRowsHaveOneSwitchEachAndToggleFromEitherEnd() {
        open()
        val titles = listOf(R.string.bottom_bar_visible, R.string.bottom_bar_labels,
            R.string.bottom_bar_blur, R.string.predictive_back_animation)
        val switches = role(Role.Switch)
        compose.onAllNodes(switches, useUnmergedTree = true).assertCountEquals(4)
        titles.forEachIndexed { index, id -> compose.onAllNodes(switches)[index].assert(text(id)) }
        val labels = compose.onNode(text(R.string.bottom_bar_labels) and switches)
        labels.performScrollTo().assertIsOn().performTouchInput { click(Offset(width * .1f, centerY)) }.assertIsOff()
        labels.performTouchInput { click(Offset(width * .9f, centerY)) }.assertIsOn()
        compose.onNode(text(R.string.bottom_bar_visible) and switches).assertIsOn()
        compose.onNode(text(R.string.bottom_bar_blur) and switches).assertIsOff()
        // The edge taps leave Android in touch mode. Switch before requesting focus.
        compose.runOnIdle { check(input.requestInputMode(InputMode.Keyboard)) }
        labels.performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }
        labels.assertIsFocused()
        val blur = compose.onNode(text(R.string.bottom_bar_blur) and switches)
        val preview = compose.onNode(text(R.string.predictive_back_animation) and switches)
        val slider = compose.onNodeWithContentDescription(context.getString(R.string.corner_radius))
        labels.performKeyInput { pressKey(Key.Tab) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blur.assertIsFocused().performKeyInput { pressKey(Key.Tab) }
        } else {
            blur.assertIsNotEnabled().assert(!isFocused())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            preview.assertIsFocused().performKeyInput { pressKey(Key.Tab) }
        } else {
            preview.assertIsNotEnabled().assert(!isFocused())
        }
        slider.assertIsFocused()
    }

    @Test fun simulatedApiBoundariesKeepStoredChoicesWhileExplainingDisabledRows() {
        val sdk = androidx.compose.runtime.mutableIntStateOf(30)
        var writes = 0
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                NavigationSettings(true, {}, true, {}, true, { writes++ }, true, { writes++ }, sdk.intValue)
            }
        }
        val blur = compose.onNode(text(R.string.bottom_bar_blur))
        val preview = compose.onNode(text(R.string.predictive_back_animation))
        blur.assertIsNotEnabled().assert(text(R.string.bottom_bar_blur_unsupported)).performTouchInput { click() }
        preview.assertIsNotEnabled().assert(text(R.string.predictive_back_unsupported)).performTouchInput { click() }
        for (api in listOf(31, 33, 34, 35)) {
            compose.runOnIdle { sdk.intValue = api }
            blur.assertIsEnabled().assertIsOn()
            if (api < 34) preview.assertIsNotEnabled() else preview.assertIsEnabled().assertIsOn()
        }
        assertEquals(0, writes)
    }

    @Test fun cornerRadiusReportsPercentageOfDefaultInsteadOfFractionOfRange() {
        open(320, 2f)
        val slider = compose.onNodeWithContentDescription(context.getString(R.string.corner_radius)).performScrollTo()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(.5f)) }
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "50%"))
        compose.onNodeWithText("50%").assertIsDisplayed()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(1.5f)) }
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150%"))
        compose.onNodeWithText("150%").assertIsDisplayed()
    }

    @Test fun dragPreviewsAndCommitsOnlyOnRelease() {
        val commits = mutableListOf<Float>()
        compose.setContent { CornerRadiusSetting(1f) { commits += it } }
        val slider = compose.onNodeWithContentDescription(context.getString(R.string.corner_radius))
        slider.performTouchInput {
            down(Offset(width * .65f, centerY))
            moveTo(Offset(width * .3f, centerY))
        }
        compose.runOnIdle { assertEquals(emptyList<Float>(), commits) }
        compose.onNodeWithText("100%").assertDoesNotExist()
        slider.performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(1, commits.size)
            check(commits.single() < 1f)
        }
    }
}
