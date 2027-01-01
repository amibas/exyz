package net.exyz.app.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.R
import net.exyz.app.data.AccountIdentity
import net.exyz.app.data.Credentials
import net.exyz.app.data.FetchedPreferences
import net.exyz.app.data.scopeId
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GalleryAccountSessionTest {
    @Test
    fun floofgensUsesCanonicalAccountIdentity() {
        val credentials = Site.FLOOFGENS.verifiedCredentials("entered", "key", AccountIdentity(42, "Canonical"))
        assertEquals("Canonical", credentials.username)
        assertEquals("42", credentials.accountId)
    }

    @Test
    fun verifiedE621LoginKeepsTheExistingUsernameSearchScope() {
        val identity = AccountIdentity(42, "ServerName")
        val credentials = Site.E621.verifiedCredentials("EnteredName", "key", identity)

        assertEquals("EnteredName", credentials.username)
        assertNull(credentials.accountId)
        assertEquals("enteredname", credentials.scopeId())
    }

    @Test
    fun verifiedBlepLoginPersistsCanonicalNameAndKeepsScopeAcrossRenames() {
        val first = Site.BLEP.verifiedCredentials("EnteredName", "key", AccountIdentity(42, "Canonical"))
        val renamed = Site.BLEP.verifiedCredentials("Canonical", "key", AccountIdentity(42, "Renamed"))

        assertEquals("Canonical", first.username)
        assertEquals("42", first.accountId)
        assertEquals("id:42", first.scopeId())
        assertEquals(first.scopeId(), renamed.scopeId())
    }

    @Test
    fun restoredAccountIsSignedInBeforeOnlinePreferencesArrive() = runBlocking {
        val session = GalleryAccountSession()
        val sync = CompletableDeferred<SitePreferences>()
        val requested = CompletableDeferred<Credentials>()
        val preferences = PreferenceController(
            scope = this,
            fetch = { auth ->
                requested.complete(auth)
                FetchedPreferences(sync.await(), FilterPolicyOrigin.REMOTE_CONFIRMED)
            },
            savePreferences = { _, _, updated -> updated },
            credentials = session.credentials::get,
            session = session.epoch::get,
            applied = {},
        )
        val restored = Credentials("Restored artist", "restored-key", "42")
        session.switchAccount(restored, preferences) {}

        assertTrue(session.account.value.signedIn)
        assertEquals("Restored artist", session.account.value.username)
        assertEquals("restored-key", withTimeout(2_000) { requested.await() }.key)
        sync.complete(SitePreferences(id = 42, blocked = "sensitive_tag"))
        val applied = withTimeout(2_000) { preferences.state.first { it.ready } }
        assertEquals("sensitive_tag", applied.value.blocked)
    }

    @Test
    fun offlinePreferenceSyncKeepsTheRestoredAccountSignedInAndCanRetry() = runBlocking {
        val session = GalleryAccountSession()
        var online = false
        val preferences = PreferenceController(
            scope = this,
            fetch = { auth ->
                if (!online) throw IOException("offline")
                FetchedPreferences(SitePreferences(id = 19, name = auth.username), FilterPolicyOrigin.REMOTE_CONFIRMED)
            },
            savePreferences = { _, _, updated -> updated },
            credentials = session.credentials::get,
            session = session.epoch::get,
            applied = {},
        )
        session.switchAccount(Credentials("Offline artist", "offline-key"), preferences) {}

        val failure = withTimeout(2_000) { preferences.state.first { it.error != null } }
        assertEquals(R.string.network_error, failure.error)
        assertTrue(session.account.value.signedIn)
        assertEquals("Offline artist", session.account.value.username)

        online = true
        preferences.refresh()
        val applied = withTimeout(2_000) { preferences.state.first { it.ready } }
        assertEquals("Offline artist", applied.value.name)
        assertTrue(session.account.value.signedIn)
    }
}
