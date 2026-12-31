package net.exyz.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import net.exyz.app.ui.theme.appFullCorner

@Composable
internal fun <T> ToggleButtonGroup(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    maxGroupWidth: Dp = (options.size * 116).dp,
    wrapLabels: Boolean = false,
) {
    val contentAlignment = when (alignment) {
        Alignment.Start -> Alignment.CenterStart
        Alignment.End -> Alignment.CenterEnd
        else -> Alignment.Center
    }
    val baseShape = appFullCorner()
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = contentAlignment) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.widthIn(max = maxGroupWidth).fillMaxWidth(),
        ) {
            options.forEachIndexed { index, (value, label) ->
                val checked = value == selected
                SegmentedButton(
                    selected = checked,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = options.size,
                        baseShape = baseShape,
                    ),
                    icon = { SegmentedButtonDefaults.Icon(active = checked) },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    label = {
                        Text(
                            label,
                            maxLines = if (wrapLabels) Int.MAX_VALUE else 1,
                            overflow = if (wrapLabels) TextOverflow.Clip else TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                )
            }
        }
    }
}
