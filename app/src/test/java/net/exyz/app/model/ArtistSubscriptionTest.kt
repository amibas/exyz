package net.exyz.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistSubscriptionTest {
    @Test
    fun normalizesArtistTagsByTrimmingLowercasingAndReplacingWhitespace() {
        assertEquals("artist_name", normalizeArtistTag("  Artist_Name  "))
        assertEquals("some_artist", normalizeArtistTag("Some Artist"))
        assertEquals("some_artist", normalizeArtistTag("  Some \t  Artist \n"))
        assertEquals("artist_(name)", normalizeArtistTag("Artist_(Name)"))
    }

    @Test
    fun acceptsEligibleArtistTagsIncludingPunctuationAndUnicode() {
        assertTrue(isEligibleArtistTag("artist_name"))
        assertTrue(isEligibleArtistTag("  Some Artist  "))
        assertTrue(isEligibleArtistTag("artist_(name)"))
        assertTrue(isEligibleArtistTag("artist.name"))
        assertTrue(isEligibleArtistTag("artist_name_2"))
        assertTrue(isEligibleArtistTag("artist & friends"))
        assertTrue(isEligibleArtistTag("artist, friends!"))
        assertTrue(isEligibleArtistTag("artist/alias"))
        assertTrue(isEligibleArtistTag("画家_名前"))
        assertTrue(isEligibleArtistTag("Ärtist"))
    }

    @Test
    fun rejectsBlankAndPlaceholderArtistTags() {
        assertFalse(isEligibleArtistTag(""))
        assertFalse(isEligibleArtistTag("   "))
        assertFalse(isEligibleArtistTag("unknown_artist"))
        assertFalse(isEligibleArtistTag("  Unknown_Artist "))
        assertFalse(isEligibleArtistTag("anonymous_artist"))
        assertFalse(isEligibleArtistTag(" Anonymous_Artist "))
        assertFalse(isEligibleArtistTag("unknown_artist_signature"))
        assertFalse(isEligibleArtistTag("conditional_dnp"))
        assertFalse(isEligibleArtistTag("avoid_posting"))
        assertFalse(isEligibleArtistTag("third-party_edit"))
        assertFalse(isEligibleArtistTag("sound_warning"))
        assertFalse(isEligibleArtistTag("epilepsy_warning"))
    }

    @Test
    fun filtersNonArtistMetaTagsForEligibleAndDisplayLists() {
        assertEquals(
            listOf("kadath"),
            eligibleArtistTags(listOf("conditional_dnp", "Kadath", "third-party_edit", "kadath")),
        )
        assertEquals(
            listOf("kadath"),
            displayArtists(listOf("conditional_dnp", "kadath", "sound_warning")),
        )
        assertEquals(
            listOf("artist_a", "artist_b"),
            displayArtists(listOf("conditional_dnp", "artist_a", "artist_b")),
        )
        assertEquals(
            listOf("unknown_artist"),
            displayArtists(listOf("unknown_artist")),
        )
    }

    @Test
    fun rejectsTagsThatCouldInjectSearchMetatagsOrWildcards() {
        assertEquals(ArtistTagError.EMPTY, (validateArtistTag("   ") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.PLACEHOLDER, (validateArtistTag("unknown_artist") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.PLACEHOLDER, (validateArtistTag("anonymous_artist") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("rating:s") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("-excluded") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("wild*card") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("~or_tag") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("artist\u0000name") as ArtistTagValidation.Invalid).error)
    }

    @Test
    fun exposesNormalizedTagOnValidValidation() {
        val result = validateArtistTag("  Some Artist ")
        assertEquals(ArtistTagValidation.Valid("some_artist"), result)
        assertEquals("some_artist", (result as ArtistTagValidation.Valid).tag)
        assertEquals(
            ArtistTagValidation.Valid("artist_&_friends!"),
            validateArtistTag("  Artist & Friends! "),
        )
        assertEquals(
            ArtistTagValidation.Valid("画家_名前"),
            validateArtistTag("  画家  名前 "),
        )
    }
}
