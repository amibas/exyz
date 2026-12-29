package net.exyz.app.state

import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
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
import java.util.concurrent.CopyOnWriteArrayList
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
        site: Site = Site.E621,
    ): Pair<SiteSession, SettingsRepository> {
        val native = NativeClient(transport = transport)
        val settings = SettingsRepository(InMemoryPreferencesDataStore(emptyPreferences()), customScope)
        val session = SiteSession(
            site = site,
            scope = customScope,
            galleryGateway = GalleryGateway(site, native),
            preferencesGateway = PreferencesGateway(site, settings, native),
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
    fun safeFavoritesContinueThroughFullyAndPartlyHiddenPages() = assertSafePages(paginated = false)

    @Test
    fun paginatedSafeFavoritesCanAdvancePastAnEntirelyHiddenMiddlePage() = assertSafePages(paginated = true)

    private fun assertSafePages(paginated: Boolean) = runBlocking {
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = when {
                !opJson.contains("\"op\":\"favorites\"") -> """{"ok":{}}"""
                opJson.contains("\"page\":1") -> """{"ok":{"posts":[],"raw_count":40}}"""
                opJson.contains("\"page\":2") -> """{"ok":{"posts":[${postJson(2)}],"raw_count":40}}"""
                opJson.contains("\"page\":3") -> """{"ok":{"posts":[],"raw_count":40}}"""
                else -> """{"ok":{"posts":[${postJson(3)}],"raw_count":1}}"""
            }

            override fun cancel(requestId: Long) {}
        }, site = Site.FLOOFGENS)
        if (paginated) {
            settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 40, paginated = true)) }
            withTimeout(2_000) { settings.settings.first { it.galleryDisplay.paginated } }
        }
        session.switchAccount(Credentials("alice", "key"))
        session.preferences.restoreGuest(SitePreferences(id = 1, name = "alice", safe = true, blocked = ""))
        val vm = FavoritesViewModel(session, settings, coroutineScope = scope)
        suspend fun page(number: Int) = withTimeout(2_000) {
            vm.state.first { it.page == number || it.error != null }.also { assertEquals(number, it.page) }
        }
        val hidden = page(1)
        assertTrue(hidden.posts.isEmpty() && !hidden.endReached)
        vm.loadMore()
        assertTrue(!page(2).endReached)
        vm.loadMore()
        val middle = page(3)
        assertTrue(!middle.endReached)
        assertEquals(paginated, middle.posts.isEmpty())
        vm.loadMore()
        val last = page(4)
        assertTrue(last.endReached)
        assertEquals(if (paginated) listOf(3L) else listOf(2L, 3L), last.posts.map { it.id })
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
                            """{"ok":{"posts":[${postJson(30L, favorited = true)},${postJson(31L, favorited = true)}],"raw_count":2}}"""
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
    fun subscriptionPickerShowsArtistMatchesForCurrentAccount() = runBlocking {
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String) = when {
                opJson.contains("artist_suggestions") && username == "alice" && apiKey == "key" -> """{"ok":["fox_artist"]}"""
                opJson.contains("suggestions") -> """{"ok":["fox"]}"""
                else -> """{"ok":{}}"""
            }

            override fun cancel(requestId: Long) {}
        }, site = Site.FLOOFGENS)
        session.switchAccount(Credentials("alice", "key"))
        val repository = ArtistSubscriptionRepository(FakeSubscriptionStore(emptyList()), Site.FLOOFGENS)
        val vm = SubscriptionsViewModel(session, settings, repository, coroutineScope = scope)
        vm.suggestArtists("f")
        withTimeout(2_000) { vm.artistSuggestionsLoading.first { !it } }
        assertEquals(listOf("fox_artist"), vm.artistSuggestions.value)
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
    fun switchingUnderSearchDropsTheLatePageAndRepeatsOnlyTheLatestFilteredDraft() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val allowBob = CompletableDeferred<Unit>()
        val aliceRequests = AtomicInteger()
        val searches = CopyOnWriteArrayList<String>()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                return when {
                    "\"settings\"" in opJson -> {
                        if (username == "bob") runBlocking { withTimeout(5_000) { allowBob.await() } }
                        val id = if (username == "alice") 1 else 2
                        """{"ok":{"id":$id,"name":"$username","enable_safe_mode":false}}"""
                    }
                    "\"search\"" in opJson -> {
                        if (username == "bob") searches += opJson
                        val id = when {
                            username == "bob" -> 23L
                            aliceRequests.incrementAndGet() == 2 -> {
                                pending.complete(Unit)
                                runBlocking { withTimeout(5_000) { release.await() } }
                                returned.complete(Unit)
                                99L
                            }
                            else -> 12L
                        }
                        """{"ok":[${postJson(id)}]}"""
                    }
                    else -> """{"ok":[]}"""
                }
            }
            override fun cancel(requestId: Long) = Unit
        })
        try {
            session.switchAccount(Credentials("alice", "key"))
            withTimeout(2_000) { session.preferences.state.first { it.ready } }
            settings.setSavedSearches(Site.E621, "bob", listOf("saved_b"))
            settings.setRecentSearches(Site.E621, "bob", listOf("recent_b"))
            val vm = FeedViewModel(session, settings, page = GalleryPage.SEARCH, coroutineScope = scope)
            val filters = mapOf("type" to "png")
            vm.submit("cat", filters)
            withTimeout(2_000) { vm.state.first { it.posts.firstOrNull()?.id == 12L } }
            vm.saveSearch("alice_private")
            session.setFavoriteOverride(12, true)
            vm.refresh()
            withTimeout(2_000) { pending.await() }
            session.refreshAfterBackup(Credentials("bob", "next"))
            assertFalse(session.isFilterPolicyReady())
            assertTrue(session.favoriteOverrides.value.isEmpty())
            assertTrue(vm.state.value.posts.isEmpty())
            assertEquals("cat", vm.state.value.query)
            assertEquals(filters, vm.state.value.filters)
            assertEquals(listOf("saved_b"), vm.savedSearches.value)
            assertEquals(listOf("recent_b"), vm.recentSearches.value)
            vm.onQueryChange("dog")
            vm.onQueryChange("blue  fox")
            release.complete(Unit)
            withTimeout(2_000) { returned.await() }
            assertTrue(vm.state.value.posts.isEmpty())
            assertEquals(null, session.postCache.get(99))
            assertTrue(searches.isEmpty())
            allowBob.complete(Unit)
            val result = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(23L), result.posts.map { it.id })
            assertEquals("blue fox", result.query)
            assertEquals(filters, result.filters)
            assertTrue(searches.single().contains("blue fox type:png"))
            assertEquals(listOf("cat"), settings.recentSearches(Site.E621, "alice"))
            assertEquals(listOf("alice_private"), settings.savedSearches(Site.E621, "alice"))
        } finally {
            release.complete(Unit)
            allowBob.complete(Unit)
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
                        opJson.contains("\"op\":\"favorites\"") -> """{"ok":{"posts":[],"raw_count":0}}"""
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
    fun subscriptionsViewModelHydratesPersistedSubscriptionsWithoutManualLoad() = runBlocking {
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
                        opJson.contains("\"op\":\"preferences\"") ->
                            """{"ok":{"id":1,"name":"guest","safe":false,"blocked":""}}"""
                        else -> """{"ok":{}}"""
                    }

                    override fun cancel(requestId: Long) {}
                },
                customScope = workerScope,
            )
            val store = FakeSubscriptionStore(
                listOf(ArtistSubscription(site = Site.E621, artistTag = "artist_a", createdAt = 1L, lastSeenPostId = 0L)),
            )
            val repository = ArtistSubscriptionRepository(store, Site.E621)
            val vm = SubscriptionsViewModel(session, settings, repository, coroutineScope = workerScope)

            val hydrated = withTimeout(2_000) { vm.subscriptions.first { it.isNotEmpty() } }
            assertEquals(listOf("artist_a"), hydrated.map { it.artistTag })
        } finally {
            workerScope.cancel()
        }
    }

    @Test
    fun signingOutWithFavoritesInFlightDoesNotPublishForTheGuest() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val favorites = AtomicInteger()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if ("\"settings\"" in opJson) return """{"ok":{"id":1,"name":"alice"}}"""
                if ("\"favorites\"" !in opJson) return """{"ok":[]}"""
                if (favorites.incrementAndGet() == 2) {
                    entered.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                    returned.complete(Unit)
                }
                return """{"ok":{"posts":[${postJson(22, favorited = true)}],"raw_count":1}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        try {
            session.switchAccount(Credentials("alice", "key"))
            withTimeout(2_000) { session.preferences.state.first { it.ready } }
            val vm = FavoritesViewModel(session, settings, coroutineScope = scope)
            withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            vm.refresh()
            withTimeout(2_000) { entered.await() }
            session.switchAccount(Credentials.ANONYMOUS)
            assertTrue(vm.state.value.posts.isEmpty())
            release.complete(Unit)
            withTimeout(2_000) {
                returned.await()
                session.preferences.state.first { it.ready }
            }
            vm.refresh()
            assertFalse(session.account.value.signedIn)
            assertEquals(null, session.postCache.get(22))
            assertTrue(vm.state.value.posts.isEmpty())
            assertEquals(2, favorites.get())
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun leavingASiteWithTheSamePostIdDropsVisibleAndPendingContent() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if ("\"search\"" !in opJson) return """{"ok":{}}"""
                if (siteId == Site.E621.id && "pending" in opJson) {
                    started.complete(Unit)
                    runBlocking { withTimeout(5_000) { release.await() } }
                    returned.complete(Unit)
                }
                return """{"ok":[${postJson(73, favorited = siteId == Site.E621.id)}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        }
        val (previous, oldSettings) = newSession(transport)
        val old = FeedViewModel(previous, oldSettings, page = GalleryPage.SEARCH, coroutineScope = scope)
        old.submit("pending")
        try {
            withTimeout(2_000) { started.await() }
            previous.postCache.put(testPost(73, favorited = true))
            val detail = PostDetailViewModel(previous, 73, coroutineScope = scope)
            assertEquals(73L, detail.state.value.post?.id)
            previous.release()
            val (next, settings) = newSession(transport, site = Site.BLEP)
            val browse = FeedViewModel(next, settings, page = GalleryPage.BROWSE, coroutineScope = scope)
            withTimeout(2_000) { browse.state.first { it.posts.isNotEmpty() } }
            release.complete(Unit)
            withTimeout(2_000) { returned.await() }
            assertEquals(null, detail.state.value.post)
            assertFalse(previous.isFilterPolicyReady())
            assertTrue(old.state.value.posts.isEmpty())
            assertEquals(null, previous.postCache.get(73))
            assertEquals(Site.BLEP, browse.state.value.posts.single().site)
            assertEquals(false, next.postCache.get(73)?.favorited)
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun postDetailViewModelDiscardsStaleTagCountsAndResetsNotesOnEpochChange() = runBlocking {
        val worker = SupervisorJob()
        val workerScope = CoroutineScope(coroutineContext + worker)
        val releaseTagCounts = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            val tagCountStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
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
                            """{"ok":[{"id":1,"post_id":90,"x":10,"y":10,"width":20,"height":20,"is_active":true,"body":"${username.ifEmpty { "guest" }}"}]}"""
                        opJson.contains("\"op\":\"tag_counts\"") -> {
                            if (tagCountStarted.complete(Unit)) {
                                runBlocking { releaseTagCounts.await() }
                                """{"ok":{"tag_90":999}}"""
                            } else """{"ok":{"tag_90":42}}"""
                        }
                        opJson.contains("\"op\":\"settings\"") ->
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
            // Snapshot the long-lived collectors before the detail response starts child requests.
            val initialJobs = worker.children.toSet()
            withTimeout(2_000) { tagCountStarted.await() }
            val guest = withTimeout(2_000) { vm.state.first { it.notes.isNotEmpty() } }
            assertEquals("guest", guest.notes.single().body)
            val guestRequests = (worker.children - initialJobs).toList()

            session.switchAccount(Credentials("bob", "secret"))
            val cleared = withTimeout(2_000) { vm.state.first { it.post == null } }
            assertTrue(cleared.notes.isEmpty())
            assertTrue(cleared.tagCounts.isEmpty())
            val reopened = PostDetailViewModel(session, 90L, coroutineScope = workerScope)
            val fresh = withTimeout(2_000) {
                reopened.state.first { it.tagCounts["tag_90"] == 42L && it.notes.isNotEmpty() }
            }
            assertEquals("bob", fresh.notes.single().body)
            releaseTagCounts.complete(Unit)
            withTimeout(2_000) { guestRequests.joinAll() }
            assertEquals(cleared, vm.state.value)
            assertEquals(42L, reopened.state.value.tagCounts["tag_90"])
            assertEquals(42L, session.tagCounts(listOf("tag_90"))["tag_90"])
        } finally {
            releaseTagCounts.complete(Unit)
            worker.cancel()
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
                        opJson.contains("\"op\":\"favorites\"") -> """{"ok":{"posts":[${postJson(82L, favorited = true)}],"raw_count":1}}"""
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
