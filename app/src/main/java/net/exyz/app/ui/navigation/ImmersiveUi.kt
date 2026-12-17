package net.exyz.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

internal class ImmersiveUiState {
    private var owners by mutableIntStateOf(0)

    val active: Boolean
        get() = owners > 0

    fun acquire() {
        owners++
    }

    fun release() {
        owners = (owners - 1).coerceAtLeast(0)
    }
}

internal val LocalImmersiveUiState = staticCompositionLocalOf<ImmersiveUiState?> { null }

@Composable
internal fun ImmersiveUi(content: @Composable () -> Unit) {
    val state = LocalImmersiveUiState.current
    DisposableEffect(state) {
        state?.acquire()
        onDispose { state?.release() }
    }
    content()
}

@Composable
internal fun ProvideImmersiveUi(
    content: @Composable (ImmersiveUiState) -> Unit,
) {
    val state = remember { ImmersiveUiState() }
    CompositionLocalProvider(LocalImmersiveUiState provides state) {
        content(state)
    }
}
