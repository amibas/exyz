package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Site
import net.exyz.app.model.SiteCapabilities
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
            writeConfirmed = { s, auth, value -> cache[s to requireNotNull(auth.accountScope())] = value },
            fetchRemote = { _, auth ->
                if (!online) throw IOException("offline")
                SitePreferences(id = auth.accountId!!.toLong(), name = auth.username, safe = true, blocked = "fox")
            },
            saveRemote = { _, _, _, updated -> updated },
        )
        val alice = Credentials("alice", "key-a", "42")
        val bob = Credentials("bob", "key-b", "43")
        val e621 = gateway(Site.E621)
        assertEquals("fox", e621.fetch(alice).blocked)
        online = false
        assertEquals(SitePreferences(id = 42, safe = true, blocked = "fox"), e621.fetch(alice))
        assertThrows(IOException::class.java) { runBlocking { e621.fetch(bob) } }
        assertThrows(IOException::class.java) { runBlocking { gateway(Site.BLEP).fetch(alice) } }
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
