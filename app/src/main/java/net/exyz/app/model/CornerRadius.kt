package net.exyz.app.model

internal const val MIN_CORNER_RADIUS_SCALE = 0f
internal const val DEFAULT_CORNER_RADIUS_SCALE = 1f
internal const val MAX_CORNER_RADIUS_SCALE = 1.5f

internal fun normalizeCornerRadiusScale(value: Float): Float =
    if (value.isFinite()) value.coerceIn(MIN_CORNER_RADIUS_SCALE, MAX_CORNER_RADIUS_SCALE)
    else DEFAULT_CORNER_RADIUS_SCALE
