package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import net.exyz.app.model.TagDisplay

@Composable
internal fun TagDisplaySettings(display: TagDisplay, update: (TagDisplay) -> Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    ListItem(
        content = { Text(stringResource(R.string.tag_settings)) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_options)) { show = true },
    )
    if (show) TagDisplayDialog(display, update) { show = false }
}

@Composable
internal fun TagDisplayDialog(display: TagDisplay, update: (TagDisplay) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.tag_settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Option(R.string.tag_grouped, display.grouped) { update(display.copy(grouped = it)) }
                Option(R.string.tag_expanded, display.expanded) { update(display.copy(expanded = it)) }
                Option(R.string.tag_counts, display.counts) { update(display.copy(counts = it)) }
                Option(R.string.tag_actions, display.actions) { update(display.copy(actions = it)) }
                Option(R.string.tag_colors, display.colors) { update(display.copy(colors = it)) }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Option(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, onCheckedChange = null)
    }
}
