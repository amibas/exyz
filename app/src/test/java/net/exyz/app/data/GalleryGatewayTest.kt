package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Site
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryGatewayTest {
    @Test
    fun sitesWithoutAvatarsSkipAccountAndCommentAvatarRequests() = runBlocking {
        val auth = Credentials("reader", "key", "42")
        val gallery = GalleryGateway(Site.BLEP)
        val comments = CommentGateway(Site.BLEP)
        for (safeOnly in listOf(false, true)) {
            assertNull(gallery.accountAvatar(auth, safeOnly))
            assertTrue(comments.avatars(setOf(42L), safeOnly).isEmpty())
        }
    }

    @Test
    fun artistSuggestionsBlankInputReturnsEmptyWithoutCallingNativeBridge() = runBlocking {
        for (site in Site.entries) {
            assertTrue(GalleryGateway(site).artistSuggestions("").isEmpty())
            assertTrue(GalleryGateway(site).artistSuggestions("  \t\n ").isEmpty())
        }
    }
}
