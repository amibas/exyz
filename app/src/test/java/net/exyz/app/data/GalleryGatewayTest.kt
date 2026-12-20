package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Site
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryGatewayTest {
    @Test
    fun artistSuggestionsBlankInputReturnsEmptyWithoutCallingNativeBridge() = runBlocking {
        for (site in Site.entries) {
            assertTrue(GalleryGateway(site).artistSuggestions("").isEmpty())
            assertTrue(GalleryGateway(site).artistSuggestions("  \t\n ").isEmpty())
        }
    }
}
