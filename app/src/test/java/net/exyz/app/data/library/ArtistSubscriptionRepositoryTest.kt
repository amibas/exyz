package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistSubscriptionRepositoryTest {
    private class FakeStore(initial: List<ArtistSubscriptionEntity> = emptyList()) : ArtistSubscriptionStore {
        val rows = linkedMapOf<Pair<String, String>, ArtistSubscriptionEntity>()
        var failWrite = false

        init {
            initial.forEach { rows[it.site to it.artistTag] = it }
        }

        override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> =
            rows.values.filter { it.site == site }
                .sortedWith(compareByDescending<ArtistSubscriptionEntity> { it.createdAt }.thenBy { it.artistTag })

        override suspend fun insert(item: ArtistSubscriptionEntity) {
            rows.putIfAbsent(item.site to item.artistTag, item)
        }

        override suspend fun updateCoverage(site: String, change: SubscriptionReadChange): List<ArtistSubscriptionEntity> {
            val next = loadAll(site).map(change::applyTo)
            if (failWrite) throw java.io.IOException("controlled write failure")
            next.forEach { rows[site to it.artistTag] = it }
            return next
        }

        override suspend fun delete(site: String, artistTag: String) {
            rows.remove(site to artistTag)
        }

        override suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) {
            require(items.all { it.site == site })
            rows.keys.removeAll { it.first == site }
            items.forEach { rows[site to it.artistTag] = it }
        }
    }

    @Test
    fun readsSurviveReopenAndStaleWritersCannotAffectResubscriptionAtSameTime() = runBlocking {
        val store = FakeStore()
        val first = ArtistSubscriptionRepository(store, Site.E621) { 100L }
        val other = ArtistSubscriptionRepository(store, Site.BLEP) { 100L }
        first.subscribe("alpha")
        first.subscribe("beta")
        other.subscribe("alpha")
        first.updateLastSeen(mapOf("alpha" to 100L, "beta" to 100L))
        other.updateLastSeen(mapOf("alpha" to 100L))
        val old = first.readSnapshot()
        first.recordReads(old, mapOf("alpha" to setOf(101L, 103L), "beta" to setOf(103L)))
        val reopened = ArtistSubscriptionRepository(store, Site.E621).readSnapshot().associateBy { it.artistTag }
        assertEquals(100L, reopened.getValue("alpha").lastSeenPostId)
        assertEquals(setOf(101L, 103L), reopened.getValue("alpha").readPostIds)
        assertEquals(setOf(103L), reopened.getValue("beta").readPostIds)
        assertEquals(emptySet<Long>(), other.readSnapshot().single().readPostIds)
        other.recordReads(old, mapOf("alpha" to setOf(102L)))
        assertEquals(emptySet<Long>(), other.readSnapshot().single().readPostIds)
        first.unsubscribe("alpha")
        first.subscribe("alpha")
        first.recordReads(old, mapOf("alpha" to setOf(102L), "beta" to setOf(104L)), mapOf("alpha" to 999L))
        val resubscribed = first.readSnapshot().associateBy { it.artistTag }
        assertEquals(null, resubscribed.getValue("alpha").lastSeenPostId)
        assertEquals(emptySet<Long>(), resubscribed.getValue("alpha").readPostIds)
        assertEquals(setOf(103L, 104L), resubscribed.getValue("beta").readPostIds)
    }

    @Test
    fun delayedWriterCannotSeedOrMarkAResubscriptionWithTheSameClock() = runBlocking {
        val store = FakeStore()
        val writer = ArtistSubscriptionRepository(store, Site.E621) { 100L }
        val changer = ArtistSubscriptionRepository(store, Site.E621) { 100L }
        writer.subscribe("alpha")
        val old = writer.readSnapshot()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pending = async {
            release.await()
            writer.recordReads(old, mapOf("alpha" to setOf(103L)), mapOf("alpha" to 100L))
        }
        changer.unsubscribe("alpha")
        changer.subscribe("alpha")
        release.complete(Unit)
        pending.await()
        val fresh = changer.readSnapshot().single()
        assertEquals(null, fresh.lastSeenPostId)
        assertEquals(emptySet<Long>(), fresh.readPostIds)
        try {
            writer.replaceSnapshot(old, expected = old)
            org.junit.Assert.fail("resubscribing must conflict with an old restore")
        } catch (_: RestoreConflict) { }
        val current = writer.captureReadSubscriptions()
        writer.recordReads(current, mapOf("alpha" to setOf(104L)))
        assertEquals(setOf(104L), changer.readSnapshot().single().readPostIds)
    }

    @Test
    fun failedWriteDoesNotPublishAndCanBeRetried() = runBlocking {
        val store = FakeStore(listOf(ArtistSubscriptionEntity("e621", "alpha", 1L, 100L)))
        val repo = ArtistSubscriptionRepository(store, Site.E621)
        val before = repo.readSnapshot()
        store.failWrite = true
        try {
            repo.recordReads(before, mapOf("alpha" to setOf(101L, 103L)))
            org.junit.Assert.fail("write should fail")
        } catch (_: java.io.IOException) { }
        assertEquals(before, repo.subscriptions.value)
        assertEquals(before, repo.readSnapshot())
        store.failWrite = false
        repo.recordReads(before, mapOf("alpha" to setOf(101L, 103L)))
        assertEquals(setOf(101L, 103L), ArtistSubscriptionRepository(store, Site.E621).readSnapshot().single().readPostIds)
    }

    @Test
    fun queuedVisitSurvivesMergeButNotReplace() = runBlocking {
        val site = Site.E621
        val store = FakeStore()
        val writer = ArtistSubscriptionRepository(store, site)
        writer.subscribe("alpha")
        val before = writer.readSnapshot()
        val restore = ArtistSubscriptionRepository(store, site)
        restore.replaceSnapshot(before + ArtistSubscription(site, "beta", 1), expected = before, mode = RestoreMode.MERGE)
        writer.recordReads(before, mapOf("alpha" to setOf(103L)))
        val merged = restore.readSnapshot()
        assertEquals(setOf(103L), merged.single { it.artistTag == "alpha" }.readPostIds)
        restore.replaceSnapshot(listOf(ArtistSubscription(site, "alpha", 2)), expected = merged)
        writer.recordReads(merged, mapOf("alpha" to setOf(105L)))
        assertEquals(emptySet<Long>(), writer.readSnapshot().single().readPostIds)
    }

    @Test
    fun staleRepositoryRechecksDurableCoverageAndRestoreConflict() = runBlocking {
        val store = FakeStore(listOf(ArtistSubscriptionEntity("e621", "alpha", 1L, 100L)))
        val first = ArtistSubscriptionRepository(store, Site.E621)
        val second = ArtistSubscriptionRepository(store, Site.E621)
        val before = first.readSnapshot()
        val stale = second.readSnapshot()
        first.recordReads(before, mapOf("alpha" to setOf(101L)))
        second.recordReads(stale, mapOf("alpha" to setOf(103L)))
        assertEquals(setOf(101L, 103L), first.readSnapshot().single().readPostIds)
        try {
            first.replaceSnapshot(before, expected = before)
            org.junit.Assert.fail("stale restore must conflict")
        } catch (_: RestoreConflict) { }
        assertEquals(setOf(101L, 103L), first.readSnapshot().single().readPostIds)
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
        repository.replaceSnapshot(listOf(
            ArtistSubscription(Site.E621, "Shared Artist", 10, 70),
            ArtistSubscription(Site.E621, "shared_artist", 20, 99),
            ArtistSubscription(Site.E621, "new_artist", 2, 15),
        ))
        val restored = listOf(
            ArtistSubscription(Site.E621, "shared_artist", 10, 99),
            ArtistSubscription(Site.E621, "new_artist", 2, 15),
        )
        assertEquals(restored, repository.subscriptions.value)
        assertEquals(restored, ArtistSubscriptionRepository(store, Site.E621).readSnapshot())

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

        // An established baseline remains unchanged across refreshes and reload.
        repository.updateLastSeen(mapOf("artist_one" to 620L))
        val restarted = ArtistSubscriptionRepository(store, Site.E621)
        assertEquals(500L, restarted.load().single().lastSeenPostId)
    }
}
