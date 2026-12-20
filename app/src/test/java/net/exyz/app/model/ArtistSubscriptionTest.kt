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

    @Test
    fun computesUnreadPostsAndPerArtistCountsDeduplicatingCollaborations() {
        val subs = listOf(
            ArtistSubscription(Site.E621, "artist_a", 1L, lastSeenPostId = 100L),
            ArtistSubscription(Site.E621, "artist_b", 2L, lastSeenPostId = 200L),
            ArtistSubscription(Site.E621, "artist_new", 3L, lastSeenPostId = null),
        )
        val posts = listOf(
            samplePost(260L, "conditional_dnp", "artist_a", "artist_b"),
            samplePost(250L, "artist_b"),
            samplePost(180L, "artist_b"),
            samplePost(150L, "artist_a"),
            samplePost(300L, "artist_new"),
        )

        val unread = computeSubscriptionUnread(subs, posts, seenPostIds = emptySet())
        assertEquals(setOf(260L, 250L, 150L), unread.newPostIds)
        assertEquals(3, unread.totalNewPosts)
        assertEquals(mapOf("artist_a" to 2, "artist_b" to 2), unread.countsByArtist)

        val afterOpeningOne = computeSubscriptionUnread(subs, posts, seenPostIds = setOf(250L))
        assertEquals(setOf(260L, 150L), afterOpeningOne.newPostIds)
        assertEquals(mapOf("artist_a" to 2, "artist_b" to 1), afterOpeningOne.countsByArtist)
    }

    @Test
    fun seedsBaselineForUnseededSubscriptionsWithoutTouchingSeededOnes() {
        val subs = listOf(
            ArtistSubscription(Site.E621, "seeded", 1L, lastSeenPostId = 100L),
            ArtistSubscription(Site.E621, "active_new", 2L, lastSeenPostId = null),
            ArtistSubscription(Site.E621, "quiet_new", 3L, lastSeenPostId = null),
        )
        val posts = listOf(
            samplePost(500L, "seeded"),
            samplePost(420L, "active_new"),
            samplePost(380L, "active_new"),
        )

        assertEquals(
            mapOf("active_new" to 420L, "quiet_new" to 500L),
            baselineSeedsForLoadedFeed(subs, posts, selectedArtist = null),
        )
        assertEquals(
            mapOf("active_new" to 420L),
            baselineSeedsForLoadedFeed(subs, posts, selectedArtist = "active_new"),
        )
        assertEquals(
            emptyMap<String, Long>(),
            baselineSeedsForLoadedFeed(subs, posts, selectedArtist = "quiet_new"),
        )
    }

    @Test
    fun advancesWatermarkAcrossContiguousOpenedPostsAndMarkArtistsRead() {
        val subs = listOf(
            ArtistSubscription(Site.E621, "artist_b", 1L, lastSeenPostId = 200L),
            ArtistSubscription(Site.E621, "artist_a", 2L, lastSeenPostId = 100L),
        )
        val p250 = samplePost(250L, "artist_b")
        val p220 = samplePost(220L, "artist_b")
        val p150 = samplePost(150L, "artist_a")
        val loaded = listOf(p250, p220, p150)

        // Opening the newer post first leaves watermark at 200 while p220 is still unseen
        assertEquals(
            emptyMap<String, Long>(),
            watermarksForOpenedPost(p250, subs, loaded, seenPostIds = setOf(250L)),
        )
        // Opening p220 after p250 advances watermark all the way to 250
        assertEquals(
            mapOf("artist_b" to 250L),
            watermarksForOpenedPost(p220, subs, loaded, seenPostIds = setOf(250L, 220L)),
        )
        // Opening p220 first advances watermark to 220 while p250 stays NEW
        assertEquals(
            mapOf("artist_b" to 220L),
            watermarksForOpenedPost(p220, subs, loaded, seenPostIds = setOf(220L)),
        )
        // Marking all artists read advances both watermarks
        assertEquals(
            mapOf("artist_b" to 250L, "artist_a" to 150L),
            watermarksForArtistsRead(listOf("artist_a", "artist_b"), subs, loaded),
        )
    }

    @Test
    fun formatsUnreadCountsUpTo99Plus() {
        assertEquals("1", formatUnreadCount(1))
        assertEquals("99", formatUnreadCount(99))
        assertEquals("99+", formatUnreadCount(100))
    }

    private fun samplePost(id: Long, vararg artists: String) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = artists.toList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
