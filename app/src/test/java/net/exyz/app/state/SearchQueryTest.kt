package net.exyz.app.state

import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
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
