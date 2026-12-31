package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement

@Composable
internal fun ShortcutSettings(
    bookmark: ActionPlacement,
    favorite: ActionPlacement,
    onChange: (bookmark: ActionPlacement, favorite: ActionPlacement) -> Unit,
) {
    Text(
        stringResource(R.string.card_shortcuts),
        Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.titleSmall,
    )
    PlacementRow(Icons.Default.Star, stringResource(R.string.local_bookmark), bookmark) {
        onChange(it, favorite)
    }
    PlacementRow(Icons.Default.Favorite, stringResource(R.string.remote_favorite), favorite) {
        onChange(bookmark, it)
    }
}

@Composable
private fun PlacementRow(icon: ImageVector, title: String, value: ActionPlacement, change: (ActionPlacement) -> Unit) {
    var dialog by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_options)) { dialog = true }
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            null,
            Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(
                placementName(value),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null,
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (dialog) AlertDialog(
        onDismissRequest = { dialog = false },
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup()) {
                for (choice in ActionPlacement.entries) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(
                            selected = choice == value,
                            role = Role.RadioButton,
                        ) {
                            change(choice)
                            dialog = false
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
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
