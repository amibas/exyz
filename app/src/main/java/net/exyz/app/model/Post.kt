package net.exyz.app.model

data class Post(
    val id: Long,
    val preview: String,
    val sample: String,
    val original: String,
    val video: String,
    val videoSources: List<VideoSource> = emptyList(),
    val ext: String,
    val width: Int,
    val height: Int,
    val score: Int,
    val favorites: Int,
    val rating: String,
    val artists: List<String>,
    val tags: List<String>,
    val description: String,
    val favorited: Boolean,
    val tagGroups: Map<String, Int> = emptyMap(),
    val uploaderId: Long = 0,
    val uploaderName: String = "",
)
