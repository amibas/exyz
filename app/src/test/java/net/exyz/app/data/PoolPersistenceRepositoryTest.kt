package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolPersistenceRepositoryTest {
    @Test
    fun bookmarksAreSiteIsolatedAndRefreshPreservesCreatedAt() = runBlocking {
        val store = FakePoolBookmarkStore()
        val e621 = PoolBookmarkRepository(store, Site.E621)
        val blep = PoolBookmarkRepository(store, Site.BLEP)
        e621.replaceSnapshot(listOf(PoolBookmark(Site.E621, 7, "old", "d", "series", 2, null, 10, 10)))
        blep.replaceSnapshot(listOf(PoolBookmark(Site.BLEP, 7, "other", "d", "series", 3, null, 11, 11)))

        val refreshed = e621.refresh(PoolBookmark(Site.E621, 7, "new", "updated", "series", 4, "cover", 99, 20))

        assertEquals(10L, refreshed?.createdAt)
        assertEquals("new", e621.load().single().name)
        assertEquals(11L, blep.load().single().createdAt)
        assertTrue(e621.isBookmarked(7))
        assertEquals(setOf(7L), e621.bookmarkedIds.first())
    }

    @Test
    fun onlineRefreshUpdatesSavedMetadataWithoutAddingOrReorderingBookmarks() = runBlocking {
        var now = 10L
        val store = FakePoolBookmarkStore()
        val repository = PoolBookmarkRepository(store, Site.E621, now = { now })
        val first = PoolSummary(4, "draft", "first description", "series", true, 2, listOf(10, 11))
        val second = first.copy(id = 5, name = "newer")
        assertTrue(repository.toggle(first, null, null))
        now = 20
        assertTrue(repository.toggle(second, null, null))
        now = 30
        val updated = first.copy(name = "new name", description = "new description", category = "collection", postCount = 3)
        repository.refresh(updated, "https://example.test/cover.jpg", "true:blocked")

        val reloaded = PoolBookmarkRepository(store, Site.E621).load()
        assertEquals(listOf(5L, 4L), reloaded.map { it.poolId })
        assertEquals(
            PoolBookmark(Site.E621, 4, "new name", "new description", "collection", 3,
                "https://example.test/cover.jpg", 10, 30, "true:blocked"),
            reloaded.last(),
        )

        assertFalse(repository.toggle(first, null, null))
        assertNull(repository.refresh(updated, "https://example.test/cover.jpg", "true:blocked"))
        assertNull(repository.refresh(updated.copy(id = 999), null, null))
        assertEquals(listOf(5L), repository.load().map { it.poolId })
    }

    @Test
    fun snapshotWriteMergeAndReplaceAreSiteScoped() = runBlocking {
        val store = FakePoolBookmarkStore()
        val repository = PoolBookmarkRepository(store, Site.E621)
        repository.replaceSnapshot(listOf(PoolBookmark(Site.E621, 1, "one", "", "", 1, null, 1, 1)))
        repository.mergeSnapshot(listOf(PoolBookmark(Site.E621, 2, "two", "", "", 2, null, 2, 2)))
        assertEquals(listOf(2L, 1L), repository.readSnapshot().map { it.poolId })
        repository.replaceSnapshot(emptyList())
        assertTrue(repository.readSnapshot().isEmpty())
    }

    @Test
    fun progressSurvivesPoolUnbookmarkAndSnapshotRoundTrip() = runBlocking {
        val bookmarkStore = FakePoolBookmarkStore()
        val progressStore = FakeReadingProgressStore()
        val bookmarks = PoolBookmarkRepository(bookmarkStore, Site.E621)
        val progress = ReadingProgressRepository(progressStore, Site.E621)
        val pool = PoolSummary(4, "pool", "", "", true, 3, listOf(8, 9, 10))
        bookmarks.toggle(pool, null, null)
        val saved = progress.save(ReadingProgress(Site.E621, 4, 9, 1, 3, false, 10))
        bookmarks.toggle(pool, null, null)

        assertFalse(bookmarks.isBookmarked(4))
        assertEquals(saved, progress.load(4))
        progress.replaceSnapshot(listOf(saved.copy(lastPageIndex = 2, updatedAt = 20)))
        assertEquals(2, progress.readSnapshot().single().lastPageIndex)
        assertEquals(2, progress.observe(4).first()?.lastPageIndex)
    }

    @Test
    fun coldResumeAwaitsLastDurableSettlementIncludingBackwardReading() = runBlocking {
        val store = FakeReadingProgressStore()
        val reader = ReadingProgressRepository(store, Site.E621)
        reader.save(42, 65, 64, 100, { false })
        reader.save(42, 12, 11, 100, { false })
        val cold = ReadingProgressRepository(store, Site.E621)
        assertEquals(12L, cold.observe(42).first()?.lastPostId)
        assertEquals(11, cold.load(42)?.lastPageIndex)
    }
    @Test
    fun supersededJumpWaitingForStorageCannotOverwriteTheLastCommit() = runBlocking {
        val store = FakeReadingProgressStore()
        ReadingProgressRepository(store, Site.E621).save(42, 12, 11, 100, { false })
        val loading = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val delayed = object : ReadingProgressStore by store {
            override suspend fun loadAll(site: String): List<ReadingProgressEntity> {
                loading.complete(Unit)
                released.await()
                return store.loadAll(site)
            }
        }
        val repository = ReadingProgressRepository(delayed, Site.E621)
        var active = true
        val pending = async { repository.save(42, 65, 64, 100, { false }) { active } }
        loading.await()
        active = false
        released.complete(Unit)
        assertNull(pending.await())
        assertEquals(12L, ReadingProgressRepository(store, Site.E621).load(42)?.lastPostId)
    }
    @Test
    fun laterPageBecomingReadableWhileWaitingForStorageKeepsProgressUnfinished() = runBlocking {
        val store = FakeReadingProgressStore()
        val loading = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val repository = ReadingProgressRepository(object : ReadingProgressStore by store {
            override suspend fun loadAll(site: String): List<ReadingProgressEntity> {
                loading.complete(Unit)
                released.await()
                return store.loadAll(site)
            }
        }, Site.E621)
        var laterHidden = true
        val pending = async { repository.save(42, 65, 64, 100, { laterHidden }) }
        loading.await()
        laterHidden = false
        released.complete(Unit)
        pending.await()
        val saved = ReadingProgressRepository(store, Site.E621).load(42)
        assertEquals(65L, saved?.lastPostId)
        assertEquals(false, saved?.completed)
    }

    @Test
    fun progressWithSamePoolIdIsIsolatedBySite() = runBlocking {
        val store = FakeReadingProgressStore()
        val e621 = ReadingProgressRepository(store, Site.E621)
        val blep = ReadingProgressRepository(store, Site.BLEP)

        e621.save(ReadingProgress(Site.E621, 8, 101, 0, 2, false, 10))
        blep.save(ReadingProgress(Site.BLEP, 8, 202, 1, 2, false, 20))

        assertEquals(101L, e621.load(8)?.lastPostId)
        assertEquals(202L, blep.load(8)?.lastPostId)
    }

    @Test
    fun mergeKeepsNewestDuplicateAndNeverTouchesAnotherSite() = runBlocking {
        val store = FakePoolBookmarkStore()
        val e621 = PoolBookmarkRepository(store, Site.E621)
        val blep = PoolBookmarkRepository(store, Site.BLEP)
        val baseline = PoolBookmark(Site.E621, 48, "original", "", "series", 3, null, 10, 10)
        val other = baseline.copy(site = Site.BLEP, name = "Blep")
        e621.replaceSnapshot(listOf(baseline))
        blep.replaceSnapshot(listOf(other))
        val latest = baseline.copy(name = "new", updatedAt = 30, createdAt = 30)
        e621.mergeSnapshot(listOf(latest, baseline.copy(name = "old", updatedAt = 20)))
        assertEquals(latest.copy(createdAt = 10), e621.readSnapshot().single())
        assertEquals(other, blep.readSnapshot().single())
        e621.replaceSnapshot(emptyList())
        assertEquals(other, blep.readSnapshot().single())
    }

    @Test
    fun staleCoverRefreshCannotReplaceBookmarkAddedDuringTheRequest() = runBlocking {
        val repository = PoolBookmarkRepository(FakePoolBookmarkStore(), Site.E621, now = { 10 })
        val pool = PoolSummary(48, "original", "", "series", true, 3, listOf(1, 2, 3))
        repository.toggle(pool, "first-cover", "true:")
        val existing = repository.bookmarks.value.single()
        repository.toggle(pool, null, null)
        repository.toggle(pool.copy(name = "new"), "new-cover", "true:")
        assertNull(repository.refresh(pool, "stale-cover", "true:", expected = existing))
        val newer = repository.bookmarks.value.single()
        repository.refresh(pool.copy(name = "online"), null, null, updateCover = false, expected = newer)
        assertEquals("online", repository.bookmarks.value.single().name)
        assertEquals("new-cover", repository.bookmarks.value.single().coverUrl)
    }

    @Test
    fun progressSaveAndMergeKeepTheLatestAndReplaceOnlyAffectsItsSite() = runBlocking {
        val store = FakeReadingProgressStore()
        val e621 = ReadingProgressRepository(store, Site.E621)
        val blep = ReadingProgressRepository(store, Site.BLEP)
        val baseline = ReadingProgress(Site.E621, 48, 1, 0, 3, false, 10)
        val latest = baseline.copy(lastPostId = 3, lastPageIndex = 2, completed = true, updatedAt = 30)
        val other = baseline.copy(site = Site.BLEP)
        blep.replaceSnapshot(listOf(other))
        e621.save(latest)
        assertEquals(latest, e621.save(baseline))
        val resumed = baseline.copy(updatedAt = 40)
        e621.mergeSnapshot(listOf(resumed, latest))
        assertEquals(resumed, e621.readSnapshot().single())
        assertEquals(other, blep.readSnapshot().single())
        e621.replaceSnapshot(emptyList())
        assertEquals(other, blep.readSnapshot().single())
    }

    private class FakePoolBookmarkStore : PoolBookmarkStore {
        private val rows = linkedMapOf<Pair<String, Long>, PoolBookmarkEntity>()
        override suspend fun loadAll(site: String) = rows.values.filter { it.site == site }
        override suspend fun insert(item: PoolBookmarkEntity) { rows[item.site to item.poolId] = item }
        override suspend fun delete(site: String, poolId: Long) { rows.remove(site to poolId) }
        override suspend fun replaceAll(site: String, items: List<PoolBookmarkEntity>) {
            rows.keys.filter { it.first == site }.toList().forEach(rows::remove)
            items.forEach { rows[it.site to it.poolId] = it }
        }
    }

    private class FakeReadingProgressStore : ReadingProgressStore {
        private val rows = linkedMapOf<Pair<String, Long>, ReadingProgressEntity>()
        override suspend fun loadAll(site: String) = rows.values.filter { it.site == site }
        override suspend fun insert(item: ReadingProgressEntity) { rows[item.site to item.poolId] = item }
        override suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) {
            rows.keys.filter { it.first == site }.toList().forEach(rows::remove)
            items.forEach { rows[it.site to it.poolId] = it }
        }
    }
}
