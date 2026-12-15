package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.CardActions

@Composable
internal fun ShortcutSettings(actions: CardActions, update: (CardActions) -> Unit) {
    Text(stringResource(R.string.card_shortcuts), Modifier.padding(start = 16.dp, top = 16.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    PlacementRow(Icons.Default.Star, stringResource(R.string.local_bookmark), actions.bookmark) {
        update(actions.copy(bookmark = it))
    }
    PlacementRow(Icons.Default.Favorite, stringResource(R.string.remote_favorite), actions.favorite) {
        update(actions.copy(favorite = it))
    }
}

@Composable
private fun PlacementRow(icon: ImageVector, title: String, value: ActionPlacement, change: (ActionPlacement) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(placementName(value)) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable { dialog = true },
    )
    if (dialog) AlertDialog(
        onDismissRequest = { dialog = false },
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup()) {
                for (choice in ActionPlacement.entries) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(choice == value, role = Role.RadioButton) {
                        change(choice)
                        dialog = false
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(choice == value, onClick = null)
                        Text(placementName(choice), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton({ dialog = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun placementName(placement: ActionPlacement) = stringResource(when (placement) {
    ActionPlacement.TITLE -> R.string.beside_title
    ActionPlacement.IMAGE -> R.string.over_image
    ActionPlacement.HIDDEN -> R.string.hide_shortcut
})
