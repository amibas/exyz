package net.exyz.app.state

import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
    @Test
    fun floofgensOffersDocumentedSearchTerms() {
        val site = Site.FLOOFGENS
        assertEquals(listOf("jpg", "png", "gif", "mp4", "webm"), metatagValues("type", site = site))
        assertEquals(listOf("active", "pending", "deleted", "flagged", "modqueue", "any"), metatagValues("status", site = site))
        assertEquals(listOf("true", "false"), metatagValues("inpool", site = site))
        assertEquals(
            listOf("date:yesterday", "date:yesterweek", "date:yestermonth", "date:yesteryear"),
            metatagSuggestions("date:yester", false, site),
        )
        assertEquals(listOf("order:ratio", "order:ratio_asc"), metatagSuggestions("order:rat", false, site))
        assertEquals(listOf("order:artist_tags", "order:artist_tags_asc"), metatagSuggestions("order:art", false, site))
        for (prefix in listOf("approved", "deleted", "flagged", "pending")) {
            assertTrue(metatagSuggestions("order:$prefix", false, site).isEmpty())
        }
        for (key in listOf("filetype", "fav", "favoritedby", "ratinglocked", "notelocked", "ischild", "isparent",
            "approver", "commenter", "noter", "noteupdater", "deletedby", "delreason", "voted", "votedup", "upvote",
            "voteddown", "downvote", "pending_replacements")) {
            assertTrue(key, isMetatagPrefix("$key:", site))
        }
        assertEquals("fox type:webp rating:s order:id_desc",
            buildSearchTags("fox type:webp", true, SortMode.NEWEST, RankingPeriod.DAY, site = site))
    }

    @Test
    fun completionUsesTheActiveSitesDialectAndSafeRating() {
        assertEquals(listOf("type:swf"), metatagSuggestions("type:sw", false, Site.E621))
        assertTrue(metatagSuggestions("type:sw", false, Site.BLEP).isEmpty())
        assertEquals(listOf("filetype:"), metatagSuggestions("filet", false, Site.BLEP))
        assertFalse(isMetatagPrefix("fav:", Site.E621))
        assertTrue(isMetatagPrefix("fav:", Site.BLEP))
        assertTrue("inpool" in metatagKeys(Site.E621))
        assertFalse("inpool" in metatagKeys(Site.BLEP))
        assertEquals(listOf("rating:s"), metatagSuggestions("rating:", true, Site.BLEP))
    }

    @Test
    fun newestOrderingRespectsSitePolicyAndExplicitFilters() {
        fun tags(query: String, site: Site, filters: Map<String, String> = emptyMap()) =
            buildSearchTags(query, true, SortMode.NEWEST, RankingPeriod.DAY, filters, site)

        assertEquals(null, Site.E621.searchDialect.explicitNewestOrder)
        assertEquals("order:id_desc", Site.BLEP.searchDialect.explicitNewestOrder)
        assertEquals("fox rating:s", tags("fox -rating:e", Site.E621))
        assertEquals("fox rating:s order:id_desc", tags("fox -rating:e", Site.BLEP))
        assertEquals("fox order:score rating:s", tags("fox order:score", Site.BLEP))
        assertEquals("fox order:score rating:s", tags("fox", Site.BLEP, mapOf("order" to "score")))
    }
}
