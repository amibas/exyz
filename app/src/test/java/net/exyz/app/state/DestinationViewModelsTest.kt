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
import net.exyz.app.data.SubscriptionReadChange
import net.exyz.app.data.BrowsingHistoryRepository
import net.exyz.app.data.BrowsingHistoryStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.ReadingProgressEntity
import net.exyz.app.data.ReadingProgressRepository
import net.exyz.app.data.ReadingProgressStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.accountScope
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.ReadingProgress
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

    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> =
        items.values.filter { it.site == site }

    override suspend fun insert(item: ArtistSubscriptionEntity) {
        items[item.artistTag] = item
    }

    override suspend fun delete(site: String, artistTag: String) {
        items.remove(artistTag)
    }

    override suspend fun updateCoverage(site: String, change: SubscriptionReadChange): List<ArtistSubscriptionEntity> =
        loadAll(site).map(change::applyTo).also { rows -> rows.forEach { items[it.artistTag] = it } }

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
            assertEquals(emptyList<String>(), withTimeout(2_000) { vm.savedSearches.first { it != null } })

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
    fun manualRefreshReloadsCurrentPageAndNewQueryStartsAtFirstPage() = runBlocking {
        val pages = CopyOnWriteArrayList<Int>()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                val page = opJson.substringAfter("\"page\":").takeWhile(Char::isDigit).toInt()
                pages += page
                return """{"ok":[${postJson(page.toLong())}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(paginated = true)) }
        val search = FeedViewModel(session, settings, page = GalleryPage.SEARCH, coroutineScope = scope)
        search.submit("fox")
        withTimeout(2_000) { search.state.first { it.page == 1 } }
        search.goToPage(3)
        withTimeout(2_000) { search.state.first { it.page == 3 } }
        search.requestRefresh()
        val refreshed = withTimeout(2_000) { search.state.first { it.refreshed && !it.loading } }
        assertEquals(3, refreshed.page)
        assertEquals(3L, refreshed.posts.single().id)
        search.submit("bear")
        withTimeout(2_000) { search.state.first { it.page == 1 } }
        assertEquals(listOf(1, 3, 3, 1), pages)
    }

    @Test
    fun restoredSearchWaitsForPolicyAndFallsBackOnlyWhenItsPageDisappears() = runBlocking {
        val pages = CopyOnWriteArrayList<Int>()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                val page = opJson.substringAfter("\"page\":").takeWhile(Char::isDigit).toInt()
                pages += page
                return if (page == 3) """{"ok":[]}""" else """{"ok":[${postJson(page.toLong())}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(paginated = true)) }
        settings.setRecentSearches(Site.E621, queries = listOf("bear", "fox"))
        session.preferences.clear()
        val search = FeedViewModel(session, settings, page = GalleryPage.SEARCH, coroutineScope = scope)
        search.restoreSearch("fox", emptyMap(), SortMode.NEWEST, RankingPeriod.DAY, 2)
        assertTrue(pages.isEmpty())
        session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = ""))
        withTimeout(2_000) { search.state.first { it.page == 2 } }
        assertEquals(listOf(2), pages)
        search.restoreSearch("fox", emptyMap(), SortMode.NEWEST, RankingPeriod.DAY, 3)
        val first = withTimeout(2_000) { search.state.first { it.page == 1 } }
        assertEquals(1L, first.posts.single().id)
        assertEquals(listOf(2, 3, 1), pages)
        assertEquals(listOf("bear", "fox"), settings.recentSearches(Site.E621))
    }

    @Test
    fun popularWaitsForPolicyAndOnlyLoadsTheLatestSelectedPeriod() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val (session, _) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                requests += opJson
                return """{"ok":[${postJson(20L, rating = " S ")},${postJson(21L, rating = "e")}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        session.preferences.clear()
        val vm = PopularViewModel(session, initialActive = false, coroutineScope = scope)
        vm.setActive(true)
        val chosen = PopularPeriod(date = java.time.LocalDate.of(2025, 2, 3))
        vm.load(chosen)
        assertEquals(chosen, vm.state.value.period)
        assertTrue(vm.state.value.needsLoad)
        assertTrue(requests.isEmpty())
        session.preferences.restoreGuest(SitePreferences(safe = true))
        val loaded = withTimeout(2000) { vm.state.first { !it.loading && !it.needsLoad } }
        assertEquals(listOf(20L), loaded.posts.map { it.id })
        assertTrue("2025-02-03" in requests.single() && "\"safe_only\":true" in requests.single())
    }

    @Test
    fun popularKeepsTheSelectedPeriodAndEligibleRowsOnRefreshFailure() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val (session, _) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                requests += opJson
                return if (requests.size == 2) """{"err":{"code":"network"}}"""
                else """{"ok":[${postJson(requests.size.toLong())}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val vm = PopularViewModel(session, coroutineScope = scope)
        val period = PopularPeriod(date = java.time.LocalDate.of(2025, 1, 2))
        assertTrue(requests.isEmpty())
        vm.load(period)
        withTimeout(2000) { vm.state.first { it.posts.isNotEmpty() } }
        vm.refresh()
        val failed = withTimeout(2000) { vm.state.first { it.error != null } }
        assertEquals(listOf(1L), failed.posts.map { it.id })
        assertEquals(period, failed.period)
        vm.refresh()
        withTimeout(2000) { vm.state.first { it.posts.singleOrNull()?.id == 3L } }
        assertEquals(3, requests.size)
        assertTrue(requests.all { "2025-01-02" in it })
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

            vm.setActive(false)
            session.safeOnly.value = true
            val invalidatedBySafe = withTimeout(2_000) { vm.state.first { it.needsLoad } }
            assertEquals(listOf(20L), invalidatedBySafe.posts.map { it.id })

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
    fun inactiveDestinationsCoalescePolicyAndDisplayChangesIntoOneRefreshOnReturn() = runBlocking {
        val searchTags = CopyOnWriteArrayList<String>()
        val favoriteCalls = CopyOnWriteArrayList<String>()
        val popularCalls = CopyOnWriteArrayList<String>()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                "\"op\":\"search\"" in opJson -> {
                    searchTags += opJson
                    """{"ok":[${postJson(11L, rating = " S ")},${postJson(12L, rating = "e")}]}"""
                }
                "\"op\":\"favorites\"" in opJson -> {
                    favoriteCalls += opJson
                    """{"ok":{"posts":[${postJson(21L, rating = " S ", favorited = true)},${postJson(22L, rating = "e", favorited = true)}],"raw_count":2}}"""
                }
                "\"op\":\"popular\"" in opJson -> {
                    popularCalls += opJson
                    """{"ok":[${postJson(31L, rating = " S ")},${postJson(32L, rating = "e")}]}"""
                }
                else -> """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        session.switchAccount(Credentials("alice", "key"))
        session.preferences.restoreGuest(SitePreferences(1, "alice", safe = false, blocked = ""))
        val subStore = FakeSubscriptionStore(
            listOf(ArtistSubscription(Site.E621, "artist_a", 1L, 5L)),
        )
        val subRepo = ArtistSubscriptionRepository(subStore, Site.E621).also { it.load() }

        val browse = FeedViewModel(session, settings, page = GalleryPage.BROWSE, initialActive = false, coroutineScope = scope)
        val search = FeedViewModel(session, settings, page = GalleryPage.SEARCH, initialActive = false, coroutineScope = scope)
        val favorites = FavoritesViewModel(session, settings, initialActive = false, coroutineScope = scope)
        val popular = PopularViewModel(session, initialActive = false, coroutineScope = scope)
        val subscriptions = SubscriptionsViewModel(session, settings, subRepo, autoLoad = false, initialActive = false, coroutineScope = scope)

        // A restored Search can receive its route input before becoming active.
        search.submit("fox")
        assertFalse(search.state.value.loading)
        assertTrue(search.state.value.posts.isEmpty())
        assertTrue(searchTags.isEmpty() && favoriteCalls.isEmpty() && popularCalls.isEmpty())

        // Activate each once, then move inactive.
        browse.setActive(true)
        withTimeout(2_000) { browse.state.first { it.posts.size == 2 } }
        browse.setActive(false)
        search.setActive(true)
        withTimeout(2_000) { search.state.first { it.posts.size == 2 } }
        search.setActive(false)
        favorites.setActive(true)
        withTimeout(2_000) { favorites.state.first { it.posts.size == 2 } }
        favorites.setActive(false)
        val period = PopularPeriod(date = java.time.LocalDate.of(2025, 2, 3))
        popular.setActive(true)
        withTimeout(2_000) { popular.state.first { it.posts.size == 2 } }
        assertEquals(1, popularCalls.size)
        popular.load(period)
        withTimeout(2_000) { popular.state.first { it.period == period && !it.loading && it.posts.size == 2 } }
        assertEquals(2, popularCalls.size)
        popular.setActive(false)
        subscriptions.setActive(true)
        subscriptions.ensureLoaded()
        withTimeout(2_000) { subscriptions.state.first { it.posts.size == 2 } }
        subscriptions.setActive(false)

        val baseSearch = searchTags.size
        val baseFavorites = favoriteCalls.size
        val basePopular = popularCalls.size

        // Multiple intermediate policy and paging changes while inactive trigger ZERO requests.
        session.safeOnly.value = true
        assertEquals(listOf(11L), browse.state.value.posts.map { it.id })
        assertEquals(listOf(11L), search.state.value.posts.map { it.id })
        assertEquals(listOf(21L), favorites.state.value.posts.map { it.id })
        assertEquals(listOf(31L), popular.state.value.posts.map { it.id })
        assertEquals(listOf(11L), subscriptions.state.value.posts.map { it.id })
        session.safeOnly.value = false
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 55)) }
        withTimeout(2_000) { settings.settings.first { it.galleryDisplay.pageSize == 55 } }
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 70, paginated = true)) }
        withTimeout(2_000) { settings.settings.first { it.galleryDisplay.pageSize == 70 } }
        assertEquals(baseSearch, searchTags.size)
        assertEquals(baseFavorites, favoriteCalls.size)
        assertEquals(basePopular, popularCalls.size)

        // Returning to each destination sends exactly ONE request with the latest state.
        browse.setActive(true)
        withTimeout(2_000) { while (searchTags.size != baseSearch + 1) kotlinx.coroutines.delay(5) }
        assertTrue("\"limit\":70" in searchTags.last() && "rating:s" !in searchTags.last())

        search.setActive(true)
        withTimeout(2_000) { while (searchTags.size != baseSearch + 2) kotlinx.coroutines.delay(5) }
        assertTrue("\"limit\":70" in searchTags.last() && "fox" in searchTags.last() && "rating:s" !in searchTags.last())

        favorites.setActive(true)
        withTimeout(2_000) { while (favoriteCalls.size != baseFavorites + 1) kotlinx.coroutines.delay(5) }
        assertTrue("\"limit\":70" in favoriteCalls.last() && "\"safe_only\":false" in favoriteCalls.last())

        popular.setActive(true)
        withTimeout(2_000) { while (popularCalls.size != basePopular + 1) kotlinx.coroutines.delay(5) }
        assertTrue("2025-02-03" in popularCalls.last() && "\"safe_only\":false" in popularCalls.last())

        subscriptions.setActive(true)
        withTimeout(2_000) { while (searchTags.size != baseSearch + 3) kotlinx.coroutines.delay(5) }
        assertTrue("\"limit\":70" in searchTags.last() && "artist_a" in searchTags.last() && "rating:s" !in searchTags.last())
    }

    @Test
    fun readinessOnlyAndBlacklistOnlyChangesDoNotReloadDestinations() = runBlocking {
        val searchCalls = AtomicInteger()
        val favoriteCalls = AtomicInteger()
        val popularCalls = AtomicInteger()
        var failSettings = true
        var remoteBlocked = ""
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                "\"op\":\"settings\"" in opJson -> {
                    if (failSettings) """{"err":{"code":"network"}}"""
                    else """{"ok":{"id":7,"name":"alice","enable_safe_mode":true,"blacklisted_tags":"$remoteBlocked"}}"""
                }
                "\"op\":\"search\"" in opJson -> {
                    searchCalls.incrementAndGet()
                    """{"ok":[${postJson(11L, rating = "s")}]}"""
                }
                "\"op\":\"favorites\"" in opJson -> {
                    favoriteCalls.incrementAndGet()
                    """{"ok":{"posts":[${postJson(21L, rating = "s", favorited = true)}],"raw_count":1}}"""
                }
                "\"op\":\"popular\"" in opJson -> {
                    popularCalls.incrementAndGet()
                    """{"ok":[${postJson(31L, rating = "s")}]}"""
                }
                else -> """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        settings.setConfirmedFilters(Site.E621, "id:7", """{"id":7,"safe":true,"blocked":"","blockAuthors":false}""")
        session.switchAccount(Credentials("alice", "key", "7"))
        withTimeout(2_000) { session.preferences.state.first { it.isCachedFilter } }
        val subRepo = ArtistSubscriptionRepository(
            FakeSubscriptionStore(listOf(ArtistSubscription(Site.E621, "artist_a", 1L, 5L))),
            Site.E621,
        ).also { it.load() }

        val browse = FeedViewModel(session, settings, page = GalleryPage.BROWSE, coroutineScope = scope)
        val search = FeedViewModel(session, settings, page = GalleryPage.SEARCH, coroutineScope = scope)
        search.submit("fox")
        val favorites = FavoritesViewModel(session, settings, coroutineScope = scope)
        val popular = PopularViewModel(session, coroutineScope = scope)
        popular.load(PopularPeriod())
        val subscriptions = SubscriptionsViewModel(session, settings, subRepo, autoLoad = true, coroutineScope = scope)
        withTimeout(2_000) {
            browse.state.first { it.posts.isNotEmpty() }
            search.state.first { it.posts.isNotEmpty() }
            favorites.state.first { it.posts.isNotEmpty() }
            popular.state.first { it.posts.isNotEmpty() }
            subscriptions.state.first { it.posts.isNotEmpty() }
        }
        val beforeSearch = searchCalls.get()
        val beforeFavorites = favoriteCalls.get()
        val beforePopular = popularCalls.get()

        // Confirm full preferences with the SAME effective safe mode (readiness false -> true).
        failSettings = false
        session.preferences.refresh()
        withTimeout(2_000) { session.preferences.state.first { it.ready } }
        // Change local blacklist only.
        remoteBlocked = "tag_11"
        session.preferences.refresh()
        withTimeout(2_000) { session.preferences.state.first { it.value.blocked == "tag_11" } }
        kotlinx.coroutines.delay(50)

        assertEquals(beforeSearch, searchCalls.get())
        assertEquals(beforeFavorites, favoriteCalls.get())
        assertEquals(beforePopular, popularCalls.get())
    }

    @Test
    fun relaxingSafeModeRetainsEligiblePostsAndExposesRetryOnFailure() = runBlocking {
        val failRefresh = java.util.concurrent.atomic.AtomicBoolean(false)
        val searchCalls = AtomicInteger()
        val favCalls = AtomicInteger()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                "\"op\":\"search\"" in opJson -> {
                    searchCalls.incrementAndGet()
                    if (failRefresh.get()) """{"err":{"code":"network"}}"""
                    else """{"ok":[${postJson(11L, rating = "s")}]}"""
                }
                "\"op\":\"favorites\"" in opJson -> {
                    favCalls.incrementAndGet()
                    if (failRefresh.get()) """{"err":{"code":"network"}}"""
                    else """{"ok":{"posts":[${postJson(21L, rating = "s", favorited = true)}],"raw_count":1}}"""
                }
                else -> """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        session.safeOnly.value = true
        session.switchAccount(Credentials("alice", "key"))
        session.preferences.restoreGuest(SitePreferences(1, "alice", safe = false, blocked = ""))
        val subRepo = ArtistSubscriptionRepository(
            FakeSubscriptionStore(listOf(ArtistSubscription(Site.E621, "artist_a", 1L, 5L))),
            Site.E621,
        ).also { it.load() }

        val browse = FeedViewModel(session, settings, page = GalleryPage.BROWSE, coroutineScope = scope)
        val favorites = FavoritesViewModel(session, settings, coroutineScope = scope)
        val subscriptions = SubscriptionsViewModel(session, settings, subRepo, autoLoad = true, coroutineScope = scope)
        withTimeout(2_000) {
            browse.state.first { it.posts.isNotEmpty() }
            favorites.state.first { it.posts.isNotEmpty() }
            subscriptions.state.first { it.posts.isNotEmpty() }
        }
        val baseSearch = searchCalls.get()
        val baseFav = favCalls.get()

        failRefresh.set(true)
        session.safeOnly.value = false
        val failedBrowse = withTimeout(2_000) { browse.state.first { it.error != null } }
        val failedFav = withTimeout(2_000) { favorites.state.first { it.error != null } }
        val failedSub = withTimeout(2_000) { subscriptions.state.first { it.error != null } }

        assertEquals(listOf(11L), failedBrowse.posts.map { it.id })
        assertTrue(failedBrowse.refreshFailed)
        assertEquals(listOf(21L), failedFav.posts.map { it.id })
        assertTrue(failedFav.refreshFailed)
        assertEquals(listOf(11L), failedSub.posts.map { it.id })
        assertTrue(failedSub.refreshFailed)
        assertEquals(baseSearch + 2, searchCalls.get())
        assertEquals(baseFav + 1, favCalls.get())

        failRefresh.set(false)
        browse.refresh()
        favorites.refresh()
        subscriptions.retry()
        withTimeout(2_000) {
            browse.state.first { !it.loading && it.error == null }
            favorites.state.first { !it.loading && it.error == null }
            subscriptions.state.first { !it.loading && it.error == null }
        }
        assertFalse(browse.state.value.refreshFailed)
        assertFalse(favorites.state.value.refreshFailed)
        assertTrue(favorites.state.value.refreshed)
        assertFalse(subscriptions.state.value.refreshFailed)
    }

    @Test
    fun destinationBoundariesKeepEmptySearchSignedOutFavoritesAndLazyPopularIdle() = runBlocking {
        val requests = AtomicInteger()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                requests.incrementAndGet()
                return """{"ok":[]}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val search = FeedViewModel(session, settings, page = GalleryPage.SEARCH, coroutineScope = scope)
        val favorites = FavoritesViewModel(session, settings, coroutineScope = scope)
        val popular = PopularViewModel(session, coroutineScope = scope)

        session.safeOnly.value = true
        session.safeOnly.value = false
        search.refresh()
        favorites.refresh()
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(pageSize = 64)) }
        withTimeout(2_000) { settings.settings.first { it.galleryDisplay.pageSize == 64 } }
        kotlinx.coroutines.delay(50)

        assertEquals(0, requests.get())
        assertTrue(search.state.value.posts.isEmpty())
        assertTrue(favorites.state.value.posts.isEmpty())
        assertTrue(popular.state.value.needsLoad)
    }

    @Test
    fun refreshFilteringHideRevealAndReturnPreserveHistoryProgressAndSubscriptionReads() = runBlocking {
        var now = 1_000L
        val historyStore = object : BrowsingHistoryStore {
            val entries = mutableListOf<BrowsingHistoryEntry>()
            override suspend fun loadAll(site: String, forRestore: Boolean) = entries.toList()
            override suspend fun record(site: String, entry: BrowsingHistoryEntry, limit: Int) {
                entries.removeAll { it.postId == entry.postId }
                entries.add(0, entry)
            }
            override suspend fun delete(site: String, postId: Long) { entries.removeAll { it.postId == postId } }
            override suspend fun clear(site: String) { entries.clear() }
            override suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntry>) {
                entries.clear()
                entries.addAll(items)
            }
        }
        val progressStore = object : ReadingProgressStore {
            val items = mutableListOf<ReadingProgressEntity>()
            override suspend fun loadAll(site: String) = items.toList()
            override suspend fun insert(item: ReadingProgressEntity) {
                items.removeAll { it.poolId == item.poolId }
                items.add(item)
            }
            override suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) {
                this.items.clear()
                this.items.addAll(items)
            }
        }
        val historyRepo = BrowsingHistoryRepository(historyStore, Site.E621) { now }
        val progressRepo = ReadingProgressRepository(progressStore, Site.E621) { now }
        historyRepo.record(testPost(10L))
        progressRepo.save(poolId = 42L, lastPostId = 10L, lastPageIndex = 1, totalPosts = 10, completed = { false })

        val subStore = FakeSubscriptionStore(
            listOf(
                ArtistSubscription(Site.E621, "artist_a", createdAt = 1L, lastSeenPostId = 10L),
                ArtistSubscription(Site.E621, "artist_uninit", createdAt = 2L, lastSeenPostId = null),
            ),
        )
        val subRepo = ArtistSubscriptionRepository(subStore, Site.E621) { now }.also { it.load() }
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                "\"op\":\"search\"" in opJson ->
                    """{"ok":[${postJson(40L, rating = "s")},${postJson(41L, rating = "e")}]}"""
                else -> """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })

        // Advance fake clock before any background refresh, filter change, hide/reveal, or return.
        now = 9_999L
        val vm = SubscriptionsViewModel(session, settings, subRepo, autoLoad = false, initialActive = false, coroutineScope = scope)
        vm.setActive(true)
        vm.ensureLoaded()
        withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }

        // First activation seeds only the uninitialized baseline.
        withTimeout(2_000) { subRepo.subscriptions.first { rows -> rows.any { it.artistTag == "artist_uninit" && it.lastSeenPostId == 41L } } }
        val seeded = subRepo.readSnapshot().associateBy { it.artistTag }
        assertEquals(10L, seeded.getValue("artist_a").lastSeenPostId)
        assertEquals(41L, seeded.getValue("artist_uninit").lastSeenPostId)
        assertTrue(seeded.values.all { it.readPostIds.isEmpty() })
        session.safeOnly.value = true
        withTimeout(2_000) { vm.state.first { it.posts.map { p -> p.id } == listOf(40L) } }
        vm.setActive(false)
        session.safeOnly.value = false
        vm.setActive(true)
        withTimeout(2_000) { vm.state.first { it.posts.map { p -> p.id } == listOf(41L, 40L) } }

        assertEquals(1_000L, historyRepo.load().single().viewedAt)
        assertEquals(1_000L, progressRepo.load(42L)!!.updatedAt)
        assertEquals(seeded, subRepo.readSnapshot().associateBy { it.artistTag })

        vm.selectArtist("artist_a")
        withTimeout(2_000) { vm.state.first { it.selectedArtist == "artist_a" && it.hasLoaded && !it.loading } }
        assertEquals(seeded, subRepo.readSnapshot().associateBy { it.artistTag })
        val presented = setOf(40L, 41L)
        assertEquals(presented, vm.unreadState().newPostIds)
        vm.presented("artist_a", vm.state.value.posts)
        vm.onLeave()
        withTimeout(2_000) { subRepo.subscriptions.first { rows -> rows.any { it.artistTag == "artist_a" && it.readPostIds == presented } } }
        val read = seeded.getValue("artist_a").copy(readPostIds = presented)
        assertEquals(seeded + ("artist_a" to read), subRepo.readSnapshot().associateBy { it.artistTag })
        assertTrue(vm.unreadState().newPostIds.isEmpty())
        assertEquals(1_000L, historyRepo.load().single().viewedAt)
        assertEquals(1_000L, progressRepo.load(42L)!!.updatedAt)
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
    fun subscriptionsViewModelLoadsOverlaysFavoritesMarksPostsReadAndRefreshesOnPageSizeChange() = runBlocking {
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

            val before = repo.readSnapshot().single()
            assertEquals(0L, before.lastSeenPostId)
            assertTrue(before.readPostIds.isEmpty())
            val read = before.copy(readPostIds = setOf(40L))
            vm.markAllRead()
            withTimeout(2_000) { repo.subscriptions.first { it.single() == read } }
            assertEquals(read, repo.readSnapshot().single())
            assertTrue(vm.unreadState().newPostIds.isEmpty())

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
    fun restoredArtistSurvivesPolicyReadinessBeforeMembershipLoads() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val backing = FakeSubscriptionStore(listOf(ArtistSubscription(Site.E621, "artist_a", 1L, 10L)))
        val store = object : ArtistSubscriptionStore by backing {
            override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> {
                started.complete(Unit)
                release.await()
                return backing.loadAll(site)
            }
        }
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                if ("\"op\":\"search\"" in opJson) """{"ok":[${postJson(40L)}]}""" else """{"ok":{}}"""
            override fun cancel(requestId: Long) = Unit
        })
        session.preferences.clear()
        val repo = ArtistSubscriptionRepository(store, Site.E621)
        val vm = SubscriptionsViewModel(session, settings, repo, autoLoad = true, coroutineScope = scope, initialSelectedArtist = "artist_a")
        withTimeout(2_000) { started.await() }
        session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = ""))
        assertEquals("artist_a", vm.state.value.selectedArtist)
        release.complete(Unit)
        val loaded = withTimeout(2_000) { vm.state.first { it.hasLoaded && !it.loading && it.posts.isNotEmpty() } }
        assertEquals("artist_a", loaded.selectedArtist)
        assertEquals(listOf(40L), loaded.posts.map { it.id })
        assertTrue(repo.readSnapshot().single().readPostIds.isEmpty())
    }

    @Test
    fun deletedArtistCannotTurnAnExistingDetailIntoTheAllArtistsFeed() = runBlocking {
        val calls = AtomicInteger()
        val (session, settings) = newSession(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if ("\"op\":\"search\"" in opJson) {
                    calls.incrementAndGet()
                    return """{"ok":[${postJson(40)},${postJson(41)}]}"""
                }
                return """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        })
        val store = FakeSubscriptionStore(listOf(
            ArtistSubscription(Site.E621, "artist_a", 1L, 0L),
            ArtistSubscription(Site.E621, "artist_b", 2L, 0L),
        ))
        val repo = ArtistSubscriptionRepository(store, Site.E621).also { it.load() }
        val vm = SubscriptionsViewModel(session, settings, repo, autoLoad = true, coroutineScope = scope)
        withTimeout(2_000) { vm.state.first { it.hasLoaded && it.posts.size == 2 } }
        vm.selectArtist("artist_a")
        withTimeout(2_000) { vm.state.first { it.selectedArtist == "artist_a" && it.hasLoaded && !it.loading } }
        val origin = checkNotNull(vm.scopeFor(40))
        assertEquals(41L, vm.neighbors(40, origin).first?.id)
        repo.unsubscribe("artist_a")
        withTimeout(2_000) { vm.state.first { calls.get() >= 3 && it.selectedArtist == null && it.hasLoaded && !it.loading && it.posts.size == 2 } }
        assertEquals(null to null, vm.neighbors(40, origin))
        assertEquals(41L, vm.neighbors(40, vm.scopeFor(40)).first?.id)
        session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = "tag_41"))
        assertEquals(null to null, vm.neighbors(40, vm.scopeFor(40)))
    }

    @Test
    fun switchingUnderSearchDropsTheLatePageAndRepeatsOnlySubmittedCriteria() = runBlocking {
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
            assertEquals("cat", vm.state.value.query)
            release.complete(Unit)
            withTimeout(2_000) { returned.await() }
            assertTrue(vm.state.value.posts.isEmpty())
            assertEquals(null, session.postCache.get(99))
            assertTrue(searches.isEmpty())
            allowBob.complete(Unit)
            val result = withTimeout(2_000) { vm.state.first { it.posts.isNotEmpty() } }
            assertEquals(listOf(23L), result.posts.map { it.id })
            assertEquals("cat", result.query)
            assertEquals(filters, result.filters)
            assertTrue(searches.single().contains("cat type:png"))
            assertEquals(listOf("recent_b"), settings.recentSearches(Site.E621, "bob"))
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
            assertEquals(emptyList<String>(), withTimeout(2_000) { vm.savedSearches.first { it != null } })

            settings.setSavedSearches(Site.E621, session.credentials.get().accountScope(), listOf("restored_tag"))
            session.refreshAfterBackup(
                restoredCredentials = Credentials("alice", "key"),
                restoredSavedSearches = listOf("restored_tag"),
            )

            val updated = withTimeout(2_000) { vm.savedSearches.first { !it.isNullOrEmpty() } }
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
