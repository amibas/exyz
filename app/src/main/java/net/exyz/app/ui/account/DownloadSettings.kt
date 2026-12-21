package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.Downloads
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.ui.downloads.downloadLocationLabel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun DownloadSettings() {
    val context = LocalContext.current
    val store = remember(context) { SettingsRepository.get(context) }
    val settings by store.settings.collectAsStateWithLifecycle()
    val preferences = settings.downloadPreferences
    val scope = rememberCoroutineScope()
    fun update(next: DownloadPreferences) {
        store.edit { it.copy(downloadPreferences = next) }
        scope.launch(Dispatchers.IO) { Downloads.updateSettings(context, next) }
    }
    Text(
        stringResource(R.string.downloads_section),
        Modifier.padding(start = 16.dp, top = 16.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    Option(
        title = R.string.download_max_concurrent,
        hint = R.string.download_max_concurrent_hint,
        options = DownloadPreferences.MAX_CONCURRENT_OPTIONS,
        selected = preferences.maxConcurrent,
        label = { stringResource(R.string.download_max_concurrent_value, it) },
        onSelect = { update(preferences.copy(maxConcurrent = it)) },
    )
    Option(
        title = R.string.download_location,
        hint = if (preferences.location == DownloadLocation.PRIVATE) {
            R.string.download_location_private_hint
        } else {
            R.string.download_location_public_hint
        },
        options = DownloadLocation.entries,
        selected = preferences.location,
        label = { downloadLocationLabel(it) },
        onSelect = { update(preferences.copy(location = it)) },
    )
    ListItem(
        content = { Text(stringResource(R.string.download_wifi_only)) },
        supportingContent = { Text(stringResource(R.string.download_wifi_only_hint)) },
        trailingContent = { Switch(preferences.wifiOnly, onCheckedChange = null) },
        modifier = Modifier.toggleable(preferences.wifiOnly, role = Role.Switch) {
            update(preferences.copy(wifiOnly = it))
        },
    )
    ListItem(
        content = { Text(stringResource(R.string.download_notification)) },
        supportingContent = { Text(stringResource(R.string.download_notification_hint)) },
        trailingContent = { Switch(preferences.showNotification, onCheckedChange = null) },
        modifier = Modifier.toggleable(preferences.showNotification, role = Role.Switch) {
            update(preferences.copy(showNotification = it))
        },
    )
    ListItem(
        content = { Text(stringResource(R.string.download_save_notes)) },
        supportingContent = { Text(stringResource(R.string.download_save_notes_hint)) },
        trailingContent = { Switch(preferences.saveNotes, onCheckedChange = null) },
        modifier = Modifier.toggleable(preferences.saveNotes, role = Role.Switch) {
            update(preferences.copy(saveNotes = it))
        },
    )
}

@Composable
private fun <T> Option(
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
        modifier = Modifier.clickable { open = true },
    )
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Text(
                    stringResource(hint),
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (option in options) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(option == selected, role = Role.RadioButton) {
                                open = false
                                onSelect(option)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(option == selected, onClick = null)
                        Text(label(option), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
