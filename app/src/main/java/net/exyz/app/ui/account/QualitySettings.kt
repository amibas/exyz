package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.VideoQuality

@Composable
internal fun MediaQualitySettings(preferences: MediaPreferences, update: (MediaPreferences) -> Unit) {
    Text(stringResource(R.string.quality_section), Modifier.padding(start = 16.dp, top = 16.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    MediaOption(R.string.quality_image, R.string.quality_image_hint, ImageQuality.entries,
        preferences.image, { imageLabel(it) }) { update(preferences.copy(image = it)) }
    MediaOption(R.string.quality_video, R.string.quality_video_hint, VideoQuality.entries,
        preferences.video, { videoLabel(it) }) { update(preferences.copy(video = it)) }
    MediaOption(R.string.fullscreen_orientation, R.string.fullscreen_orientation_hint, FullscreenOrientation.entries,
        preferences.fullscreenOrientation, { orientationLabel(it) }) { update(preferences.copy(fullscreenOrientation = it)) }
}

@Composable
private fun <T> MediaOption(
    title: Int,
    hint: Int,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    ListItem(
        content = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(hint)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label(selected), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_options)) { open = true },
    )
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(stringResource(hint), Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (option in options) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(option == selected, role = Role.RadioButton) {
                        open = false
                        onSelect(option)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(option == selected, onClick = null)
                        Text(label(option), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun orientationLabel(orientation: FullscreenOrientation): String = stringResource(when (orientation) {
    FullscreenOrientation.LANDSCAPE -> R.string.orientation_landscape
    FullscreenOrientation.PORTRAIT -> R.string.orientation_portrait
    FullscreenOrientation.SYSTEM -> R.string.orientation_system
})

@Composable
private fun imageLabel(quality: ImageQuality): String = stringResource(when (quality) {
    ImageQuality.ORIGINAL -> R.string.quality_image_original
    ImageQuality.SAMPLE -> R.string.quality_image_sample
    ImageQuality.PREVIEW -> R.string.quality_image_preview
})

@Composable
private fun videoLabel(quality: VideoQuality): String = stringResource(when (quality) {
    VideoQuality.AUTO -> R.string.quality_video_auto
    VideoQuality.ORIGINAL -> R.string.quality_video_original
    VideoQuality.MP4 -> R.string.quality_video_mp4
    VideoQuality.P720 -> R.string.quality_video_720p
    VideoQuality.P480 -> R.string.quality_video_480p
})
