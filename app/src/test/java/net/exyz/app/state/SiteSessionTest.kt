package net.exyz.app.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.bootstrapSiteSession
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.PostFilterPolicy
import net.exyz.app.model.Site
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
            saveRemote = { _, _, _, updated -> saves++; updated },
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

            settings.edit { it.updateContent(Site.E621) { c -> c.copy(safeOnly = false) } }
            withTimeout(2_000) { session.safeOnly.first { !it } }
            assertFalse(session.isEffectiveSafe())
        } finally {
            workerScope.cancel()
        }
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
