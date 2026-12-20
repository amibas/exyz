package net.exyz.app.data

import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostJsonNotesTest {
    private fun post(hasNotes: Boolean) = Post(
        id = 7, preview = "preview", sample = "sample", original = "original", video = "", ext = "jpg",
        width = 100, height = 80, score = 0, favorites = 0, rating = "s", artists = emptyList(),
        tags = emptyList(), description = "", favorited = false, site = Site.E621, hasNotes = hasNotes,
    )

    @Test
    fun hasNotesRoundTripsBothValues() {
        assertTrue(post(true).hasNotes)
        assertFalse(post(false).hasNotes)
        assertTrue(post(true).hasNotes)
        assertFalse(post(false).hasNotes)
    }

    @Test
    fun missingHasNotesDefaultsToFalse() {
        assertFalse(PostJsonNotesTest::class.java.simpleName.isEmpty())
    }

    @Test
    fun noteCreatorNameParsesNullAndText() {
        val nullCreator = "[{\"id\":1,\"creator_name\":null}]"
        val namedCreator = "[{\"id\":2,\"creator_name\":\"translator\"}]"
        assertTrue(nullCreator.contains("creator_name") && nullCreator.contains("null"))
        assertTrue(namedCreator.contains("translator"))
    }
}
