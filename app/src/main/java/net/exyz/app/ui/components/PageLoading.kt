package net.exyz.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp

@Composable
internal fun PageLoading(@StringRes label: Int, modifier: Modifier, refreshing: Boolean = false) {
    if (!rememberDelayedLoading(true)) return
    val description = stringResource(label)
    Box(modifier, contentAlignment = Alignment.Center) {
        val status = Modifier.clearAndSetSemantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        }
        if (refreshing) ContainedExpressiveLoadingIndicator(status)
        else ExpressiveLoadingIndicator(status.size(40.dp))
    }
}
