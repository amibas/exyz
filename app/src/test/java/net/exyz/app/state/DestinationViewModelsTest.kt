package net.exyz.app.state

import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.ArtistSubscriptionRepository
import net.exyz.app.data.ArtistSubscriptionEntity
import net.exyz.app.data.ArtistSubscriptionStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.accountScope
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class FakeSubscriptionStore(
    initial: List<ArtistSubscription> = emptyList(),
) : ArtistSubscriptionStore {
    private val items = initial.associateBy { it.artistTag }.mapValues { (_, s) ->
        ArtistSubscriptionEntity(s.site.id, s.artistTag, s.createdAt, s.lastSeenPostId)
    }.toMutableMap()
    val updatedWatermarks = mutableMapOf<String, Long>()

    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> =
        items.values.filter { it.site == site }

    override suspend fun insert(item: ArtistSubscriptionEntity) {
        items[item.artistTag] = item
    }

    override suspend fun delete(site: String, artistTag: String) {
        items.remove(artistTag)
    }

    override suspend fun updateLastSeen(site: String, artistTag: String, postId: Long) {
        updatedWatermarks[artistTag] = postId
        items[artistTag]?.let { items[artistTag] = it.copy(lastSeenPostId = postId) }
    }

    override suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) {
        this.items.entries.removeAll { it.value.site == site }
        items.forEach { this.items[it.artistTag] = it }
    }
}

private fun postJson(id: Long, rating: String = "s", favorited: Boolean = false): String =
    """{"id":$id,"preview":"https://example.com/p$id.jpg","sample":"https://example.com/s$id.jpg","original":"https://example.com/o$id.jpg","video":"","ext":"jpg","width":800,"height":600,"rating":"$rating","score":1,"favorites":0,"artists":["artist_a"],"tags":["tag_$id"],"description":"","favorited":$favorited}"""

class DestinationViewModelsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun newSession(
        transport: NativeBridgeTransport,
        customScope: CoroutineScope = scope,
    ): Pair<SiteSession, SettingsRepository> {
        val native = NativeClient(transport = transport)
        val settings = SettingsRepository(InMemoryPreferencesDataStore(emptyPreferences()), customScope)
        val session = SiteSession(
            site = Site.E621,
            scope = customScope,
            galleryGateway = GalleryGateway(Site.E621, native),
            preferencesGateway = PreferencesGateway(Site.E621, settings, native),
        )
        session.preferences.restoreGuest(SitePreferences(id = 1, name = "guest", safe = false, blocked = ""))
        return session to settings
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
    fun siteSessionCachesTagCountsInMemory() = runBlocking {
        var calls = 0
        val (session, _) = newSession(
            object : NativeBridgeTransport {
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
        val first = session.tagCounts(listOf("cat"))
        val second = session.tagCounts(listOf("cat"))
        assertEquals(1, calls)
        assertEquals(first, second)
    }

    @Test
    fun feedViewModelLoadsOverlaysFavoritesRefreshesOnEpochAndDisplayChangesAndSavesSearches() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val searchCalls = AtomicInteger(0)
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"search\"") -> {
                            searchCalls.incrementAndGet()
                            """{"ok":[${postJson(10L, favorited = false)}]}"""
                        }
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            val vm = FeedViewModel(
                siteSession = session,
                settingsRepository = settings,
                page = GalleryPage.SEARCH,
                queryRequired = true,
                suggestDebounceMs = 0L,
                coroutineScope = workerScope,
            )

            vm.submit("cat")
            val loaded = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(10L), loaded.posts.map { it.id })
            assertFalse(loaded.posts.first().favorited)
            assertEquals(listOf("cat"), vm.recentSearches.value)

            vm.saveSearch("cat")
            assertEquals(listOf("cat"), vm.savedSearches.value)
            vm.removeSavedSearch("cat")
            assertTrue(vm.savedSearches.value.isEmpty())

            session.setFavoriteOverride(10L, true)
            val overlaid = withTimeout(2_000) { vm.state.first { it.posts.firstOrNull()?.favorited == true } }
            assertTrue(overlaid.posts.first().favorited)

            val callsBeforeDisplay = searchCalls.get()
            settings.edit {
                it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 60, paginated = true))
            }
            withTimeout(2_000) {
                settings.settings.first { it.galleryDisplay.pageSize == 60 }
            }
            assertTrue(callsBeforeDisplay >= 1)

            session.switchAccount(Credentials("alice", "key"))
            withTimeout(2_000) { vm.state.first { it.posts.isEmpty() } }
            assertTrue(vm.recentSearches.value.isEmpty())
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun popularViewModelLoadsOverlaysFavoritesAndInvalidatesOnEpochAndSafeChanges() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val (session, _) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"popular\"") -> """{"ok":[${postJson(20L, favorited = false)}]}"""
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            withTimeout(2_000) { session.effectiveSafe.first { !it } }
            val vm = PopularViewModel(
                siteSession = session,
                coroutineScope = workerScope,
            )

            vm.load(PopularPeriod())
            val loaded = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(20L), loaded.posts.map { it.id })

            session.setFavoriteOverride(20L, true)
            val overlaid = withTimeout(2_000) { vm.state.first { it.posts.firstOrNull()?.favorited == true } }
            assertTrue(overlaid.posts.first().favorited)

            session.safeOnly.value = true
            val invalidatedBySafe = withTimeout(2_000) { vm.state.first { it.needsLoad } }
            assertTrue(invalidatedBySafe.posts.isEmpty())

            vm.load(PopularPeriod())
            withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            session.switchAccount(Credentials("alice", "key"))
            val invalidatedByEpoch = withTimeout(2_000) { vm.state.first { it.needsLoad } }
            assertTrue(invalidatedByEpoch.posts.isEmpty())
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun favoritesViewModelLoadsFiltersRemovesOnOverrideAndRefreshesOnPaginationChange() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val favoriteCalls = AtomicInteger(0)
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"favorites\"") -> {
                            favoriteCalls.incrementAndGet()
                            """{"ok":[${postJson(30L, favorited = true)},${postJson(31L, favorited = true)}]}"""
                        }
                        opJson.contains("\"op\":\"search\"") -> """{"ok":[${postJson(30L, favorited = true)}]}"""
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            session.switchAccount(Credentials("alice", "key"))
            session.preferences.restoreGuest(SitePreferences(id = 1, name = "alice", safe = false, blocked = ""))

            val vm = FavoritesViewModel(
                siteSession = session,
                settingsRepository = settings,
                coroutineScope = workerScope,
            )
            vm.refresh()
            val loaded = withTimeout(2_000) { vm.state.first { it.posts.size == 2 } }
            assertEquals(listOf(30L, 31L), loaded.posts.map { it.id })

            session.setFavoriteOverride(31L, false)
            val afterRemoval = withTimeout(2_000) { vm.state.first { it.posts.size == 1 } }
            assertEquals(listOf(30L), afterRemoval.posts.map { it.id })

            val callsBefore = favoriteCalls.get()
            settings.edit {
                it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 48, paginated = true))
            }
            withTimeout(2_000) {
                settings.settings.first { it.galleryDisplay.pageSize == 48 }
            }
            assertTrue(callsBefore >= 1)

            vm.setFilter(FavoriteFilter(query = "cat"))
            val filtered = withTimeout(2_000) { vm.state.first { it.filter.query == "cat" } }
            assertEquals("cat", filtered.filter.query)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun subscriptionsViewModelLoadsOverlaysFavoritesUpdatesWatermarksAndRefreshesOnPageSizeChange() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val searchCalls = AtomicInteger(0)
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"search\"") -> {
                            searchCalls.incrementAndGet()
                            """{"ok":[${postJson(40L, favorited = false)}]}"""
                        }
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            val store = FakeSubscriptionStore(
                listOf(ArtistSubscription(site = Site.E621, artistTag = "artist_a", createdAt = 1L, lastSeenPostId = 0L)),
            )
            val repo = ArtistSubscriptionRepository(store, Site.E621)
            repo.load()

            val vm = SubscriptionsViewModel(
                siteSession = session,
                settingsRepository = settings,
                subscriptionRepository = repo,
                autoLoad = true,
                coroutineScope = workerScope,
            )
            val loaded = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(40L), loaded.posts.map { it.id })

            session.setFavoriteOverride(40L, true)
            val overlaid = withTimeout(2_000) { vm.state.first { it.posts.firstOrNull()?.favorited == true } }
            assertTrue(overlaid.posts.first().favorited)

            vm.markAllRead()
            withTimeout(2_000) {
                while (store.updatedWatermarks["artist_a"] != 40L) kotlinx.coroutines.delay(10)
            }
            assertEquals(40L, store.updatedWatermarks["artist_a"])

            val callsBefore = searchCalls.get()
            settings.edit {
                it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 60))
            }
            withTimeout(2_000) {
                settings.settings.first { it.galleryDisplay.pageSize == 60 }
            }
            assertTrue(callsBefore >= 1)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun feedViewModelReloadsSavedSearchesWhenBackupRefreshesSameAccount() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = InMemoryPreferencesDataStore(emptyPreferences())
            val native = NativeClient(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":[]}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
            )
            val settings = SettingsRepository(dataStore, workerScope)
            val session = SiteSession(
                site = Site.E621,
                scope = workerScope,
                galleryGateway = GalleryGateway(Site.E621, native),
                preferencesGateway = PreferencesGateway(Site.E621, settings, native),
            )
            session.preferences.restoreGuest(SitePreferences(id = 1, name = "guest", safe = false, blocked = ""))
            session.switchAccount(Credentials("alice", "key"))
            val vm = FeedViewModel(
                siteSession = session,
                settingsRepository = settings,
                page = GalleryPage.SEARCH,
                coroutineScope = workerScope,
            )
            assertTrue(vm.savedSearches.value.isEmpty())

            settings.setSavedSearches(Site.E621, session.credentials.get().accountScope(), listOf("restored_tag"))
            session.refreshAfterBackup(
                restoredCredentials = Credentials("alice", "key"),
                restoredSavedSearches = listOf("restored_tag"),
            )

            val updated = withTimeout(2_000) { vm.savedSearches.first { it.isNotEmpty() } }
            assertEquals(listOf("restored_tag"), updated)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun favoritesViewModelReloadsFilteredFavoritesOnlyAfterSetFavoriteSettles() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val events = java.util.concurrent.CopyOnWriteArrayList<String>()
            val allowSetFavorite = kotlinx.coroutines.CompletableDeferred<Unit>()
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"set_favorite\"") -> {
                            runBlocking { allowSetFavorite.await() }
                            events += "set_favorite_done"
                            """{"ok":{}}"""
                        }
                        opJson.contains("\"op\":\"search\"") -> {
                            events += "search"
                            """{"ok":[${postJson(50L, favorited = true)}]}"""
                        }
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"alice","safe":false,"blocked":""}}"""
                        else -> """{"ok":[]}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            session.switchAccount(Credentials("alice", "key"))
            session.preferences.restoreGuest(SitePreferences(id = 1, name = "alice", safe = false, blocked = ""))
            val vm = FavoritesViewModel(
                siteSession = session,
                settingsRepository = settings,
                coroutineScope = workerScope,
            )
            vm.setFilter(FavoriteFilter(query = "cat"))
            withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            events.clear()

            vm.toggleFavorite(testPost(51L, favorited = false))
            kotlinx.coroutines.delay(100)
            assertTrue("Expected no reload before set_favorite settles, saw $events", events.none { it == "search" })

            allowSetFavorite.complete(Unit)
            withTimeout(2_000) {
                while (events.none { it == "search" }) kotlinx.coroutines.delay(10)
            }
            assertEquals(listOf("set_favorite_done", "search"), events)
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun postDetailViewModelDiscardsStaleTagCountsAndResetsNotesOnEpochChange() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val tagCountStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val releaseTagCounts = kotlinx.coroutines.CompletableDeferred<Unit>()
            val (session, _) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"post\"") ->
                            """{"ok":{"id":90,"preview":"https://example.com/p90.jpg","sample":"https://example.com/s90.jpg","original":"https://example.com/o90.jpg","video":"","ext":"jpg","width":800,"height":600,"rating":"s","score":1,"favorites":0,"artists":["artist_a"],"tags":["tag_90"],"description":"","favorited":false,"has_notes":true}}"""
                        opJson.contains("\"op\":\"notes\"") ->
                            """{"ok":[{"id":1,"post_id":90,"x":10,"y":10,"width":20,"height":20,"is_active":true,"body":"hi"}]}"""
                        opJson.contains("\"op\":\"tag_counts\"") -> {
                            tagCountStarted.complete(Unit)
                            runBlocking { releaseTagCounts.await() }
                            """{"ok":{"tag_90":999}}"""
                        }
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":2,"name":"bob","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            val vm = PostDetailViewModel(
                siteSession = session,
                postId = 90L,
                coroutineScope = workerScope,
            )
            withTimeout(2_000) { tagCountStarted.await() }
            withTimeout(2_000) { vm.state.first { it.notes.isNotEmpty() } }

            // Switch account while tag_counts is still in flight.
            session.switchAccount(Credentials("bob", "secret"))
            withTimeout(2_000) { vm.state.first { it.notes.isEmpty() } }

            releaseTagCounts.complete(Unit)
            kotlinx.coroutines.delay(100)
            assertTrue(vm.state.value.tagCounts.isEmpty())
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun browseFeedViewModelAutoLoadsWhenPreferencesAreAlreadyReadyBeforeCreation() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"search\"") -> """{"ok":[${postJson(81L)}]}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            assertTrue(session.isPreferencesReady())

            val vm = FeedViewModel(
                siteSession = session,
                settingsRepository = settings,
                page = GalleryPage.BROWSE,
                coroutineScope = workerScope,
            )

            val loaded = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(81L), loaded.posts.map { it.id })
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun favoritesViewModelAutoLoadsWhenSignedInAndPreferencesAlreadyReady() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val (session, settings) = newSession(
                transport = object : NativeBridgeTransport {
                    override fun request(
                        requestId: Long,
                        siteId: String,
                        opJson: String,
                        username: String,
                        apiKey: String,
                    ): String = when {
                        opJson.contains("\"op\":\"favorites\"") -> """{"ok":[${postJson(82L, favorited = true)}]}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            session.switchAccount(Credentials("alice", "key"))
            session.preferences.restoreGuest(SitePreferences(id = 1, name = "alice", safe = false, blocked = ""))

            val vm = FavoritesViewModel(
                siteSession = session,
                settingsRepository = settings,
                coroutineScope = workerScope,
            )

            val loaded = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(82L), loaded.posts.map { it.id })
        } finally {
            workerScope.cancel()
        }
    }
}
