package net.exyz.app.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.bootstrapSiteSession
import net.exyz.app.data.BackupAccount
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RestoredBackupSite
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.encodeBackup
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.PostFilterPolicy
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class InMemoryPreferencesDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        mutex.withLock {
            val next = transform(state.value)
            state.value = next
            next
        }
}

internal fun testPost(id: Long, site: Site = Site.E621, favorited: Boolean = false) = Post(
    site = site,
    id = id,
    preview = "https://example.com/p$id.jpg",
    sample = "https://example.com/s$id.jpg",
    original = "https://example.com/o$id.jpg",
    video = "",
    ext = "jpg",
    width = 800,
    height = 600,
    rating = "s",
    score = 1,
    favorites = 0,
    artists = emptyList(),
    tags = listOf("test"),
    description = "",
    favorited = favorited,
)

internal fun testPool(id: Long) = PoolSummary(
    id = id,
    name = "Pool $id",
    description = "Description $id",
    category = "series",
    isActive = true,
    postCount = 1,
    postIds = listOf(1L),
)

class SiteSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun createSession(transport: NativeBridgeTransport, customScope: CoroutineScope = scope): SiteSession {
        val native = NativeClient(transport = transport)
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), customScope)
        return SiteSession(
            site = Site.E621,
            scope = customScope,
            galleryGateway = GalleryGateway(Site.E621, native),
            preferencesGateway = PreferencesGateway(Site.E621, settings, native),
        )
    }

    @Test
    fun revocationDuringIndividualConfirmationCannotBeUndoneByTheOlderSuccess() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                entered.complete(Unit)
                runBlocking { withTimeout(5_000) { release.await() } }
                return """{"ok":{"id":65,"rating":"s","original":"https://example.test/65.png"}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val confirmation = async { session.poolCoordinator.confirmSinglePost(65) }
        withTimeout(2_000) { entered.await() }
        session.postCache.revoke(65)
        release.complete(Unit)
        val result = withTimeout(2_000) { runCatching { confirmation.await() } }
        assertTrue("delayed confirmation restored a revoked Post", 65L in session.postCache.revokedIds.value)
        assertNull(session.postCache.get(65))
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
    @Test
    fun favoriteOverridesPropagateOptimisticallyAndRollbackOnFailure() = runBlocking {
        var shouldFail = false
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = createSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("set_favorite") -> if (shouldFail) """{"error":"offline"}""" else """{"ok":{}}"""
                        opJson.contains("preferences") -> """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            session.switchAccount(Credentials("alice", "key"))
            val post = testPost(101L, favorited = false)

            val firstSettled = CompletableDeferred<Boolean>()
            session.toggleFavorite(post, onSettled = { firstSettled.complete(it) })
            assertEquals(true, session.favoriteOverrides.value[101L])
            withTimeout(2_000) { firstSettled.await() }

            shouldFail = true
            val secondFailed = CompletableDeferred<Throwable>()
            session.toggleFavorite(post.copy(favorited = true), onFailure = { secondFailed.complete(it) })
            withTimeout(2_000) { secondFailed.await() }
            assertEquals(true, session.favoriteOverrides.value[101L])
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun accountSwitchCancelsActiveFavoriteMutationJobsAndAdvancesSessionEpoch() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createSession(
            transport = object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String = when {
                    opJson.contains("set_favorite") -> {
                        started.complete(Unit)
                        Thread.sleep(5_000)
                        """{"ok":{}}"""
                    }
                    opJson.contains("preferences") -> """{"ok":{"id":2,"name":"bob","safe":false,"blocked":""}}"""
                    else -> """{"ok":{}}"""
                }

                override fun cancel(requestId: Long) {}
            },
            customScope = workerScope,
        )
        try {
            val initialEpoch = session.sessionEpoch.value
            session.switchAccount(Credentials("alice", "key"))
            assertTrue(session.sessionEpoch.value > initialEpoch)

            session.toggleFavorite(testPost(42L))
            withTimeout(2_000) { started.await() }
            assertEquals(1, session.activeFavoriteMutationCount())

            session.switchAccount(Credentials("bob", "key2"))
            assertEquals(0, session.activeFavoriteMutationCount())
            assertTrue(session.favoriteOverrides.value.isEmpty())
            assertEquals("bob", session.account.value.username)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun signOutRunsInsideCredentialLockAndAbortsWhenSessionChanged() = runBlocking {
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                """{"ok":{"id":1,"name":"$username","safe":false,"blocked":""}}"""
            override fun cancel(requestId: Long) = Unit
        })
        session.switchAccount(Credentials("alice", "key", "1"))
        val logoutEpoch = session.epoch.get()
        val lockHeld = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()
        val holder = async {
            CredentialStore.Writer.withLock {
                lockHeld.complete(Unit)
                withTimeout(5_000) { releaseLock.await() }
            }
        }
        withTimeout(2_000) { lockHeld.await() }
        var clearedStale = false
        val staleSignOut = async {
            runCatching {
                session.signOut(logoutEpoch) {
                    clearedStale = true
                }
            }
        }
        session.switchAccount(Credentials("bob", "bob-key", "2"))
        releaseLock.complete(Unit)
        holder.await()
        val result = withTimeout(2_000) { staleSignOut.await() }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(clearedStale)
        assertEquals("bob", session.account.value.username)

        var clearedWhileLocked = false
        session.signOut(session.epoch.get()) {
            clearedWhileLocked = Thread.holdsLock(session)
        }
        assertTrue(clearedWhileLocked)
        assertFalse(session.account.value.signedIn)
    }

    @Test
    fun reconcileAfterBackupReverifiesWhenAccountOrSafeOnlyChangesBeforePublish() = runBlocking {
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                """{"ok":{"id":3,"name":"$username","safe":false,"blocked":""}}"""
            override fun cancel(requestId: Long) = Unit
        })
        val staleAlice = RestoredBackupSite(listOf("old"), Credentials("alice", "ak", "1"), true)
        val carol = RestoredBackupSite(listOf("carol-q"), Credentials("carol", "ck", "3"), false)

        // Account switched between coordinator read and reconcileAfterBackup entry.
        session.switchAccount(Credentials("carol", "ck", "3"))
        session.safeOnly.value = false
        session.reconcileAfterBackup(staleAlice) { carol }
        assertEquals("carol", session.account.value.username)
        assertFalse(session.safeOnly.value)

        // Account and safeOnly change while check(site) is suspended.
        session.switchAccount(Credentials("alice", "ak", "1"))
        session.safeOnly.value = true
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val reconcile = async {
            session.reconcileAfterBackup(staleAlice) {
                calls++
                if (calls == 1) {
                    entered.complete(Unit)
                    withTimeout(5_000) { release.await() }
                    staleAlice
                } else {
                    carol
                }
            }
        }
        withTimeout(2_000) { entered.await() }
        session.switchAccount(Credentials("carol", "ck", "3"))
        session.safeOnly.value = false
        release.complete(Unit)
        withTimeout(2_000) { reconcile.await() }
        assertEquals(2, calls)
        assertEquals("carol", session.account.value.username)
        assertFalse(session.safeOnly.value)
    }

    @Test
    fun recheckSessionRetriesWhenSafeOnlyChangesDuringStorageRead() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val session = createSession(object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    """{"ok":{"id":3,"name":"$username","safe":false,"blocked":""}}"""
                override fun cancel(requestId: Long) = Unit
            }, customScope = workerScope)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var calls = 0
            session.blockStorage {
                calls++
                if (calls == 1) {
                    entered.complete(Unit)
                    withTimeout(5_000) { release.await() }
                    RestoredBackupSite(emptyList(), Credentials("carol", "ck", "3"), safeOnly = true)
                } else {
                    RestoredBackupSite(emptyList(), Credentials("carol", "ck", "3"), safeOnly = false)
                }
            }
            session.safeOnly.value = true
            session.recheckSession()
            withTimeout(2_000) { entered.await() }
            session.safeOnly.value = false
            release.complete(Unit)
            val ready = withTimeout(2_000) { session.preferences.state.first { it.filterReady } }
            assertEquals(2, calls)
            assertFalse(ready.storageBlocked)
            assertFalse(session.safeOnly.value)
            assertEquals("carol", session.account.value.username)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun storageFailureRevokesOpenViewsAndOnlyAStorageRecheckCanRestoreAccess() = runBlocking {
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                """{"ok":{"id":7,"name":"$username","blacklisted_tags":"$username"}}"""
            override fun cancel(requestId: Long) = Unit
        })
        session.switchAccount(Credentials("old", "key"))
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        val before = session.sessionEpoch.value
        session.postCache.put(testPost(12))
        session.setFavoriteOverride(12, true)
        val unavailable = RestoredBackupSite(null, null, true, credentialsReadable = false)
        var storage = unavailable
        session.reconcileAfterBackup(unavailable) { storage }
        assertTrue(session.sessionEpoch.value > before)
        assertNull(session.postCache.get(12))
        assertTrue(session.favoriteOverrides.value.isEmpty())
        assertFalse(session.account.value.signedIn)
        assertNull(session.currentFilterPolicy())
        assertTrue(session.poolReadingPolicy().siteAccessDenied)
        session.preferences.refresh()
        session.onNetworkRecovered()
        assertTrue(session.preferences.state.value.storageBlocked)
        assertFalse(session.preferences.state.value.loading)
        storage = RestoredBackupSite(listOf("new search"), Credentials("new", "key"), null)
        session.recheckSession()
        assertTrue(session.preferences.state.value.storageBlocked)
        session.onNetworkRecovered()
        assertFalse(session.isFilterPolicyReady())
        storage = RestoredBackupSite(emptyList(), Credentials("new", "key"), true)
        session.recheckSession()
        val ready = withTimeout(2_000) { session.preferences.state.first { it.filterReady } }
        assertEquals("new", session.account.value.username)
        assertEquals("new", ready.value.blocked)
        assertTrue(session.isEffectiveSafe())
        assertFalse(ready.storageBlocked)
    }

    @Test
    fun failedGuestPolicyReloadDoesNotReuseEarlierRulesAndRetryReadsTheFixedRules() = runBlocking {
        var rules: SitePreferences? = SitePreferences(blocked = "old")
        val gateway = PreferencesGateway(
            Site.E621, readLocal = { rules ?: throw java.io.IOException("private") },
            writeLocal = { _, _ -> error("unexpected save") },
            fetchRemote = { _, _ -> error("unexpected request") },
            saveRemote = { _, _, _, _ -> error("unexpected save") },
        )
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, NativeClient()), gateway)
        session.switchAccount(Credentials.ANONYMOUS)
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        rules = null
        val guest = RestoredBackupSite(emptyList(), null, false)
        val failure = runCatching { session.reconcileAfterBackup(guest) { guest } }
        assertTrue(failure.isFailure)
        assertNull(session.currentFilterPolicy())
        assertFalse(session.isFilterPolicyReady())
        rules = SitePreferences(blocked = "restored")
        session.preferences.refresh()
        val checked = withTimeout(2_000) { session.preferences.state.first { it.filterReady } }
        assertEquals("restored", checked.value.blocked)
    }

    @Test
    fun restoringTheSameAccountRefreshesPreferencesWithoutDiscardingCurrentContent() = runBlocking {
        var blocked = "before"
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                """{"ok":{"id":42,"name":"alice","blacklisted_tags":"$blocked"}}"""
            override fun cancel(requestId: Long) = Unit
        })
        session.switchAccount(Credentials("alice", "key"))
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        session.postCache.put(testPost(12))
        session.setFavoriteOverride(12, true)
        val epoch = session.sessionEpoch.value
        blocked = "after"
        session.refreshAfterBackup(Credentials("alice", "key"))
        withTimeout(2_000) { session.preferences.state.first { it.value.blocked == "after" } }
        assertEquals(epoch, session.sessionEpoch.value)
        assertEquals(testPost(12), session.postCache.get(12))
        assertEquals(true, session.favoriteOverrides.value[12])
    }

    @Test
    fun backupRotatesKeyForTheSameUsername() = rotateKey(Site.E621, Credentials("alice", "old"))

    @Test
    fun backupRotatesKeyForTheSameCanonicalAccount() = rotateKey(Site.FLOOFGENS, Credentials("alice", "old", "7"))

    @Test
    fun backupAcceptsCanonicalRenameWithoutSwitchingAccounts() =
        rotateKey(Site.BLEP, Credentials("original", "old", "7"))

    private fun rotateKey(site: Site, original: Credentials) = runBlocking {
        val calls = mutableListOf<String>()
        val client = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                calls += "$username/$apiKey"
                return """{"ok":{"id":7,"name":"$username","blacklisted_tags":"$apiKey"}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val session = SiteSession(site, scope, GalleryGateway(site, client), PreferencesGateway(site, settings, client))
        session.switchAccount(original)
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        val epoch = session.sessionEpoch.value
        val post = testPost(73, site)
        session.postCache.put(post)
        session.setFavoriteOverride(post.id, true)

        session.refreshAfterBackup(BackupAccount(site, "alice", "rotated", original.accountId).toCredentials())
        val refreshed = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertEquals(listOf("${original.username}/old", "alice/rotated"), calls)
        assertEquals("rotated", refreshed.fullPreferences?.blocked)
        assertEquals("alice", session.account.value.username)
        assertEquals(epoch, session.sessionEpoch.value)
        assertEquals(post, session.postCache.get(post.id))
        assertEquals(true, session.favoriteOverrides.value[post.id])
    }

    @Test
    fun restoredCredentialsApplyFullRulesWhetherTheOldCacheReadFinishesFirstOrLast() = runBlocking {
        val site = Site.BLEP
        val local = DownloadRecord(
            site = site.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
        )
        val full = SitePreferences(id = 7, name = "alice", blocked = "comic", threshold = 12)
        for (cacheFirst in listOf(true, false)) {
            val reading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val gateway = PreferencesGateway(
                site, readLocal = { error("signed in") }, writeLocal = { _, _ -> error("unexpected save") },
                fetchRemote = { _, auth -> if (auth.key == "old") throw java.io.IOException("offline") else full },
                saveRemote = { _, _, _, _ -> error("unexpected save") },
                readConfirmed = { _, _ ->
                    currentCoroutineContext().job.invokeOnCompletion { finished.complete(Unit) }
                    reading.complete(Unit)
                    withContext(NonCancellable) { withTimeout(5000) { release.await() } }
                    SitePreferences(id = 7, blocked = "fox")
                },
            )
            val session = SiteSession(site, scope, GalleryGateway(site, NativeClient()), gateway)
            try {
                session.switchAccount(Credentials("alice", "old", "7"))
                withTimeout(2000) { reading.await() }
                assertFalse(session.canReadOffline(local))
                if (cacheFirst) {
                    release.complete(Unit)
                    val cached = withTimeout(2000) { session.preferences.state.first { it.isCachedFilter } }
                    assertNull(cached.fullPreferences)
                    assertTrue(session.canReadOffline(local))
                }
                session.refreshAfterBackup(Credentials("alice", "new", "7"))
                withTimeout(2000) { session.preferences.state.first { it.ready } }
                release.complete(Unit)
                withTimeout(2000) { finished.await() }
                assertEquals(full, session.preferences.state.value.fullPreferences)
                assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, session.filterPolicyOrigin())
                assertFalse(session.canReadOffline(local))
            } finally {
                release.complete(Unit)
            }
        }
    }

    @Test
    fun backupRotationSupersedesRecoveryAndItsLateDenialCannotRevokeTheNewPolicy() = runBlocking {
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val site = Site.FLOOFGENS
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"cached"}""")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val workers = Executors.newFixedThreadPool(2)
        val client = NativeClient(object : NativeBridgeTransport {
            var offline = true
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (apiKey == "rotated") return """{"ok":{"id":7,"name":"alice","blacklisted_tags":"fresh"}}"""
                if (offline) {
                    offline = false
                    return """{"err":{"code":"network"}}"""
                }
                started.complete(Unit)
                runBlocking { withTimeout(5_000) { release.await() } }
                return """{"err":{"code":"denied"}}"""
            }
            override fun cancel(requestId: Long) { cancelled.complete(Unit) }
        }, workers)
        val session = SiteSession(site, scope, GalleryGateway(site, client), PreferencesGateway(site, settings, client))
        try {
            session.switchAccount(Credentials("alice", "old", "7"))
            withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
            session.onNetworkRecovered()
            withTimeout(2_000) { started.await() }
            session.refreshAfterBackup(Credentials("alice", "rotated", "7"))
            withTimeout(2_000) { session.preferences.state.first { it.ready } }
            assertTrue(cancelled.isCompleted)
        } finally {
            release.complete(Unit)
            workers.shutdown()
            assertTrue(workers.awaitTermination(2, TimeUnit.SECONDS))
        }
        assertEquals("fresh", session.preferences.state.value.fullPreferences?.blocked)
        assertTrue(settings.confirmedFilters(site, "id:7")!!.contains("fresh"))
    }

    @Test
    fun refreshAfterBackupSwitchesCredentialsAndResetsSavedSearches() {
        val session = createSession(
            object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String = """{"ok":{"id":1,"name":"restored","safe":false,"blocked":""}}"""

                override fun cancel(requestId: Long) {}
            },
        )
        var resetSearches: List<String>? = null
        val epochBefore = session.sessionEpoch.value

        session.refreshAfterBackup(
            restoredCredentials = Credentials("restored", "secret"),
            restoredSavedSearches = listOf("landscape", "cat"),
            onResetSearches = { resetSearches = it },
        )

        assertTrue(session.sessionEpoch.value > epochBefore)
        assertEquals("restored", session.account.value.username)
        assertEquals(listOf("landscape", "cat"), resetSearches)
    }

    @Test
    fun switchingAccountsDiscardsCachedPostsPoolsAndLateNotesAndCounts() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (!opJson.contains("tag_counts")) return """{"ok":{}}"""
                if (started.complete(Unit)) {
                    runBlocking { finish.await() }
                    return """{"ok":{"cat":12}}"""
                }
                return """{"ok":{"cat":23}}"""
            }
            override fun cancel(requestId: Long) {}
        })
        val post = testPost(1, favorited = true).copy(hasNotes = true)
        session.postCache.put(post)
        session.poolCache.put(testPool(9))
        val counts = async { session.tagCounts(listOf("cat")) }
        val notes = async {
            session.notesCache.get(post) {
                finish.await()
                listOf(net.exyz.app.model.Note(1, 1, 0, 0, 10, 10, true, "old"))
            }
        }
        try {
            withTimeout(2_000) { started.await() }
            session.switchAccount(Credentials("bob", "key"))
        } finally {
            finish.complete(Unit)
        }
        counts.join()
        notes.join()
        assertNull(session.postCache.get(1))
        assertNull(session.poolCache.get(9))
        assertEquals(mapOf("cat" to 23L), session.tagCounts(listOf("cat")))
        assertTrue(session.notesCache.get(post) { emptyList() }.isEmpty())
    }

    @Test
    fun releaseClearsAllSessionCachesAndOverrides() {
        val session = createSession(
            object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String = """{"ok":{}}"""

                override fun cancel(requestId: Long) {}
            },
        )
        session.postCache.put(testPost(1L))
        session.poolCache.put(testPool(9L))
        session.setFavoriteOverride(1L, true)

        session.release()

        assertNull(session.postCache.get(1L))
        assertNull(session.poolCache.get(9L))
        assertTrue(session.favoriteOverrides.value.isEmpty())
        assertFalse(session.activeFavoriteMutationCount() > 0)
    }

    @Test
    fun cancelledFavoriteMutationDoesNotRemoveNewerInFlightJob() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createSession(
            transport = object : NativeBridgeTransport {
                override fun request(
                    requestId: Long,
                    siteId: String,
                    opJson: String,
                    username: String,
                    apiKey: String,
                ): String {
                    if (opJson.contains("set_favorite")) {
                        val n = calls.incrementAndGet()
                        if (n == 1) {
                            firstStarted.complete(Unit)
                            Thread.sleep(150)
                        } else {
                            secondStarted.complete(Unit)
                            runBlocking { releaseSecond.await() }
                        }
                        return """{"ok":{}}"""
                    }
                    return """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                }

                override fun cancel(requestId: Long) {}
            },
            customScope = workerScope,
        )
        try {
            session.switchAccount(Credentials("alice", "key"))
            val post = testPost(77L, favorited = false)
            session.toggleFavorite(post)
            withTimeout(2_000) { firstStarted.await() }

            // Second toggle cancels the first and replaces the map entry.
            session.toggleFavorite(post)
            withTimeout(2_000) { secondStarted.await() }

            // Wait longer than first job's sleep so its finally block has executed.
            kotlinx.coroutines.delay(250)
            assertEquals(1, session.activeFavoriteMutationCount())

            releaseSecond.complete(Unit)
            withTimeout(2_000) {
                while (session.activeFavoriteMutationCount() > 0) kotlinx.coroutines.delay(10)
            }
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun cachedFilterDoesNotAllowUnconfirmedAccountSettingsToBeSaved() = runBlocking {
        var saves = 0
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = """{"err":{"code":"network"}}"""
            override fun cancel(requestId: Long) = Unit
        })
        val gateway = PreferencesGateway(
            site = Site.E621, readLocal = { net.exyz.app.model.SitePreferences() }, writeLocal = { _, _ -> },
            fetchRemote = { _, _ -> throw java.io.IOException("offline") },
            saveRemote = { _, _, _, updated ->
                saves++
                updated
            },
            readConfirmed = { _, _ -> net.exyz.app.model.SitePreferences(id = 7, safe = false, blocked = "fox", blockAuthors = true) },
        )
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), gateway)
        val record = DownloadRecord(
            site = Site.E621.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
        )
        session.switchAccount(Credentials("alice", "test", "7"))
        val cached = withTimeout(2_000) { session.preferences.state.first { it.filterReady } }
        assertFalse(cached.ready)
        assertTrue(cached.isCachedFilter)
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, cached.origin)
        assertEquals(PostFilterPolicy(safe = false, blocked = "fox", blockAuthors = true), cached.filterPolicy)
        assertNull(cached.fullPreferences)
        assertEquals(net.exyz.app.R.string.network_error, cached.error)
        assertTrue(session.isFilterPolicyReady())
        assertFalse(session.isPreferencesReady())
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, session.filterPolicyOrigin())
        assertTrue(session.canReadOffline(record))
        session.preferences.save(cached.value.copy(about = "unconfirmed"))
        kotlinx.coroutines.delay(100)
        assertEquals(0, saves)
    }

    @Test
    fun firstSignedInFetchRefusalDoesNotFallBackToConfirmedCache() = runBlocking {
        for ((code, expectedMessage) in listOf(
            "auth" to net.exyz.app.R.string.auth_error,
            "denied" to net.exyz.app.R.string.denied,
        )) {
            val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                var response = """{"ok":{"id":7,"name":"alice","enable_safe_mode":false,"blacklisted_tags":"fox","blacklist_users":true}}"""
                val native = NativeClient(object : NativeBridgeTransport {
                    override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
                    override fun cancel(requestId: Long) = Unit
                })
                val settings = SettingsRepository(InMemoryPreferencesDataStore(), workerScope)
                val first = SiteSession(Site.E621, workerScope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
                first.switchAccount(Credentials("alice", "test", "7"))
                withTimeout(2_000) { first.preferences.state.first { it.ready } }

                val record = DownloadRecord(
                    site = Site.E621.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
                    state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
                )
                response = """{"err":{"code":"$code"}}"""
                val second = SiteSession(Site.E621, workerScope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
                second.switchAccount(Credentials("alice", "test", "7"))
                val refused = withTimeout(2_000) { second.preferences.state.first { it.error != null } }
                assertFalse(refused.filterReady)
                assertFalse(refused.ready)
                assertEquals(FilterPolicyOrigin.UNKNOWN, refused.origin)
                assertEquals(expectedMessage, refused.error)
                assertTrue(second.isEffectiveSafe())
                assertFalse(second.canReadOffline(record))

                response = """{"err":{"code":"network"}}"""
                second.preferences.refresh()
                val retried = withTimeout(2_000) { second.preferences.state.first { !it.loading } }
                assertFalse(retried.filterReady)
                assertFalse(retried.ready)
                assertEquals(FilterPolicyOrigin.UNKNOWN, retried.origin)
                assertFalse(second.canReadOffline(record))

                val reopened = SiteSession(Site.E621, workerScope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
                reopened.switchAccount(Credentials("alice", "test", "7"))
                val offline = withTimeout(2_000) { reopened.preferences.state.first { it.error != null } }
                assertEquals(FilterPolicyOrigin.UNKNOWN, offline.origin)
                assertFalse(reopened.canReadOffline(record))
                assertTrue(reopened.poolReadingPolicy().siteAccessDenied)
            } finally {
                workerScope.cancel()
            }
        }
    }

    @Test
    fun lateSettingsResultCannotUndoANewerConfirmationOrRefusalForTheSameAccount() = runBlocking {
        val accepted = """{"ok":{"id":7,"name":"alice","blacklisted_tags":"fox"}}"""
        val denied = """{"err":{"code":"denied"}}"""
        val offline = """{"err":{"code":"network"}}"""
        val auth = Credentials("alice", "test", "7")
        for ((slow, fast) in listOf(denied to accepted, accepted to denied)) {
            val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fun open(response: () -> String): SiteSession {
                val native = NativeClient(object : NativeBridgeTransport {
                    override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response()
                    override fun cancel(requestId: Long) = Unit
                })
                return SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
                    .also { it.switchAccount(auth) }
            }
            suspend fun SiteSession.loaded() = withTimeout(2_000) { preferences.state.first { !it.loading } }

            assertTrue(open { accepted }.loaded().ready)
            val older = open {
                started.complete(Unit)
                runBlocking { withTimeout(5_000) { release.await() } }
                slow
            }
            withTimeout(2_000) { started.await() }
            assertEquals(fast == accepted, open { fast }.loaded().ready)
            release.complete(Unit)
            older.loaded()
            val reopened = open { offline }.loaded()
            assertEquals(fast == accepted, reopened.isCachedFilter)
            assertEquals(if (fast == accepted) "fox" else null, reopened.filterPolicy?.blocked)
        }
    }

    @Test
    fun firstSignedInFetchWithMismatchedOrInvalidCacheLeavesFilterUnknown() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val native = NativeClient(object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) =
                    """{"err":{"code":"network"}}"""
                override fun cancel(requestId: Long) = Unit
            })
            val settings = SettingsRepository(InMemoryPreferencesDataStore(), workerScope)
            val record = DownloadRecord(
                site = Site.E621.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
                state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
            )
            // Seed alice's confirmed cache on e621.
            settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":false,"blocked":"","blockAuthors":false}""")
            // Seed an invalid id<=0 entry for carol on e621.
            settings.setConfirmedFilters(Site.E621, "id:9", """{"id":0,"safe":false,"blocked":"","blockAuthors":false}""")

            val cases = listOf(
                Site.E621 to Credentials("miss", "key", "99"),
                Site.E621 to Credentials("bob", "key", "8"),
                Site.BLEP to Credentials("alice", "key", "7"),
                Site.E621 to Credentials("carol", "key", "9"),
                Site.E621 to Credentials("bad", "key", "not-an-id"),
            )
            for ((site, auth) in cases) {
                val session = SiteSession(site, workerScope, GalleryGateway(site, native), PreferencesGateway(site, settings, native))
                session.switchAccount(auth)
                val failed = withTimeout(2_000) { session.preferences.state.first { it.error != null } }
                assertFalse("$site/$auth should not expose filter", failed.filterReady)
                assertFalse("$site/$auth should not expose full prefs", failed.ready)
                assertEquals(FilterPolicyOrigin.UNKNOWN, failed.origin)
                assertTrue(session.isEffectiveSafe())
                assertFalse(session.canReadOffline(record.copy(site = site.id)))
            }
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun invalidRemoteIdentityDoesNotCacheOrExposeFilterPolicy() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var response = """{"ok":{"id":0,"name":"alice","enable_safe_mode":false,"blacklisted_tags":"secret"}}"""
            val native = NativeClient(object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
                override fun cancel(requestId: Long) = Unit
            })
            val settings = SettingsRepository(InMemoryPreferencesDataStore(), workerScope)
            val session = SiteSession(Site.E621, workerScope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
            session.switchAccount(Credentials("alice", "key", "7"))
            val failed = withTimeout(2_000) { session.preferences.state.first { it.error != null } }
            assertFalse(failed.filterReady)
            assertFalse(failed.ready)
            assertEquals(FilterPolicyOrigin.UNKNOWN, failed.origin)
            assertEquals(net.exyz.app.R.string.auth_error, failed.error)
            assertNull(settings.confirmedFilters(Site.E621, "id:7"))

            response = """{"err":{"code":"network"}}"""
            session.preferences.refresh()
            val retried = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
            assertFalse(retried.filterReady)
            assertEquals(FilterPolicyOrigin.UNKNOWN, retried.origin)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun repeatedRetriesShareOneRequestAndKeepTheCachedPolicyUntilConfirmation() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val started = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Long>()
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (calls.incrementAndGet() == 1) return """{"err":{"code":"network"}}"""
                started.complete(requestId)
                runBlocking { withTimeout(5_000) { release.await() } }
                return """{"ok":{"id":7,"name":"alice","enable_safe_mode":true,"blacklisted_tags":"fox","blacklist_users":true,"comment_threshold":14}}"""
            }
            override fun cancel(requestId: Long) { cancelled.complete(requestId) }
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":false,"blocked":"cat"}""")
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
        try {
            session.preferences.refresh()
            withTimeout(2_000) { started.await() }
            repeat(4) { session.preferences.refresh() }
            assertFalse("retry cancelled a shared settings request", cancelled.isCompleted)
            assertEquals(PostFilterPolicy(false, "cat", false), session.currentFilterPolicy())
            assertTrue(session.preferences.state.value.isCachedFilter)
        } finally {
            release.complete(Unit)
        }
        val confirmed = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals(2, calls.get())
        assertEquals(PostFilterPolicy(true, "fox", true), confirmed.filterPolicy)
        assertEquals(14, confirmed.fullPreferences?.threshold)
        assertFalse(confirmed.isCachedFilter)
        assertNull(confirmed.error)
    }

    @Test
    fun networkRecoveryCoalescesWithRetryAndSkipsFreshGuestAndDeniedSessions() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        var response = """{"err":{"code":"network"}}"""
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var block = false
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                calls.incrementAndGet()
                if (block) {
                    started.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                }
                return response
            }
            override fun cancel(requestId: Long) = Unit
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":false,"blocked":"cat","blockAuthors":false}""")
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))

        // Anonymous session never hits remote preferences on recovery.
        session.onNetworkRecovered()
        assertEquals(0, calls.get())

        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
        assertEquals(1, calls.get())

        // Concurrent recovery + explicit retry coalesce into one request while cached rules stay active.
        block = true
        response = """{"ok":{"id":7,"name":"alice","enable_safe_mode":true,"blacklisted_tags":"fox","blacklist_users":true}}"""
        try {
            session.onNetworkRecovered()
            withTimeout(2_000) { started.await() }
            repeat(3) { session.onNetworkRecovered() }
            repeat(2) { session.preferences.refresh() }
            assertEquals(PostFilterPolicy(false, "cat", false), session.currentFilterPolicy())
            assertTrue(session.preferences.state.value.isCachedFilter)
        } finally {
            block = false
            release.complete(Unit)
        }
        val confirmed = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals(2, calls.get())
        assertFalse(confirmed.isCachedFilter)
        assertEquals(PostFilterPolicy(true, "fox", true), confirmed.filterPolicy)

        // Fresh confirmed session skips redundant recovery requests.
        session.onNetworkRecovered()
        assertEquals(2, calls.get())

        // Access refusal stops automatic recovery until the user acts explicitly.
        response = """{"err":{"code":"denied"}}"""
        session.preferences.refresh()
        val denied = withTimeout(2_000) { session.preferences.state.first { it.error == net.exyz.app.R.string.denied } }
        assertEquals(3, calls.get())
        assertFalse(denied.filterReady)
        assertEquals(FilterPolicyOrigin.UNKNOWN, denied.origin)
        session.onNetworkRecovered()
        assertEquals(3, calls.get())
    }

    @Test
    fun rateLimitBlocksRetriesUntilRetryAfterExpiresAndKeepsCachedPolicy() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        var response = """{"err":{"code":"network"}}"""
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                calls.incrementAndGet()
                return response
            }
            override fun cancel(requestId: Long) = Unit
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":false,"blocked":"cat","blockAuthors":false}""")
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
        assertEquals(1, calls.get())

        response = """{"err":{"code":"limited","http_status":429,"retry_after_ms":300}}"""
        session.onNetworkRecovered()
        val limited = withTimeout(2_000) { session.preferences.state.first { it.error == net.exyz.app.R.string.limited } }
        assertEquals(2, calls.get())
        assertTrue(limited.retryAfterMs in 1L..300L)
        assertTrue(limited.isCachedFilter)
        assertEquals(PostFilterPolicy(false, "cat", false), limited.filterPolicy)

        // Triggers during cooldown are ignored without issuing extra requests.
        session.preferences.refresh()
        session.onNetworkRecovered()
        assertEquals(2, calls.get())

        // After cooldown ends, recovery succeeds and clears cached notice and error.
        withTimeout(2_000) { session.preferences.state.first { it.retryAfterMs == 0L } }
        response = """{"ok":{"id":7,"name":"alice","enable_safe_mode":true,"blacklisted_tags":"fox","blacklist_users":true}}"""
        session.onNetworkRecovered()
        val recovered = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals(3, calls.get())
        assertFalse(recovered.isCachedFilter)
        assertNull(recovered.error)
        assertEquals(0L, recovered.retryAfterMs)
        assertEquals(PostFilterPolicy(true, "fox", true), recovered.filterPolicy)
    }

    @Test
    fun nativeCancellationAndLateResponsesDoNotReportAuthFailureOrPolluteNewAccount() = runBlocking {
        var mode = "cached"
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Long>()
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                when (mode) {
                    "cached" -> """{"err":{"code":"network"}}"""
                    "cancelled" -> """{"err":{"code":"cancelled"}}"""
                    "slow_auth" -> {
                        if (username == "alice") {
                            firstStarted.complete(Unit)
                            runBlocking { withTimeout(5_000) { releaseFirst.await() } }
                            """{"err":{"code":"auth"}}"""
                        } else {
                            """{"ok":{"id":8,"name":"bob","enable_safe_mode":false,"blacklisted_tags":"wolf"}}"""
                        }
                    }
                    else -> """{"ok":{"id":7,"name":"alice","enable_safe_mode":false,"blacklisted_tags":"cat"}}"""
                }
            override fun cancel(requestId: Long) { firstCancelled.complete(requestId) }
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":false,"blocked":"cat"}""")
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }

        // In-band native cancellation stops loading without revoking cache or reporting auth failure.
        mode = "cancelled"
        session.preferences.refresh()
        val afterCancel = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertTrue(afterCancel.isCachedFilter)
        assertEquals(net.exyz.app.R.string.network_error, afterCancel.error)
        assertEquals(PostFilterPolicy(false, "cat", false), afterCancel.filterPolicy)

        // Switching accounts cancels the in-flight request (ADR-0004), and a late auth failure cannot touch Bob or Alice's cache.
        mode = "slow_auth"
        session.preferences.refresh()
        withTimeout(2_000) { firstStarted.await() }
        session.switchAccount(Credentials("bob", "bob-key", "8"))
        val bob = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals("wolf", bob.filterPolicy?.blocked)
        assertNull(bob.error)
        withTimeout(2_000) { firstCancelled.await() }
        releaseFirst.complete(Unit)
        kotlinx.coroutines.delay(50)
        assertEquals("wolf", session.preferences.state.value.filterPolicy?.blocked)
        assertNull(session.preferences.state.value.error)
        assertTrue(settings.confirmedFilters(Site.E621, "id:7") != null)
    }

    @Test
    fun releasedSessionIgnoresNetworkRecovery() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                calls.incrementAndGet()
                return """{"err":{"code":"network"}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        val before = calls.get()
        session.release()
        session.onNetworkRecovered()
        // A connectivity callback already dispatched to preferences can arrive after release.
        session.preferences.onNetworkRecovered()
        val state = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertNull(state.error)
        assertFalse(state.filterReady)
        assertEquals(before, calls.get())
    }

    @Test
    fun releasingDuringRecoveryPreservesOnlyThePreviousSitesConfirmedFilter() = runBlocking {
        val settings = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val cached = """{"id":7,"safe":false,"blocked":"cached"}"""
        val alice = Credentials("alice", "key", "7")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val workers = Executors.newFixedThreadPool(2)
        val client = NativeClient(object : NativeBridgeTransport {
            val offline = mutableSetOf(Site.FLOOFGENS.id, Site.BLEP.id)
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (offline.remove(siteId)) return """{"err":{"code":"network"}}"""
                if (siteId == Site.FLOOFGENS.id) {
                    started.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                }
                return """{"err":{"code":"denied"}}"""
            }
            override fun cancel(requestId: Long) { cancelled.complete(Unit) }
        }, workers)
        suspend fun open(site: Site): SiteSession {
            settings.setConfirmedFilters(site, "id:7", cached)
            val session = SiteSession(site, scope, GalleryGateway(site, client), PreferencesGateway(site, settings, client))
            session.switchAccount(alice)
            withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
            session.postCache.put(testPost(73, site))
            return session
        }
        try {
            val old = open(Site.FLOOFGENS)
            old.onNetworkRecovered()
            withTimeout(2_000) { started.await() }
            old.release()
            assertTrue(cancelled.isCompleted)
            val active = open(Site.BLEP)
            release.complete(Unit)
            assertNull(old.postCache.get(73))
            assertEquals(Site.BLEP, active.postCache.get(73)?.site)
            active.onNetworkRecovered()
            withTimeout(2_000) { active.preferences.state.first { it.error == net.exyz.app.R.string.denied } }
            assertFalse(active.isFilterPolicyReady())
        } finally {
            release.complete(Unit)
            workers.shutdown()
            assertTrue(workers.awaitTermination(2, TimeUnit.SECONDS))
        }
        assertNull(settings.confirmedFilters(Site.BLEP, "id:7"))
        assertEquals(cached, settings.confirmedFilters(Site.FLOOFGENS, "id:7"))
    }

    @Test
    fun offlineRefreshReportsFailureAndKeepsConfirmedProfileAndCommentRules() = runBlocking {
        var response = """{"ok":{"id":7,"name":"alice","profile_about":"artist","comment_threshold":12,"hide_comments":true,"enable_safe_mode":true,"blacklisted_tags":"fox","blacklist_users":true}}"""
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
            override fun cancel(requestId: Long) = Unit
        })
        session.switchAccount(Credentials("alice", "test", "7"))
        val confirmed = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, confirmed.origin)
        assertTrue(confirmed.filterReady)
        response = """{"err":{"code":"network"}}"""
        session.preferences.refresh()
        val failed = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertEquals(confirmed.value, failed.value)
        assertEquals(confirmed.value, failed.fullPreferences)
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, failed.origin)
        assertEquals(net.exyz.app.R.string.network_error, failed.error)
        assertTrue(failed.ready)
        assertTrue(failed.filterReady)
        assertFalse(failed.isCachedFilter)
    }

    @Test
    fun localPolicyEditsNeverInferLegacyTagsRatingOrUploader() {
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                error("Unexpected request $opJson")
            override fun cancel(requestId: Long) = Unit
        })
        val record = DownloadRecord(
            site = Site.E621.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
        )
        val prefs = net.exyz.app.model.SitePreferences(safe = false, blocked = "wolf")
        session.preferences.restoreGuest(prefs)
        assertTrue(session.canReadOffline(record))
        assertFalse(session.canReadOffline(record.copy(rating = null)))
        assertFalse(session.canReadOffline(record.copy(tags = emptyList())))
        assertFalse(session.canReadOffline(record.copy(tags = listOf("  "))))
        session.preferences.restoreGuest(prefs.copy(blocked = "userid:17", blockAuthors = true))
        assertFalse(session.canReadOffline(record))
        session.preferences.restoreGuest(prefs.copy(blocked = "userid:17 wolf", blockAuthors = false))
        assertTrue(session.canReadOffline(record))
        session.preferences.restoreGuest(prefs.copy(safe = true, blocked = ""))
        assertFalse(session.canReadOffline(record.copy(rating = " ")))
        assertTrue(session.canReadOffline(record))
    }

    @Test
    fun deniedPreferenceRefreshClosesOfflineAccessUntilPolicyIsConfirmedAgain() = runBlocking {
        val accepted = """{"ok":{"id":7,"name":"alice","enable_safe_mode":false,"blacklisted_tags":""}}"""
        var response = accepted
        val session = createSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = response
            override fun cancel(requestId: Long) = Unit
        })
        val record = DownloadRecord(
            site = Site.E621.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
        )
        session.switchAccount(Credentials("alice", "test", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertTrue(session.canReadOffline(record))
        assertFalse(session.canReadOffline(record.copy(site = Site.BLEP.id)))
        session.postCache.revoke(12L)
        assertFalse(session.canReadOffline(record))
        response = """{"err":{"code":"denied"}}"""
        session.preferences.refresh()
        val denied = withTimeout(2_000) { session.preferences.state.first { it.error != null } }
        assertFalse(denied.filterReady)
        assertFalse(denied.ready)
        assertEquals(FilterPolicyOrigin.UNKNOWN, denied.origin)
        assertFalse(session.canReadOffline(record.copy(postId = 13)))
        response = """{"err":{"code":"network"}}"""
        session.preferences.refresh()
        val retried = withTimeout(2_000) { session.preferences.state.first { !it.loading } }
        assertFalse(retried.filterReady)
        assertEquals(FilterPolicyOrigin.UNKNOWN, retried.origin)
        assertFalse(session.canReadOffline(record.copy(postId = 13)))
        response = accepted
        session.preferences.refresh()
        val recovered = withTimeout(2_000) { session.preferences.state.first { it.ready } }
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, recovered.origin)
        assertTrue(session.canReadOffline(record.copy(postId = 13)))
        assertFalse(session.canReadOffline(record))
    }

    @Test
    fun bootstrapRestoresStoredCredentialsLoadsPreferencesAndSyncsSafeOnly() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var offline = false
        try {
            val native = NativeClient(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"settings\"") -> {
                            if (offline) throw java.io.IOException("offline")
                            assertEquals("alice", username)
                            assertEquals("secret", apiKey)
                            """{"ok":{"id":7,"name":"alice","enable_safe_mode":false,"blacklisted_tags":"gore","blacklist_users":true}}"""
                        }
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
            )
            val settings = SettingsRepository(InMemoryPreferencesDataStore(), workerScope)
            val session = SiteSession(
                site = Site.E621,
                scope = workerScope,
                galleryGateway = GalleryGateway(Site.E621, native),
                preferencesGateway = PreferencesGateway(Site.E621, settings, native),
            )

            bootstrapSiteSession(
                site = Site.E621,
                session = session,
                scope = workerScope,
                settingsRepository = settings,
                loadCredentials = { Credentials("alice", "secret", "7") },
            )

            assertTrue(session.account.value.signedIn)
            assertEquals("alice", session.account.value.username)
            assertTrue(session.safeOnly.value)
            val ready = withTimeout(2_000) { session.preferences.state.first { it.ready } }
            assertEquals("gore", ready.value.blocked)
            offline = true
            val restarted = SiteSession(
                site = Site.E621, scope = workerScope,
                galleryGateway = GalleryGateway(Site.E621, native),
                preferencesGateway = PreferencesGateway(Site.E621, settings, native),
            )
            restarted.switchAccount(Credentials("alice", "secret", "7"))
            val cached = withTimeout(2_000) { restarted.preferences.state.first { it.filterReady } }
            assertFalse(cached.ready)
            assertTrue(cached.isCachedFilter)
            assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, cached.origin)
            assertEquals(PostFilterPolicy(safe = false, blocked = "gore", blockAuthors = true), cached.filterPolicy)
            assertNull(cached.fullPreferences)
            assertEquals(7L, cached.value.id)
            assertTrue(settings.readBackupSettings().guestPreferences.isEmpty())
            val portable = encodeBackup(BackupPayload(123, BackupSnapshot(settings = settings.readBackupSettings())))
            assertFalse(portable.contains("gore"))

            settings.edit { it.updateContent(Site.E621) { c -> c.copy(safeOnly = false) } }
            withTimeout(2_000) { session.safeOnly.first { !it } }
            assertFalse(session.isEffectiveSafe())
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun unreadableCredentialsOnSiteEntryAreNotGuestAndUnreadableSearchesCannotBeOverwritten() = runBlocking {
        val site = Site.E621
        val raw = stringPreferencesKey("saved_searches:e621:")
        val data = InMemoryPreferencesDataStore(preferencesOf(raw to "malformed"))
        val settings = SettingsRepository(data, scope)
        val native = NativeClient()
        val session = SiteSession(site, scope, GalleryGateway(site, native), PreferencesGateway(site, settings, native))
        var blocked = true
        bootstrapSiteSession(site, session, scope, settings) {
            if (blocked) throw java.io.IOException("private")
            null
        }
        val vm = FeedViewModel(session, settings, page = GalleryPage.SEARCH, queryRequired = true, coroutineScope = scope)
        assertFalse(session.isFilterPolicyReady())
        assertTrue(session.preferences.state.value.storageBlocked)
        assertNull(vm.savedSearches.value)
        blocked = false
        session.recheckSession()
        withTimeout(2_000) { session.preferences.state.first { it.filterReady } }
        assertNull(vm.savedSearches.value)
        vm.saveSearch("wrong")
        assertEquals("malformed", data.data.first()[raw])
        settings.setSavedSearches(site, null, emptyList())
        vm.loadScopedSearches()
        assertEquals(emptyList<String>(), vm.savedSearches.value)
        settings.setLocalPreferences(site, raw = "malformed")
        val guest = RestoredBackupSite(emptyList(), null, true)
        assertTrue(runCatching { session.reconcileAfterBackup(guest) { guest } }.isFailure)
        assertNull(session.currentFilterPolicy())
    }

    @Test
    fun bootstrapLoadsGuestPreferencesWithoutErrorWhenAnonymous() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val native = NativeClient(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = throw AssertionError("Guest bootstrap must not hit network: $opJson")

                    override fun cancel(requestId: Long) {}
                },
            )
            val settings = SettingsRepository(InMemoryPreferencesDataStore(), workerScope)
            val session = SiteSession(
                site = Site.BLEP,
                scope = workerScope,
                galleryGateway = GalleryGateway(Site.BLEP, native),
                preferencesGateway = PreferencesGateway(Site.BLEP, settings, native),
            )

            bootstrapSiteSession(
                site = Site.BLEP,
                session = session,
                scope = workerScope,
                settingsRepository = settings,
                loadCredentials = { null },
            )

            assertFalse(session.account.value.signedIn)
            val ready = withTimeout(2_000) { session.preferences.state.first { it.ready } }
            assertTrue(ready.filterReady)
            assertEquals(FilterPolicyOrigin.GUEST_LOCAL, ready.origin)
            assertNull(ready.error)
        } finally {
            workerScope.cancel()
        }
    }
}
