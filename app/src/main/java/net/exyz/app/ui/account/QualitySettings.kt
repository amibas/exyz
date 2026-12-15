package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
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
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.VideoQuality

private enum class QualityTab { IMAGE, VIDEO }

@Composable
internal fun MediaQualitySettings(preferences: MediaPreferences, update: (MediaPreferences) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf<QualityTab?>(null) }
    Text(stringResource(R.string.quality_section), Modifier.padding(start = 16.dp, top = 16.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    QualitySettingRow(
        label = R.string.quality_image,
        hint = R.string.quality_image_hint,
        value = imageLabel(preferences.image),
        onClick = { dialog = QualityTab.IMAGE },
    )
    QualitySettingRow(
        label = R.string.quality_video,
        hint = R.string.quality_video_hint,
        value = videoLabel(preferences.video),
        onClick = { dialog = QualityTab.VIDEO },
    )
    when (dialog) {
        QualityTab.IMAGE -> QualityOptionsDialog(
            title = R.string.quality_image,
            hint = R.string.quality_image_hint,
            options = ImageQuality.entries,
            selected = preferences.image,
            label = { imageLabel(it) },
            onSelect = { update(preferences.copy(image = it)); dialog = null },
            onDismiss = { dialog = null },
        )
        QualityTab.VIDEO -> QualityOptionsDialog(
            title = R.string.quality_video,
            hint = R.string.quality_video_hint,
            options = VideoQuality.entries,
            selected = preferences.video,
            label = { videoLabel(it) },
            onSelect = { update(preferences.copy(video = it)); dialog = null },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
}

@Composable
private fun QualitySettingRow(label: Int, hint: Int, value: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(stringResource(hint)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(value, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun <T> QualityOptionsDialog(
    title: Int,
    hint: Int,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Text(stringResource(hint), Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (option in options) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(option == selected, role = Role.RadioButton) {
                        onSelect(option)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(option == selected, onClick = null)
                        Text(label(option), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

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
