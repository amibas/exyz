package net.exyz.app.model

data class VideoSource(
    val kind: String,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val codec: String = "",
    val size: Long = 0,
)
