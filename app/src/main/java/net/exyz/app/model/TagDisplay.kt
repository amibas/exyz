package net.exyz.app.model

internal data class TagDisplay(
    val grouped: Boolean,
    val expanded: Boolean,
    val counts: Boolean,
    val actions: Boolean,
    val colors: Boolean,
)
