package net.exyz.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay

/** Reserve the icon slot immediately. The operation's text owns accessibility feedback. */
@Composable
internal fun OperationIndicator(
    busy: Boolean,
    size: Dp,
    color: Color = MaterialTheme.colorScheme.primary,
    idleIcon: @Composable () -> Unit = {},
) {
    var visible by remember(busy) { mutableStateOf(false) }
    if (busy) {
        LaunchedEffect(Unit) {
            delay(180)
            visible = true
        }
    }
    Box(Modifier.size(size).clearAndSetSemantics {}) {
        if (visible) ExpressiveLoadingIndicator(Modifier.size(size), color) else idleIcon()
    }
}
