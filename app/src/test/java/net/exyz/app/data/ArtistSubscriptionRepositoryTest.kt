package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistSubscriptionRepositoryTest {
    private class FakeStore(initial: List<ArtistSubscriptionEntity> = emptyList()) : ArtistSubscriptionStore {
        val rows = linkedMapOf<Pair<String, String>, ArtistSubscriptionEntity>()

        init {
            initial.forEach { rows[it.site to it.artistTag] = it }
        }

        override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> =
            rows.values.filter { it.site == site }
                .sortedWith(compareByDescending<ArtistSubscriptionEntity> { it.createdAt }.thenBy { it.artistTag })

        override suspend fun insert(item: ArtistSubscriptionEntity) {
            rows.putIfAbsent(item.site to item.artistTag, item)
        }

        override suspend fun updateLastSeen(site: String, artistTag: String, postId: Long) {
            val key = site to artistTag
            val existing = rows[key] ?: return
            if (existing.lastSeenPostId == null || existing.lastSeenPostId < postId) {
                rows[key] = existing.copy(lastSeenPostId = postId)
            }
        }

        override suspend fun delete(site: String, artistTag: String) {
            rows.remove(site to artistTag)
        }

        override suspend fun mergeAll(site: String, items: List<ArtistSubscriptionEntity>) {
            require(items.all { it.site == site })
            items.forEach { rows[site to it.artistTag] = it }
        }

        override suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) {
            require(items.all { it.site == site })
            rows.keys.removeAll { it.first == site }
            mergeAll(site, items)
        }
    }

    @Test
    fun snapshotRestoreNormalizesTagsPreservesWatermarksAndLeavesTheOtherSiteAlone() = runBlocking {
        val store = FakeStore(listOf(
            ArtistSubscriptionEntity("e621", "shared_artist", 15, 71),
            ArtistSubscriptionEntity("e621", "local_only", 30),
            ArtistSubscriptionEntity("blep", "shared_artist", 99, 32),
        ))
        val repository = ArtistSubscriptionRepository(store, Site.E621)
        val otherSite = ArtistSubscriptionRepository(store, Site.BLEP)
        repository.mergeSnapshot(listOf(
            ArtistSubscription(Site.E621, "Shared Artist", 10, 70),
            ArtistSubscription(Site.E621, "shared_artist", 20, 99),
            ArtistSubscription(Site.E621, "new_artist", 2, 15),
        ))
        val merged = listOf(
            ArtistSubscription(Site.E621, "local_only", 30),
            ArtistSubscription(Site.E621, "shared_artist", 10, 99),
            ArtistSubscription(Site.E621, "new_artist", 2, 15),
        )
        assertEquals(merged, repository.subscriptions.value)
        assertEquals(merged, ArtistSubscriptionRepository(store, Site.E621).readSnapshot())

        repository.replaceSnapshot(listOf(ArtistSubscription(Site.E621, " SHARED ARTIST ", 40, 22)))
        assertEquals(setOf("shared_artist"), repository.subscribedArtistTags.value)
        assertEquals(listOf(ArtistSubscription(Site.E621, "shared_artist", 40, 22)),
            ArtistSubscriptionRepository(store, Site.E621).readSnapshot())
        assertEquals(listOf(ArtistSubscription(Site.BLEP, "shared_artist", 99, 32)), otherSite.readSnapshot())
    }

    @Test
    fun subscribesWithNormalizedTagAndIsIdempotent() = runBlocking {
        var tick = 100L
        val store = FakeStore()
        val repository = ArtistSubscriptionRepository(store, Site.E621, now = { tick++ })

        assertTrue(repository.subscribe("  Some   Artist "))
        val first = repository.subscriptions.value.single()
        assertEquals(Site.E621, first.site)
        assertEquals("some_artist", first.artistTag)
        assertEquals(100L, first.createdAt)
        assertEquals(setOf("some_artist"), repository.subscribedArtistTags.value)

        assertTrue(repository.subscribe("some_artist"))
        assertEquals(1, repository.subscriptions.value.size)
        assertEquals(100L, repository.subscriptions.value.single().createdAt)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun rejectsBlankInvalidAndPlaceholderTags() = runBlocking {
        val store = FakeStore()
        val repository = ArtistSubscriptionRepository(store, Site.E621)

        for (raw in listOf("", "   ", "unknown_artist", "Anonymous_Artist", "rating:s", "-excluded", "~alt", "wild*card")) {
            assertFalse("expected rejection for '$raw'", repository.subscribe(raw))
        }
        assertTrue(store.rows.isEmpty())
        assertTrue(repository.subscriptions.value.isEmpty())
        assertTrue(repository.subscribedArtistTags.value.isEmpty())
    }

    @Test
    fun unsubscribeIsIdempotentAndRemovesPersistedRow() = runBlocking {
        var tick = 10L
        val store = FakeStore()
        val repository = ArtistSubscriptionRepository(store, Site.E621, now = { tick++ })
        assertTrue(repository.subscribe("artist_one"))
        assertTrue(repository.subscribe("artist_two"))

        assertFalse(repository.unsubscribe("unknown_artist"))
        assertTrue(repository.unsubscribe("artist_one"))
        assertTrue(repository.unsubscribe("ARTIST_ONE"))
        assertEquals(listOf("artist_two"), repository.subscriptions.value.map { it.artistTag })
        assertEquals(setOf("artist_two"), repository.subscribedArtistTags.value)
        assertEquals(setOf("e621" to "artist_two"), store.rows.keys)
    }

    @Test
    fun toggleFlipsMembershipAndPersists() = runBlocking {
        var tick = 1L
        val store = FakeStore()
        val repository = ArtistSubscriptionRepository(store, Site.BLEP, now = { tick++ })

        assertTrue(repository.toggle("Some Artist"))
        assertEquals("some_artist", repository.subscriptions.value.single().artistTag)
        assertEquals(1, store.rows.size)

        assertFalse(repository.toggle("some_artist"))
        assertTrue(repository.subscriptions.value.isEmpty())
        assertTrue(store.rows.isEmpty())

        assertFalse(repository.toggle("unknown_artist"))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun toggleAndSubscribeBeforeLoadUsePersistedRows() = runBlocking {
        val store = FakeStore(
            listOf(ArtistSubscriptionEntity("e621", "persisted_artist", 100L)),
        )
        val repository = ArtistSubscriptionRepository(store, Site.E621, now = { 200L })

        assertTrue(repository.subscribe("persisted_artist"))
        assertEquals(listOf("persisted_artist"), repository.subscriptions.value.map { it.artistTag })
        assertEquals(100L, repository.subscriptions.value.single().createdAt)
        assertEquals(setOf("e621" to "persisted_artist"), store.rows.keys)

        assertTrue(repository.subscribe("new_artist"))
        assertEquals(listOf("new_artist", "persisted_artist"), repository.subscriptions.value.map { it.artistTag })
        assertEquals(setOf("persisted_artist", "new_artist"), repository.subscribedArtistTags.value)

        val toggleStore = FakeStore(
            listOf(ArtistSubscriptionEntity("e621", "already_subscribed", 50L)),
        )
        val toggling = ArtistSubscriptionRepository(toggleStore, Site.E621, now = { 300L })
        assertFalse(toggling.toggle("already_subscribed"))
        assertTrue(toggling.subscriptions.value.isEmpty())
        assertTrue(toggleStore.rows.isEmpty())

        assertTrue(toggling.toggle("fresh_artist"))
        assertEquals(listOf("fresh_artist"), toggling.subscriptions.value.map { it.artistTag })
        assertEquals(setOf("e621" to "fresh_artist"), toggleStore.rows.keys)
    }

    @Test
    fun isolatesSubscriptionsStrictlyPerSite() = runBlocking {
        val store = FakeStore(
            listOf(
                ArtistSubscriptionEntity("e621", "shared_artist", 100),
                ArtistSubscriptionEntity("blep", "shared_artist", 200),
            ),
        )
        val e621 = ArtistSubscriptionRepository(store, Site.E621)
        val blep = ArtistSubscriptionRepository(store, Site.BLEP)

        assertEquals(100L, e621.load().single().createdAt)
        assertEquals(200L, blep.load().single().createdAt)
        assertEquals(Site.E621, e621.subscriptions.value.single().site)
        assertEquals(Site.BLEP, blep.subscriptions.value.single().site)

        assertTrue(e621.unsubscribe("shared_artist"))
        assertTrue(e621.subscriptions.value.isEmpty())
        assertEquals(listOf("shared_artist"), blep.subscriptions.value.map { it.artistTag })
        assertEquals(setOf("blep" to "shared_artist"), store.rows.keys)

        assertTrue(blep.subscribe("blep_only"))
        assertTrue(e621.subscribe("e621_only"))
        assertEquals(setOf("e621_only"), e621.subscribedArtistTags.value)
        assertEquals(setOf("shared_artist", "blep_only"), blep.subscribedArtistTags.value)
    }

    @Test
    fun loadOrdersNewestFirstThenArtistTagAndSurvivesRestart() = runBlocking {
        var tick = 1_000L
        val store = FakeStore()
        val first = ArtistSubscriptionRepository(store, Site.E621, now = { tick })
        assertTrue(first.subscribe("zeta"))
        tick = 2_000L
        assertTrue(first.subscribe("beta"))
        tick = 2_000L
        assertTrue(first.subscribe("alpha"))

        val restarted = ArtistSubscriptionRepository(store, Site.E621)
        val loaded = restarted.load()
        assertEquals(listOf("alpha", "beta", "zeta"), loaded.map { it.artistTag })
        assertEquals(listOf("alpha", "beta", "zeta"), restarted.subscriptions.value.map { it.artistTag })
        assertEquals(setOf("alpha", "beta", "zeta"), restarted.subscribedArtistTags.value)
    }

    @Test
    fun loadIgnoresRowsForOtherSitesAndIneligibleTags() = runBlocking {
        val store = FakeStore(
            listOf(
                ArtistSubscriptionEntity("e621", "artist_one", 10),
                ArtistSubscriptionEntity("blep", "artist_two", 20),
                ArtistSubscriptionEntity("e621", "unknown_artist", 30),
            ),
        )
        val repository = ArtistSubscriptionRepository(store, Site.E621)
        val loaded = repository.load()
        assertEquals(listOf("artist_one"), loaded.map { it.artistTag })
        assertEquals(setOf("artist_one"), repository.subscribedArtistTags.value)
    }

    @Test
    fun updateLastSeenAdvancesMonotonicallyAndSurvivesRestart() = runBlocking {
        val store = FakeStore()
        val repository = ArtistSubscriptionRepository(store, Site.E621, now = { 100L })
        assertTrue(repository.subscribe("artist_one"))
        assertEquals(null, repository.subscriptions.value.single().lastSeenPostId)

        repository.updateLastSeen(mapOf("Artist One" to 500L, "unsubscribed_artist" to 900L))
        assertEquals(500L, repository.subscriptions.value.single().lastSeenPostId)

        // Never regresses to an older post ID
        repository.updateLastSeen(mapOf("artist_one" to 300L))
        assertEquals(500L, repository.subscriptions.value.single().lastSeenPostId)

        // Advances to a newer post ID and persists across reload
        repository.updateLastSeen(mapOf("artist_one" to 620L))
        val restarted = ArtistSubscriptionRepository(store, Site.E621)
        assertEquals(620L, restarted.load().single().lastSeenPostId)
    }
}
