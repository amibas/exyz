package net.exyz.app.ui.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import net.exyz.app.R
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.VideoSource
import net.exyz.app.ui.account.MediaQualitySettings
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MediaActionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private fun label(id: Int) = ui.activity.getString(id)
    private fun role(value: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, value)
    private fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    @Test fun loopSwitchAndTextToggleOnceAndVolumeFollowsSliderAndMute() {
        val changes = mutableListOf<Boolean>()
        val player = ui.runOnIdle { ExoPlayer.Builder(ui.activity).build().apply { volume = .5f } }
        try {
            val sources = listOf(VideoSource("720p", "one"), VideoSource("480p", "two"))
            ui.setContent {
                ExyzTheme { PlaybackActions(player, sources, null, {}, onLoopChanged = { changes += it }) }
            }
            ui.onAllNodes(isToggleable()).assertCountEquals(1)
            ui.onAllNodes(hasClickAction()).assertCountEquals(3)
            ui.onNodeWithContentDescription(label(R.string.quality_video)).assertDoesNotExist()
            val loop = ui.onNodeWithText(label(R.string.video_loop)).assert(role(Role.Switch)).assertIsOff()
            loop.performTouchInput { click(Offset(width * .8f, centerY)) }.assertIsOn()
            ui.runOnIdle { assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode) }
            loop.performTouchInput { click(Offset(width * .12f, centerY)) }.assertIsOff()
            ui.runOnIdle {
                assertEquals(listOf(true, false), changes)
                assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
            }
            val named = hasContentDescription(label(R.string.video_volume))
            val button = ui.onNode(named and role(Role.Button))
            button.assert(state("50%")).performClick()
            val slider = ui.onNode(named and SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            slider.assert(state("50%")).performSemanticsAction(SemanticsActions.SetProgress) { check(it(.75f)) }
            slider.assert(state("75%"))
            button.assert(state("75%"))
            ui.runOnIdle { assertEquals(.75f, player.volume, .001f) }
            ui.onNodeWithContentDescription(label(R.string.video_mute)).performClick()
            slider.assert(state("0%"))
            ui.onNodeWithContentDescription(label(R.string.video_unmute)).performClick()
            slider.assert(state("75%"))
        } finally {
            ui.runOnIdle { player.release() }
        }
    }

    @Test fun eachSelectorOpensSingleChoiceAndReflectsTheResult() {
        var preferences by mutableStateOf(MediaPreferences())
        ui.setContent {
            ExyzTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MediaQualitySettings(preferences) { preferences = it }
                }
            }
        }
        ui.onAllNodes(hasClickAction()).assertCountEquals(3)
        fun choose(title: Int, current: Int, next: Int) {
            val row = hasText(label(title)) and role(Role.Button)
            val selector = ui.onNode(row and hasText(label(current))).performScrollTo()
            assertEquals(label(R.string.open_options), selector.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            selector.performClick()
            val radio = role(Role.RadioButton)
            ui.onNode(radio and isSelected()).assertTextEquals(label(current))
            ui.onNode(radio and hasText(label(next))).performClick()
            ui.onNode(row and hasText(label(next))).assertExists()
            ui.onAllNodes(radio).assertCountEquals(0)
        }
        choose(R.string.quality_image, R.string.quality_image_sample, R.string.quality_image_preview)
        choose(R.string.quality_video, R.string.quality_video_auto, R.string.quality_video_original)
        choose(R.string.fullscreen_orientation, R.string.orientation_landscape, R.string.orientation_portrait)
    }
}
