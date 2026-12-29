package net.exyz.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.Page
import net.exyz.app.data.scopeId
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Site
import net.exyz.app.model.SiteRoutes
import net.exyz.app.state.Paginator
import net.exyz.app.data.passesContentFilter
import net.exyz.app.ui.media.MediaCacheScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteIsolationTest {
    @Test
    fun builtInSitesUseTheirOwnOriginsForHelpPoliciesAndPosts() {
        assertEquals(Site.E621, Site.DEFAULT)
        assertEquals(listOf("e621", "blep", "floofgens"), Site.entries.map { it.id })
        val floofgens = requireNotNull(Site.fromId("floofgens"))
        assertEquals("Floofgens", floofgens.title)
        assertEquals("2026-11-20", floofgens.revision)
        assertEquals("https://floofgens.net/help/api#basics", floofgens.apiKeyHelp)
        assertEquals("https://floofgens.net/terms_of_use", floofgens.termsUrl)
        assertEquals("https://floofgens.net/static/privacy", floofgens.privacyUrl)
        assertEquals("https://floofgens.net/posts/42", floofgens.postUrl(42))
        assertEquals("https://e621.net/terms_of_use", Site.DEFAULT.termsUrl)
        assertEquals("https://blep.art/static/privacy", Site.BLEP.privacyUrl)
        assertEquals("https://blep.art/help/api#basics", Site.BLEP.apiKeyHelp)
        assertEquals("https://e621.net/posts/42", Site.DEFAULT.postUrl(42))
        assertEquals("https://blep.art/posts/42", Site.BLEP.postUrl(42))
    }

    @Test
    fun aSiteCanOverrideAllStandardRoutes() {
        val origin = "https://example.org"
        val routes = SiteRoutes(
            apiKeyHelpPath = "/docs/key#generate",
            termsPath = "/policies/terms",
            privacyPath = "/policies/privacy",
            postPathTemplate = "/gallery/{id}/view",
        )
        assertEquals("https://example.org/docs/key#generate", routes.apiKeyHelpUrl(origin))
        assertEquals("https://example.org/policies/terms", routes.termsUrl(origin))
        assertEquals("https://example.org/policies/privacy", routes.privacyUrl(origin))
        assertEquals("https://example.org/gallery/42/view", routes.postUrl(origin, 42))
    }


    @Test
    fun delayedPreviousAccountPageCannotReplaceCurrentPage() = runBlocking {
        val page = CompletableDeferred<List<Long>>()
        val pager = Paginator<Long>(this) { it }
        var account = 1
        var displayed = listOf(41L)
        pager.load(reset = true, pageSize = 20, isCurrent = { account == 1 }, onStart = {},
            fetch = { Page(page.await()) }, onSuccess = { posts, _, _ -> displayed = posts.items },
            onFailure = { throw it })
        yield()
        account = 2
        displayed = listOf(18L)
        page.complete(listOf(42L))
        yield()
        assertEquals(listOf(18L), displayed)
    }

    @Test
    fun overlappingPostAndPoolNumbersDoNotShareFilesOrVisibility() {
        val first = DownloadRecord(site = "e621", postId = 25, poolId = 7, filename = "one.jpg",
            mime = "image/jpeg", sourceUrl = "", tags = listOf("forest"), rating = "s")
        val second = first.copy(site = "blep", filename = "two.jpg", rating = "q")
        val third = first.copy(site = "floofgens", filename = "three.jpg")
        val records = listOf(first, second, third).associateBy { it.key }
        assertEquals("three.jpg", records.getValue(third.key).filename)
        assertEquals(3, records.values.map { it.poolKey }.toSet().size)
        assertEquals("one.jpg", records.getValue(first.key).filename)
        assertEquals("two.jpg", records.getValue(second.key).filename)
        assertNotEquals(first.poolKey, second.poolKey)
        assertTrue(first.passesContentFilter(true, Blacklist("")))
        assertFalse(second.passesContentFilter(true, Blacklist("")))
        assertFalse(second.copy(rating = null).passesContentFilter(true, Blacklist("")))
        assertFalse(first.passesContentFilter(false, Blacklist("forest")))
    }

    @Test
    fun accountsAndSitesUseIndependentCacheAndPreferenceKeys() {
        val url = "https://media.example.org/same.jpg"
        val alice = Credentials("alice", "old")
        val original = MediaCacheScope(Site.E621, alice)
        assertEquals(3, Site.entries.map { MediaCacheScope(it, alice).key(url) }.toSet().size)
        assertNotEquals(original.key(url), MediaCacheScope(Site.E621, Credentials("bob", "old")).key(url))
        assertEquals(original.key(url), MediaCacheScope(Site.E621, Credentials("Alice", "new", "9")).key(url))
        for (site in listOf(Site.BLEP, Site.FLOOFGENS)) {
            val first = MediaCacheScope(site, Credentials("alice", "old", "9")).key(url)
            assertEquals(first, MediaCacheScope(site, Credentials("renamed", "new", "9")).key(url))
            assertNotEquals(first, MediaCacheScope(site, Credentials("alice", "old", "11")).key(url))
            assertNotEquals(first, MediaCacheScope(site, Credentials("id:9", "old")).key(url))
            assertNotEquals(first, MediaCacheScope(site, Credentials.ANONYMOUS).key(url))
        }
        assertEquals(Credentials("alice", accountId = "9").scopeId(), Credentials("renamed", accountId = "9").scopeId())
        assertNotEquals(Credentials("alice", accountId = "9").scopeId(), Credentials("alice", accountId = "11").scopeId())
    }
}
