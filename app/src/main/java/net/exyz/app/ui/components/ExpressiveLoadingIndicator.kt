package net.exyz.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import net.exyz.app.ui.theme.ExyzMotion
import kotlin.math.cos
import kotlin.math.sin

private const val LOBE_COUNT = 12
private const val ANGLE_STEP = 360f / LOBE_COUNT

/**
 * Material 3 Expressive loading indicator: a rounded 12-lobe shape that rotates and morphs.
 * Material 3 1.4 does not expose the loading indicator publicly yet, so draw the token shape locally.
 */
@Composable
internal fun ExpressiveLoadingIndicator(
    modifier: Modifier = Modifier.size(38.dp),
    color: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = null,
) {
    val transition = rememberInfiniteTransition(label = "expressive loading")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1280, easing = ExyzMotion.Emphasized),
            repeatMode = RepeatMode.Restart,
        ),
        label = "loading rotation",
    )
    val morph by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 760, easing = ExyzMotion.Emphasized),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "loading morph",
    )
    val describedModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else Modifier

    Canvas(modifier.then(describedModifier)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension * 0.45f
        val innerRadius = radius * (0.68f + 0.10f * morph)
        val controlRadius = radius * (1.04f - 0.03f * morph)
        val controlSpread = 10f - 2f * morph

        fun point(angle: Float, distance: Float): Offset {
            val radians = Math.toRadians(angle.toDouble())
            return Offset(
                x = center.x + distance * cos(radians).toFloat(),
                y = center.y + distance * sin(radians).toFloat(),
            )
        }

        val path = Path()
        for (index in 0 until LOBE_COUNT) {
            val lobeAngle = rotation + index * ANGLE_STEP
            val start = point(lobeAngle - ANGLE_STEP / 2f, innerRadius)
            val end = point(lobeAngle + ANGLE_STEP / 2f, innerRadius)
            val controlA = point(lobeAngle - controlSpread, controlRadius)
            val controlB = point(lobeAngle + controlSpread, controlRadius)
            if (index == 0) path.moveTo(start.x, start.y)
            path.cubicTo(controlA.x, controlA.y, controlB.x, controlB.y, end.x, end.y)
        }
        path.close()
        drawPath(path, color)
    }
}

@Composable
internal fun ContainedExpressiveLoadingIndicator(
    modifier: Modifier = Modifier.size(48.dp),
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ExpressiveLoadingIndicator(
                modifier = Modifier.fillMaxSize(0.78f),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
