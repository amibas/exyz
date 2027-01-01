package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.Site
import net.exyz.app.model.SiteCapabilities
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PreferencesGatewayTest {
    @Test
    fun signedInAccountWithoutRemotePreferencesSharesItsSitesLocalPreferencesWithGuests() = runBlocking {
        val local = mutableMapOf(
            Site.E621 to SitePreferences(blocked = "e621_only"),
            Site.BLEP to SitePreferences(blocked = "blep_only"),
        )
        val gateway = PreferencesGateway(
            site = Site.BLEP,
            readLocal = { local.getValue(it) },
            writeLocal = { site, value -> local[site] = value },
            capabilities = SiteCapabilities(avatars = false, remotePreferences = false),
            fetchRemote = { _, _ -> error("Unexpected remote preference fetch") },
            saveRemote = { _, _, _, _ -> error("Unexpected remote preference save") },
        )
        val auth = Credentials("reader", "key", "42")
        val before = gateway.fetch(auth)
        assertEquals("blep_only", before.blocked)
        val updated = before.copy(blocked = "new_block", avatar = 50)
        val saved = gateway.save(auth, before, updated)
        assertEquals("new_block", saved.blocked)
        assertNull(saved.avatar)
        assertEquals(saved, gateway.fetch(Credentials.ANONYMOUS))
        assertEquals("e621_only", local.getValue(Site.E621).blocked)
    }

    @Test
    fun unsupportedAvatarIsExcludedFromRemoteChangesAndReturnedPreferences() = runBlocking {
        for (site in listOf(Site.BLEP, Site.FLOOFGENS)) checkRemotePreferences(site)
    }

    private suspend fun checkRemotePreferences(site: Site) {
        val remote = SitePreferences(id = 42, avatar = 8, blocked = "old_tag")
        val gateway = PreferencesGateway(
            site = site,
            readLocal = { error("Unexpected local preference read") },
            writeLocal = { _, _ -> error("Unexpected local preference write") },
            fetchRemote = { _, _ -> remote },
            saveRemote = { _, _, before, updated ->
                assertEquals(before.avatar, updated.avatar)
                assertEquals("new_tag", updated.blocked)
                updated.copy(avatar = remote.avatar)
            },
        )
        val auth = Credentials("reader", "key", "42")
        val initial = gateway.fetch(auth)
        assertNull(initial.avatar)
        val saved = gateway.save(auth, initial, initial.copy(avatar = 19, blocked = "new_tag"))
        assertEquals("new_tag", saved.blocked)
        assertNull(saved.avatar)
    }

    @Test
    fun offlineFilterCacheIsScopedToSiteAndAccountAndRequiresConfirmation() = runBlocking {
        val cache = mutableMapOf<Pair<Site, String>, SitePreferences>()
        var online = true
        fun gateway(site: Site) = PreferencesGateway(
            site = site,
            readLocal = { SitePreferences() }, writeLocal = { _, _ -> },
            readConfirmed = { s, auth -> cache[s to requireNotNull(auth.accountScope())] },
            writeConfirmed = { s, auth, value, _ ->
                val key = s to requireNotNull(auth.accountScope())
                if (value == null) cache.remove(key) else cache[key] = value
            },
            fetchRemote = { _, auth ->
                if (!online) throw IOException("offline")
                SitePreferences(id = auth.accountId!!.toLong(), name = auth.username, safe = true, blocked = "fox")
            },
            saveRemote = { _, _, _, updated -> updated },
        )
        val alice = Credentials("alice", "key-a", "42")
        val bob = Credentials("bob", "key-b", "43")
        val e621 = gateway(Site.E621)
        val fresh = e621.fetchWithOrigin(alice)
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, fresh.origin)
        assertFalse(fresh.filterOnly)
        assertEquals("fox", fresh.value.blocked)
        online = false
        val cached = e621.fetchWithOrigin(alice)
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, cached.origin)
        assertTrue(cached.filterOnly)
        assertEquals(SitePreferences(id = 42, safe = true, blocked = "fox"), cached.value)
        assertThrows(IOException::class.java) { runBlocking { e621.fetchWithOrigin(bob) } }
        assertThrows(IOException::class.java) { runBlocking { gateway(Site.BLEP).fetchWithOrigin(alice) } }
        Unit
    }

    @Test
    fun cachedFilterStripsFullPreferenceFieldsAndRejectsAuthOrRefusalErrors() = runBlocking {
        val alice = Credentials("alice", "key-a", "42")
        var stored: SitePreferences? = SitePreferences(
            id = 42, name = "alice", about = "bio", safe = true, blocked = "fox", blockAuthors = true,
            threshold = 5, hideComments = true, showStats = false,
        )
        var failure: IOException = BridgeException.Network("offline")
        val gateway = PreferencesGateway(
            site = Site.E621,
            readLocal = { SitePreferences() }, writeLocal = { _, _ -> },
            readConfirmed = { _, _ -> stored }, writeConfirmed = { _, _, value, _ -> stored = value },
            fetchRemote = { _, _ -> throw failure },
            saveRemote = { _, _, _, updated -> updated },
        )
        val cached = gateway.fetchWithOrigin(alice)
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, cached.origin)
        assertEquals(SitePreferences(id = 42, safe = true, blocked = "fox", blockAuthors = true), cached.value)

        // Mismatched or invalid cached account IDs must never grant access.
        stored = SitePreferences(id = 99, safe = false, blocked = "")
        assertThrows(IOException::class.java) { runBlocking { gateway.fetchWithOrigin(alice) } }
        stored = SitePreferences(id = 0, safe = false, blocked = "")
        assertThrows(IOException::class.java) { runBlocking { gateway.fetchWithOrigin(alice) } }

        // Auth/denial errors (typed or raw IOException) must never fall back to cache.
        for (refusal in listOf(BridgeException.Auth(), BridgeException.Denied(), IOException("auth"), IOException("denied"))) {
            stored = SitePreferences(id = 42, safe = true, blocked = "fox", blockAuthors = true)
            failure = refusal
            assertThrows(IOException::class.java) { runBlocking { gateway.fetchWithOrigin(alice) } }
            failure = BridgeException.Network()
            assertThrows(IOException::class.java) { runBlocking { gateway.fetchWithOrigin(alice) } }
        }
        Unit
    }

    @Test
    fun guestLocalPreferencesReportGuestOrigin() = runBlocking {
        val gateway = PreferencesGateway(
            site = Site.E621,
            readLocal = { SitePreferences(blocked = "guest_tag", blockAuthors = true) },
            writeLocal = { _, _ -> },
            fetchRemote = { _, _ -> error("Unexpected remote fetch") },
            saveRemote = { _, _, _, _ -> error("Unexpected remote save") },
        )
        val result = gateway.fetchWithOrigin(Credentials.ANONYMOUS)
        assertEquals(FilterPolicyOrigin.GUEST_LOCAL, result.origin)
        assertFalse(result.filterOnly)
        assertEquals("guest_tag", result.value.blocked)
        assertTrue(result.value.blockAuthors)
    }

    @Test
    fun malformedConfirmedBlockAuthorsJsonIsRejected() = runBlocking {
        val settings = SettingsRepository(
            net.exyz.app.state.InMemoryPreferencesDataStore(),
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined),
        )
        val alice = Credentials("alice", "key", "42")
        settings.setConfirmedFilters(
            Site.E621,
            requireNotNull(alice.accountScope()),
            """{"id":42,"safe":false,"blocked":"fox","blockAuthors":"yes"}""",
        )
        val native = net.exyz.app.NativeClient(object : net.exyz.app.NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                """{"err":{"code":"network"}}"""
            override fun cancel(requestId: Long) = Unit
        })
        val gateway = PreferencesGateway(Site.E621, settings, native)
        assertThrows(IOException::class.java) { runBlocking { gateway.fetchWithOrigin(alice) } }
        Unit
    }

    @Test
    fun canonicalAccountIdMustMatchTheRemotePreferences() {
        val gateway = PreferencesGateway(
            site = Site.BLEP,
            readLocal = { error("Unexpected local preference read") },
            writeLocal = { _, _ -> error("Unexpected local preference write") },
            fetchRemote = { _, _ -> SitePreferences(id = 43) },
            saveRemote = { _, _, _, _ -> error("Unexpected remote preference save") },
        )
        val error = assertThrows(IOException::class.java) {
            runBlocking { gateway.fetch(Credentials("reader", "key", "42")) }
        }
        assertEquals("auth", error.message)
    }
}
