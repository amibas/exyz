package net.exyz.app.ui.media

import net.exyz.app.model.ImageQuality
import net.exyz.app.model.Post

internal fun cleanArtworkCandidates(urls: Iterable<String?>): List<String> =
    urls.asSequence()
        .mapNotNull { it?.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

internal fun artworkCandidates(vararg urls: String?): List<String> =
    cleanArtworkCandidates(urls.asList())

internal fun Post.artworkRemoteCandidates(quality: ImageQuality): List<String> = when (quality) {
    ImageQuality.ORIGINAL -> artworkCandidates(original, sample, preview)
    ImageQuality.SAMPLE ->
        if (ext.equals("gif", ignoreCase = true) && original.isNotBlank()) {
            artworkCandidates(original, sample, preview)
        } else {
            artworkCandidates(sample, preview)
        }
    ImageQuality.PREVIEW -> artworkCandidates(preview)
}

internal fun Post.artworkLocalCandidates(localUri: String?, quality: ImageQuality, localOnly: Boolean = false): List<String> =
    if (localOnly) artworkCandidates(localUri) else cleanArtworkCandidates(listOf(localUri) + artworkRemoteCandidates(quality))

internal data class ArtworkThumbnail(val urls: List<String>, val preview: String?, val staticFrame: Boolean)

internal fun Post.artworkThumbnail(animateGifs: Boolean): ArtworkThumbnail {
    val isGif = ext.equals("gif", ignoreCase = true)
    val thumbnail = preview.ifBlank { sample }.ifBlank { if (isGif) original else "" }
    if (isGif && animateGifs && original.isNotBlank()) {
        return ArtworkThumbnail(artworkCandidates(original, preview), thumbnail, staticFrame = false)
    }
    return ArtworkThumbnail(artworkCandidates(thumbnail), preview = null, staticFrame = isGif && !animateGifs)
}

/** Ordered, strictly downward candidate list with its active index and manual retry attempt token. */
internal data class ArtworkCandidateState(
    val candidates: List<String>,
    val index: Int = 0,
    val attempt: Int = 0,
) {
    val current: String? get() = candidates.getOrNull(index)
    val canAdvance: Boolean get() = index < candidates.lastIndex

    fun advance(): ArtworkCandidateState = if (canAdvance) copy(index = index + 1) else this

    fun retry(): ArtworkCandidateState = copy(index = 0, attempt = attempt + 1)

    companion object {
        fun of(urls: Iterable<String?>): ArtworkCandidateState =
            ArtworkCandidateState(cleanArtworkCandidates(urls))
    }
}
