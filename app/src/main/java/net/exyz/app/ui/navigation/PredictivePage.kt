package net.exyz.app.ui.navigation

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.LocalCornerScale
import net.exyz.app.ui.theme.appCornerShape
import kotlinx.coroutines.CancellationException

@Composable
internal fun PredictivePage(
    enabled: Boolean,
    back: () -> Unit,
    preview: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var progress by remember { mutableFloatStateOf(0f) }
    var direction by remember { mutableFloatStateOf(1f) }
    val amount = animateFloatAsState(
        progress,
        if (progress == 0f) tween(180, easing = ExyzMotion.EmphasizedDecelerate) else snap(),
        label = "back progress",
    )
    val showPreview by remember { derivedStateOf { amount.value > 0f } }
    val cornerScale = LocalCornerScale.current
    Box(Modifier.fillMaxSize()) {
        if (showPreview) preview()
        PredictiveBackHandler(enabled) { events ->
            try {
                events.collect { event ->
                    direction = if (event.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                    progress = event.progress.coerceIn(0f, 1f)
                }
                progress = 0f
                back()
            } catch (cancel: CancellationException) {
                progress = 0f
                throw cancel
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val fraction = amount.value
            scaleX = 1f - .12f * fraction
            scaleY = scaleX
            translationX = direction * fraction * size.width * .15f
            clip = fraction > 0f
            if (clip) shape = appCornerShape(cornerScale, (26 * fraction).dp)
        }) { content() }
    }
}
