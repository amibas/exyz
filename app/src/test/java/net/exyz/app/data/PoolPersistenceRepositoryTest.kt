package net.exyz.app.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolPersistenceRepositoryTest {
    @Test
    fun bookmarksAreSiteIsolatedAndRefreshPreservesCreatedAt() = runBlocking {
        val store = FakePoolBookmarkStore()
        val e621 = PoolBookmarkRepository(store, Site.E621)
        val blep = PoolBookmarkRepository(store, Site.BLEP)
        e621.bookmark(PoolBookmark(Site.E621, 7, "old", "d", "series", 2, null, 10, 10))
        blep.bookmark(PoolBookmark(Site.BLEP, 7, "other", "d", "series", 3, null, 11, 11))

        val refreshed = e621.refresh(PoolBookmark(Site.E621, 7, "new", "updated", "series", 4, "cover", 99, 20))

        assertEquals(10L, refreshed?.createdAt)
        assertEquals("new", e621.load().single().name)
        assertEquals(11L, blep.load().single().createdAt)
        assertTrue(e621.isBookmarked(7))
        assertEquals(setOf(7L), e621.bookmarkedIds.first())
    }

    @Test
    fun snapshotWriteMergeAndReplaceAreSiteScoped() = runBlocking {
        val store = FakePoolBookmarkStore()
        val repository = PoolBookmarkRepository(store, Site.E621)
        repository.writeSnapshot(listOf(PoolBookmark(Site.E621, 1, "one", "", "", 1, null, 1, 1)))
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
        bookmarks.bookmark(PoolBookmark(Site.E621, 4, "pool", "", "", 3, null, 1, 1))
        val saved = progress.save(ReadingProgress(Site.E621, 4, 9, 1, 3, false, 10))
        bookmarks.unbookmark(4)

        assertFalse(bookmarks.isBookmarked(4))
        assertEquals(saved, progress.load(4))
        progress.writeSnapshot(listOf(saved.copy(lastPageIndex = 2, updatedAt = 20)))
        assertEquals(2, progress.readSnapshot().single().lastPageIndex)
        assertEquals(2, progress.observe(4).first()?.lastPageIndex)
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

    private class FakePoolBookmarkStore : PoolBookmarkStore {
        private val rows = linkedMapOf<Pair<String, Long>, PoolBookmarkEntity>()
        override suspend fun loadAll(site: String) = rows.values.filter { it.site == site }
        override suspend fun find(site: String, poolId: Long) = rows[site to poolId]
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
        override suspend fun find(site: String, poolId: Long) = rows[site to poolId]
        override suspend fun insert(item: ReadingProgressEntity) { rows[item.site to item.poolId] = item }
        override suspend fun delete(site: String, poolId: Long) { rows.remove(site to poolId) }
        override suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) {
            rows.keys.filter { it.first == site }.toList().forEach(rows::remove)
            items.forEach { rows[it.site to it.poolId] = it }
        }
    }
}
