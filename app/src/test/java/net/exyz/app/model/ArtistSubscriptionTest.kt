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
    fun acceptsEligibleArtistTagsIncludingPunctuation() {
        assertTrue(isEligibleArtistTag("artist_name"))
        assertTrue(isEligibleArtistTag("  Some Artist  "))
        assertTrue(isEligibleArtistTag("artist_(name)"))
        assertTrue(isEligibleArtistTag("artist.name"))
        assertTrue(isEligibleArtistTag("artist_name_2"))
    }

    @Test
    fun rejectsBlankAndPlaceholderArtistTags() {
        assertFalse(isEligibleArtistTag(""))
        assertFalse(isEligibleArtistTag("   "))
        assertFalse(isEligibleArtistTag("unknown_artist"))
        assertFalse(isEligibleArtistTag("  Unknown_Artist "))
        assertFalse(isEligibleArtistTag("anonymous_artist"))
        assertFalse(isEligibleArtistTag("anonymous_artist"))
        assertFalse(isEligibleArtistTag("unknown_director"))
        assertFalse(isEligibleArtistTag("anonymous_director"))
    }

    @Test
    fun rejectsTagsThatCouldInjectSearchMetatagsOrWildcards() {
        assertEquals(ArtistTagError.BLANK, (validateArtistTag("   ") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.PLACEHOLDER, (validateArtistTag("unknown_artist") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("rating:s") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("-excluded") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("wild*card") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("~or_tag") as ArtistTagValidation.Invalid).error)
        assertEquals(ArtistTagError.INVALID, (validateArtistTag("...") as ArtistTagValidation.Invalid).error)
    }

    @Test
    fun exposesNormalizedTagOnValidValidation() {
        val result = validateArtistTag("  Some Artist ")
        assertEquals(ArtistTagValidation.Valid("some_artist"), result)
        assertEquals("some_artist", (result as ArtistTagValidation.Valid).tag)
    }
}
