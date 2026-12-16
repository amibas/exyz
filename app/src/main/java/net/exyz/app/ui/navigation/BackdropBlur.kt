package net.exyz.app.ui.navigation

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val backdropBlurSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal class BackdropState(val layer: GraphicsLayer) {
    var rootCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    var barCoordinates by mutableStateOf(Offset.Zero)
}

@Composable
internal fun BackdropBlurBox(
    blurEnabled: Boolean,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.(BackdropState) -> Unit,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val state = remember(layer) { BackdropState(layer) }
    Box(modifier) {
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { state.rootCoordinates = it }
                .drawWithContent {
                    if (blurEnabled && backdropBlurSupported) {
                        layer.record { this@drawWithContent.drawContent() }
                    }
                    drawContent()
                },
        ) { content() }
        overlay(state)
    }
}

@Composable
internal fun Modifier.glassBackdrop(
    state: BackdropState?,
    blurEnabled: Boolean,
    cornerRadius: Dp = 22.dp,
    radius: Dp = 18.dp,
): Modifier {
    val active = state != null && blurEnabled && backdropBlurSupported
    val modifier = if (state == null) this else this
        .onGloballyPositioned { state.barCoordinates = it.positionInRoot() }
        .drawBehind {
            if (!active) return@drawBehind
            val root = state?.rootCoordinates ?: return@drawBehind
            if (!root.isAttached) return@drawBehind
            val delta = state.barCoordinates - root.positionInRoot()
            val blurPx = radius.toPx()
            state.layer.renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
            val clip = Path().apply {
                addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(cornerRadius.toPx())))
            }
            clipPath(clip) {
                translate(left = -delta.x, top = -delta.y) {
                    drawLayer(state.layer)
                }
            }
        }
    return modifier
}
