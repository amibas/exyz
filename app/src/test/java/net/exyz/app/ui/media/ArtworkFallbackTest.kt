package net.exyz.app.ui.media

import net.exyz.app.model.ImageQuality
import net.exyz.app.model.Post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkFallbackTest {
    private val preview = "https://e621.net/posts/1/preview.jpg"
    private val sample = "https://e621.net/posts/1/sample.jpg"
    private val original = "https://e621.net/posts/1/original.jpg"

    private fun post(
        preview: String = this.preview,
        sample: String = this.sample,
        original: String = this.original,
        ext: String = "jpg",
    ) = Post(
        id = 1,
        preview = preview,
        sample = sample,
        original = original,
        video = "",
        ext = ext,
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
    )

    @Test
    fun originalQualityFallsBackStrictlyDownward() {
        assertEquals(
            listOf(original, sample, preview),
            post().artworkRemoteCandidates(ImageQuality.ORIGINAL),
        )
    }

    @Test
    fun sampleQualityFallsBackOnlyToPreview() {
        assertEquals(
            listOf(sample, preview),
            post().artworkRemoteCandidates(ImageQuality.SAMPLE),
        )
    }

    @Test
    fun previewQualityNeverEscalatesToSampleOrOriginal() {
        assertEquals(listOf(preview), post().artworkRemoteCandidates(ImageQuality.PREVIEW))
        assertTrue(post(preview = "").artworkRemoteCandidates(ImageQuality.PREVIEW).isEmpty())
    }

    @Test
    fun blankAndDuplicateTiersAreSkippedWithoutEscalating() {
        assertEquals(
            listOf(sample, preview),
            post(original = "", sample = sample, preview = preview).artworkRemoteCandidates(ImageQuality.ORIGINAL),
        )
        assertEquals(
            listOf(sample, preview),
            post(original = sample, sample = sample, preview = preview).artworkRemoteCandidates(ImageQuality.ORIGINAL),
        )
        assertEquals(
            listOf(preview),
            post(sample = "", preview = preview).artworkRemoteCandidates(ImageQuality.SAMPLE),
        )
    }

    @Test
    fun animatedGifThumbnailFallsBackToStaticPreview() {
        val thumbnail = post(ext = "gif").artworkThumbnail(animateGifs = true)
        assertEquals(listOf(original, preview), thumbnail.urls)
        assertEquals(preview, thumbnail.preview)
        assertFalse(thumbnail.staticFrame)
    }

    @Test
    fun stillThumbnailsPreferPreviewAndNeverEscalate() {
        assertEquals(listOf(preview), post().artworkThumbnail(animateGifs = true).urls)
        assertEquals(listOf(preview), post().artworkThumbnail(animateGifs = false).urls)
        assertEquals(listOf(sample), post(preview = "").artworkThumbnail(animateGifs = true).urls)
        val gif = post(ext = "gif").artworkThumbnail(animateGifs = false)
        assertEquals(listOf(preview), gif.urls)
        assertTrue(gif.staticFrame)
    }

    @Test
    fun fallbackMediaAndZoomNeverOfferRemoteCandidates() {
        val local = "file:///comic/1.jpg"
        assertEquals(listOf(local), post().artworkLocalCandidates(local, ImageQuality.ORIGINAL, localOnly = true))
        assertTrue(post().artworkLocalCandidates(null, ImageQuality.ORIGINAL, localOnly = true).isEmpty())
    }

    @Test
    fun brokenLocalDownloadFallsBackToRequestedRemoteChain() {
        val local = "file:///storage/emulated/0/Download/Exyz/singles/1.jpg"
        assertEquals(
            listOf(local, sample, preview),
            post().artworkLocalCandidates(local, ImageQuality.SAMPLE),
        )
        assertEquals(
            listOf(local, original, sample, preview),
            post().artworkLocalCandidates(local, ImageQuality.ORIGINAL),
        )
    }

    @Test
    fun candidateStateAdvancesDownwardUntilExhausted() {
        val state = ArtworkCandidateState.of(post().artworkRemoteCandidates(ImageQuality.ORIGINAL))
        assertEquals(original, state.current)
        assertTrue(state.canAdvance)

        val atSample = state.advance()
        assertEquals(sample, atSample.current)
        assertEquals(original, state.current)

        val atPreview = atSample.advance()
        assertEquals(preview, atPreview.current)
        assertFalse(atPreview.canAdvance)
        assertEquals(preview, atPreview.advance().current)
    }

    @Test
    fun manualRetryResetsToPrimaryUrlAndBumpsAttemptToken() {
        val initial = ArtworkCandidateState.of(post().artworkRemoteCandidates(ImageQuality.SAMPLE))
        val exhausted = initial.advance()
        assertEquals(preview, exhausted.current)
        assertFalse(exhausted.canAdvance)

        val retried = exhausted.retry()
        assertEquals(sample, retried.current)
        assertEquals(0, retried.index)
        assertEquals(initial.attempt + 1, retried.attempt)
        assertTrue(retried.canAdvance)

        val retriedAgain = retried.retry()
        assertEquals(sample, retriedAgain.current)
        assertEquals(retried.attempt + 1, retriedAgain.attempt)
    }
}
