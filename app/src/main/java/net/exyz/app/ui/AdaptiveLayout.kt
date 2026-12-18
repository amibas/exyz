package net.exyz.app.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass

internal class AdaptiveLayout(windowSize: DpSize) {
    private val sizeClass = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(
        widthDp = windowSize.width.value,
        heightDp = windowSize.height.value,
    )
    private val canUseLandscapeLayout = windowSize.width > windowSize.height &&
        sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

    val useNavigationRail = canUseLandscapeLayout &&
        sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)

    val useArtworkTwoPaneLayout = usesTwoPaneLayout(windowSize.width)

    fun usesTwoPaneLayout(contentWidth: Dp): Boolean = canUseLandscapeLayout && contentWidth >= 720.dp
}
