package net.exyz.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing

internal object ExyzMotion {
    /** Material 3 emphasized cubic-bezier for movement and shared-axis transitions. */
    val Emphasized = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
}
