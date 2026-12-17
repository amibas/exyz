package net.exyz.app.model

enum class ImageQuality { ORIGINAL, SAMPLE, PREVIEW }

enum class VideoQuality { AUTO, ORIGINAL, MP4, P720, P480 }

enum class FullscreenOrientation { LANDSCAPE, PORTRAIT, SYSTEM }

data class MediaPreferences(
    val image: ImageQuality = ImageQuality.SAMPLE,
    val video: VideoQuality = VideoQuality.AUTO,
    val fullscreenOrientation: FullscreenOrientation = FullscreenOrientation.LANDSCAPE,
)

internal fun Post.resolveImage(quality: ImageQuality): String = when (quality) {
    ImageQuality.ORIGINAL -> original.ifBlank { sample }.ifBlank { preview }
    ImageQuality.SAMPLE -> if (ext.equals("gif", ignoreCase = true) && original.isNotBlank()) {
        original
    } else {
        sample.ifBlank { preview }.ifBlank { original }
    }
    ImageQuality.PREVIEW -> preview.ifBlank { sample }.ifBlank { original }
}

private fun Post.allVideoSources(): List<VideoSource> {
    val known = videoSources.filter { it.url.isNotBlank() }
    if (known.isNotEmpty()) return known
    return if (video.isNotBlank()) listOf(VideoSource("video", video)) else emptyList()
}

internal fun Post.displayVideoSources(): List<VideoSource> =
    allVideoSources().distinctBy { it.url }

internal fun Post.resolveVideoSource(preference: VideoQuality): VideoSource? {
    val sources = allVideoSources()
    if (sources.isEmpty()) return null
    fun source(kind: String) = sources.firstOrNull { it.kind.equals(kind, ignoreCase = true) }
    val samples = sources.filter { source ->
        source.kind.length > 1 && source.kind.endsWith("p", ignoreCase = true) &&
            source.kind.dropLast(1).toIntOrNull() != null
    }.sortedByDescending { it.height.takeIf { h -> h > 0 } ?: it.kind.dropLast(1).toInt() }

    fun auto(): VideoSource? = source("mp4") ?: source("720p") ?: source("480p") ?: samples.firstOrNull() ?: source("original") ?: sources.first()
    fun atMost(maxHeight: Int): VideoSource? =
        samples.filter { (it.height.takeIf { h -> h > 0 } ?: it.kind.dropLast(1).toInt()) <= maxHeight }.firstOrNull()
            ?: samples.lastOrNull()
    return when (preference) {
        VideoQuality.AUTO -> auto()
        VideoQuality.ORIGINAL -> source("original") ?: auto()
        VideoQuality.MP4 -> source("mp4") ?: auto()
        VideoQuality.P720 -> atMost(720) ?: auto()
        VideoQuality.P480 -> atMost(480) ?: auto()
    }
}
