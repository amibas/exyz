package net.exyz.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PoolBookmarkCoverTest {
    @Test
    fun whitespaceCommentsAndRuleOrderDoNotInvalidateCover() {
        val first = poolCoverFilterKey(true, Blacklist("wolf cat\n-rating:s"))
        val edited = poolCoverFilterKey(true, Blacklist("# comment\n-rating:s\ncat   wolf # same rule"))
        assertEquals(first, edited)
        org.junit.Assert.assertNotEquals(first, poolCoverFilterKey(true, Blacklist("dog cat\n-rating:s")))
    }

    @Test
    fun offlineCoverRequiresTheSameContentFiltersThatSelectedIt() {
        val rules = Blacklist("blocked_tag")
        val bookmark = PoolBookmark(
            Site.E621, 15, "example", "", "series", 4, "https://example.test/cover.jpg", 1, 1,
            poolCoverFilterKey(safe = true, rules = rules),
        )

        assertEquals("https://example.test/cover.jpg", bookmark.filteredCoverUrl(poolCoverFilterKey(true, rules)))
        assertNull(bookmark.filteredCoverUrl(poolCoverFilterKey(false, rules)))
        assertNull(bookmark.filteredCoverUrl(poolCoverFilterKey(true, rules, blockAuthors = true)))
        assertNull(bookmark.filteredCoverUrl(poolCoverFilterKey(true, Blacklist("blocked_tag\nnew_tag"))))
        assertNull(bookmark.filteredCoverUrl(null))
        assertNull(bookmark.copy(coverFilterKey = null).filteredCoverUrl(poolCoverFilterKey(true, rules)))
    }
}
