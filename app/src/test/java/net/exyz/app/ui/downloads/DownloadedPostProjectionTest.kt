package net.exyz.app.ui.downloads

import net.exyz.app.data.passesContentFilter

import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Note
import net.exyz.app.model.Site
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.projectNotes
import net.exyz.app.model.supportsNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedPostProjectionTest {
    private fun record(
        width: Int? = 1200,
        height: Int? = 1600,
        hasNotes: Boolean? = true,
    ) = DownloadRecord(
        site = Site.BLEP.id,
        postId = 77,
        filename = "blep_77_artist.png",
        mime = "image/png",
        sourceUrl = "https://static.example.org/77.png",
        artists = listOf("Artist"),
        tags = listOf("comic"),
        rating = "s",
        ext = "png",
        location = DownloadLocation.PRIVATE,
        state = DownloadState.DONE,
        localUri = "file:///private/77.png",
        width = width,
        height = height,
        hasNotes = hasNotes,
    )

    @Test
    fun localPostHydratesPersistedDimensionsHasNotesAndSite() {
        val post = record().toLocalPost()

        assertEquals(77L, post.id)
        assertEquals(Site.BLEP, post.site)
        assertEquals(1200, post.width)
        assertEquals(1600, post.height)
        assertTrue(post.hasNotes)
        assertTrue(post.supportsNotes)
    }

    @Test
    fun legacyRecordWithoutDimensionsOrHasNotesProjectsSafelyAndBecomesReadableAfterBackfill() {
        val legacy = record(width = null, height = null, hasNotes = null).toLocalPost()
        val notes = listOf(Note(1, 77, 100, 100, 200, 200, true, "Translation"))

        assertEquals(0, legacy.width)
        assertEquals(0, legacy.height)
        assertFalse(legacy.hasNotes)
        assertFalse(legacy.supportsNotes)
        assertTrue(normalizeNotes(legacy.width, legacy.height, notes).isEmpty())
        assertTrue(projectNotes(legacy.width, legacy.height, 400f, 400f, notes).isEmpty())

        val refreshed = record(width = 400, height = 400, hasNotes = true).toLocalPost()
        assertEquals(1, normalizeNotes(refreshed.width, refreshed.height, notes).size)
        assertEquals(1, projectNotes(refreshed.width, refreshed.height, 400f, 400f, notes).size)
    }

    @Test
    fun legacyRecordStillSupportsBlacklistFilteringFromStoredTagsAndRating() {
        val legacy = record(width = null, height = null, hasNotes = null)

        assertFalse(legacy.passesContentFilter(safeOnly = true, rules = Blacklist("comic")))
        assertTrue(legacy.passesContentFilter(safeOnly = false, rules = Blacklist("wolf")))
    }
}
