package net.exyz.app.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationViewModelsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun favoriteOverridesOverlayUpdatesOnlyMatchingPostsWithoutCopyingUnchangedList() {
        val posts = listOf(testPost(1L, favorited = false), testPost(2L, favorited = true))

        assertSame(posts, posts.withFavoriteOverrides(emptyMap()))
        assertSame(posts, posts.withFavoriteOverrides(mapOf(1L to false, 2L to true)))

        val updated = posts.withFavoriteOverrides(mapOf(1L to true, 2L to false))
        assertTrue(updated[0].favorited)
        assertFalse(updated[1].favorited)
    }

    @Test
    fun siteSessionCachesTagCountsInMemory() {
        var calls = 0
        val native = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String {
                    calls++
                    return """{"ok":{"cat":42}}"""
                }

                override fun cancel(requestId: Long) {}
            },
        )
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val session = SiteSession(
            site = Site.E621,
            scope = scope,
            galleryGateway = GalleryGateway(Site.E621, native),
            preferencesGateway = PreferencesGateway(Site.E621, settings, native),
        )
        kotlinx.coroutines.runBlocking {
            val first = session.tagCounts(listOf("cat"))
            val second = session.tagCounts(listOf("cat"))
            assertEquals(1, calls)
            assertEquals(first, second)
        }
    }

    @Test
    fun favoriteOverridesAreClearedOnAccountSwitchAndSessionRelease() {
        val native = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String = """{"ok":{"id":1,"name":"u","safe":false,"blocked":""}}"""

                override fun cancel(requestId: Long) {}
            },
        )
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val session = SiteSession(
            site = Site.E621,
            scope = scope,
            galleryGateway = GalleryGateway(Site.E621, native),
            preferencesGateway = PreferencesGateway(Site.E621, settings, native),
        )

        session.setFavoriteOverride(10L, true)
        assertEquals(mapOf(10L to true), session.favoriteOverrides.value)

        session.switchAccount(net.exyz.app.data.Credentials("u", "k"))
        assertTrue(session.favoriteOverrides.value.isEmpty())

        session.setFavoriteOverride(20L, false)
        session.release()
        assertTrue(session.favoriteOverrides.value.isEmpty())
    }
}
