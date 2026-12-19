package net.exyz.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.exyz.app.ui.theme.ExyzMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

@Stable
internal class EndDrawerState(initialOpen: Boolean = false) {
    var progress by mutableFloatStateOf(if (initialOpen) 1f else 0f)
        private set
    var targetOpen by mutableStateOf(initialOpen)
        private set
    private var animationJob: Job? = null

    val isOpen: Boolean get() = progress > 0f || targetOpen
    val isClosed: Boolean get() = progress == 0f && !targetOpen

    fun snapBy(deltaFraction: Float) {
        animationJob?.cancel()
        animationJob = null
        progress = (progress + deltaFraction).coerceIn(0f, 1f)
        targetOpen = progress >= 0.5f
    }

    fun open(scope: CoroutineScope) = animateTo(true, scope)

    fun close(scope: CoroutineScope) = animateTo(false, scope)

    fun settle(openVelocityPxPerSec: Float, velocityThresholdPxPerSec: Float, scope: CoroutineScope) {
        val shouldOpen = when {
            openVelocityPxPerSec > velocityThresholdPxPerSec -> true
            openVelocityPxPerSec < -velocityThresholdPxPerSec -> false
            else -> progress >= 0.5f
        }
        animateTo(shouldOpen, scope)
    }

    private fun animateTo(open: Boolean, scope: CoroutineScope) {
        animationJob?.cancel()
        targetOpen = open
        val target = if (open) 1f else 0f
        val spec = if (open) {
            tween<Float>(256, easing = ExyzMotion.EmphasizedDecelerate)
        } else {
            tween<Float>(200, easing = ExyzMotion.EmphasizedAccelerate)
        }
        animationJob = scope.launch {
            animate(
                initialValue = progress,
                targetValue = target,
                animationSpec = spec,
            ) { value, _ ->
                progress = value
            }
        }
    }

    companion object {
        val Saver: Saver<EndDrawerState, Boolean> = Saver(
            save = { it.targetOpen },
            restore = { EndDrawerState(it) },
        )
    }
}

@Composable
internal fun rememberEndDrawerState(initialOpen: Boolean = false): EndDrawerState =
    rememberSaveable(saver = EndDrawerState.Saver) { EndDrawerState(initialOpen) }

/**
 * End-edge modal drawer that only claims end-to-start horizontal drags while closed,
 * leaving start-to-end drags unconsumed so an outer start-edge ModalNavigationDrawer can open.
 */
@Composable
internal fun EndModalDrawer(
    drawerState: EndDrawerState,
    gesturesEnabled: Boolean,
    drawerContent: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    scrimColor: Color = DrawerDefaults.scrimColor,
    closeContentDescription: String? = null,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val direction = LocalLayoutDirection.current
    val isRtl = direction == LayoutDirection.Rtl
    val oppositeDirection = if (isRtl) LayoutDirection.Ltr else LayoutDirection.Rtl
    val currentGesturesEnabled by rememberUpdatedState(gesturesEnabled)

    BackHandler(enabled = drawerState.isOpen) {
        drawerState.close(scope)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val maxSheetWidthPx = with(density) { 360.dp.toPx() }
        val estimatedWidthPx = (constraints.maxWidth * 0.94f).coerceAtMost(maxSheetWidthPx).coerceAtLeast(1f)
        var measuredWidthPx by rememberSaveable { mutableFloatStateOf(0f) }
        val sheetWidthPx = if (measuredWidthPx > 0f) measuredWidthPx else estimatedWidthPx
        val currentSheetWidthPx by rememberUpdatedState(sheetWidthPx)

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(drawerState, isRtl) {
                    val touchSlop = viewConfiguration.touchSlop
                    val velocityThreshold = 400.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!currentGesturesEnabled && drawerState.isClosed) return@awaitEachGesture
                        val pointerId = down.id
                        var totalDx = 0f
                        var totalDy = 0f
                        var dragging = false
                        var settled = false
                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPosition(down.uptimeMillis, down.position)
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    if (dragging) {
                                        change.consume()
                                        val vx = velocityTracker.calculateVelocity().x
                                        val openVelocity = if (isRtl) vx else -vx
                                        drawerState.settle(openVelocity, velocityThreshold, scope)
                                        settled = true
                                    }
                                    break
                                }
                                if (!dragging) {
                                    if (change.isConsumed) break
                                    val delta = change.positionChange()
                                    totalDx += delta.x
                                    totalDy += delta.y
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    if (abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx)) {
                                        break
                                    }
                                    if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                                        val openTotal = if (isRtl) totalDx else -totalDx
                                        if (drawerState.isClosed && openTotal <= 0f) {
                                            break
                                        }
                                        dragging = true
                                        change.consume()
                                        val width = currentSheetWidthPx.coerceAtLeast(1f)
                                        val postSlop = openTotal - sign(openTotal) * touchSlop
                                        drawerState.snapBy(postSlop / width)
                                    }
                                } else {
                                    if (change.isConsumed) break
                                    val step = change.positionChange()
                                    if (step != Offset.Zero) {
                                        change.consume()
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val width = currentSheetWidthPx.coerceAtLeast(1f)
                                        val openStep = if (isRtl) step.x else -step.x
                                        drawerState.snapBy(openStep / width)
                                    }
                                }
                            }
                        } finally {
                            if (dragging && !settled) {
                                drawerState.settle(0f, velocityThreshold, scope)
                            }
                        }
                    }
                },
        ) {
            content()

            if (drawerState.isOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(scrimColor.copy(alpha = scrimColor.alpha * drawerState.progress))
                        .semantics {
                            if (closeContentDescription != null) contentDescription = closeContentDescription
                            onClick {
                                drawerState.close(scope)
                                true
                            }
                        }
                        .pointerInput(drawerState) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed) break
                                    if ((change.position - down.position).getDistance() > touchSlop) break
                                    if (!change.pressed) {
                                        change.consume()
                                        drawerState.close(scope)
                                        break
                                    }
                                }
                            }
                        },
                )

                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .onSizeChanged { if (it.width > 0) measuredWidthPx = it.width.toFloat() }
                        .offset {
                            val hiddenPx = ((1f - drawerState.progress) * currentSheetWidthPx).roundToInt()
                            IntOffset(x = if (isRtl) -hiddenPx else hiddenPx, y = 0)
                        },
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides oppositeDirection) {
                        ModalDrawerSheet(
                            modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(.94f),
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                                drawerContent()
                            }
                        }
                    }
                }
            }
        }
    }
}
