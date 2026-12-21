package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.ui.PageTarget
import net.exyz.app.ui.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeBrowsingHistoryStore(
    initial: List<BrowsingHistoryEntry> = emptyList(),
) : BrowsingHistoryStore {
    val rows = linkedMapOf<Pair<String, Long>, BrowsingHistoryEntry>()

    init {
        initial.forEach { rows[it.site.id to it.postId] = it }
    }

    private fun order() = compareByDescending<BrowsingHistoryEntry> { it.viewedAt }
        .thenByDescending { it.postId }

    override suspend fun loadAll(site: String): List<BrowsingHistoryEntry> =
        rows.values.filter { it.site.id == site }.sortedWith(order())

    override suspend fun record(site: String, entry: BrowsingHistoryEntry, limit: Int) {
        require(entry.site.id == site)
        require(limit > 0)
        rows[site to entry.postId] = entry
        val keep = rows.values.filter { it.site.id == site }.sortedWith(order())
            .take(limit).mapTo(HashSet()) { it.postId }
        rows.keys.removeAll { (keySite, postId) -> keySite == site && postId !in keep }
    }

    override suspend fun delete(site: String, postId: Long) {
        rows.remove(site to postId)
    }

    override suspend fun clear(site: String) {
        rows.keys.removeAll { it.first == site }
    }

    override suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntry>) {
        require(items.all { it.site.id == site })
        clear(site)
        items.forEach { rows[site to it.postId] = it }
    }
}

class BrowsingHistoryRepositoryTest {
    private fun post(
        id: Long,
        site: Site = Site.E621,
        score: Int = 0,
        favorited: Boolean = false,
        rating: String = "s",
        tags: List<String> = emptyList(),
    ) = Post(
        id = id,
        preview = "preview-$id",
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = score,
        favorites = 0,
        rating = rating,
        artists = listOf("artist$id"),
        tags = tags,
        description = "",
        favorited = favorited,
        site = site,
    )

    @Test
    fun recordUpsertsDeduplicatesAndMovesViewedPostToTop() = runBlocking {
        var now = 100L
        val store = FakeBrowsingHistoryStore()
        val repository = BrowsingHistoryRepository(store, Site.E621, now = { now })

        repository.record(post(1, favorited = true))
        now = 200L
        repository.record(post(2))
        now = 300L
        repository.record(post(1, score = 9, favorited = true))

        val entries = repository.history.value
        assertEquals(listOf(1L, 2L), entries.map { it.postId })
        assertEquals(listOf(300L, 200L), entries.map { it.viewedAt })
        assertEquals(9, entries.first().post.score)
        assertFalse(entries.first().post.favorited)
        assertEquals(Site.E621, entries.first().site)
        assertEquals(2, store.rows.size)
        assertFalse(store.rows.getValue("e621" to 1L).post.favorited)
    }

    @Test
    fun recordPrunesBeyondFiveHundredNewestEntriesPerSite() = runBlocking {
        var now = 0L
        val store = FakeBrowsingHistoryStore()
        val repository = BrowsingHistoryRepository(store, Site.E621, now = { ++now })

        for (id in 1L..505L) repository.record(post(id))

        val entries = repository.history.value
        assertEquals(500, entries.size)
        assertEquals(505L, entries.first().postId)
        assertEquals(6L, entries.last().postId)
        assertEquals(500, store.rows.size)
        assertFalse(store.rows.containsKey("e621" to 1L))
    }

    @Test
    fun recordBeforeLoadPreservesPersistedRowsAndLoadsHistory() = runBlocking {
        val persisted = BrowsingHistoryEntry(Site.E621, post(1), 10L)
        val other = BrowsingHistoryEntry(Site.BLEP, post(1, site = Site.BLEP), 99L)
        val store = FakeBrowsingHistoryStore(listOf(persisted, other))
        val repository = BrowsingHistoryRepository(store, Site.E621, now = { 20L })

        repository.record(post(2))

        assertEquals(listOf(2L, 1L), repository.history.value.map { it.postId })
        val loaded = BrowsingHistoryRepository(store, Site.E621).load()
        assertEquals(listOf(2L, 1L), loaded.map { it.postId })
        assertEquals(listOf(1L), store.rows.values.filter { it.site == Site.BLEP }.map { it.postId })
    }

    @Test
    fun removeAndClearOnlyAffectActiveSite() = runBlocking {
        val store = FakeBrowsingHistoryStore()
        val e621 = BrowsingHistoryRepository(store, Site.E621, now = { 10L })
        val blep = BrowsingHistoryRepository(store, Site.BLEP, now = { 20L })
        e621.record(post(1))
        e621.record(post(2))
        blep.record(post(1, site = Site.BLEP))

        e621.remove(1L)
        assertEquals(listOf(2L), e621.history.value.map { it.postId })
        assertEquals(listOf(1L), blep.history.value.map { it.postId })

        e621.clear()
        assertTrue(e621.history.value.isEmpty())
        assertEquals(listOf(1L), blep.load().map { it.postId })
    }

    @Test
    fun snapshotReadMergeAndReplaceAreSiteScopedAndBounded() = runBlocking {
        val store = FakeBrowsingHistoryStore()
        val repository = BrowsingHistoryRepository(store, Site.E621)
        val blep = BrowsingHistoryRepository(store, Site.BLEP)

        repository.replaceSnapshot(
            listOf(
                BrowsingHistoryEntry(Site.E621, post(1, score = 1), 10L),
                BrowsingHistoryEntry(Site.E621, post(2), 20L),
                BrowsingHistoryEntry(Site.E621, post(1, score = 2), 30L),
            ),
        )
        assertEquals(listOf(1L, 2L), repository.readSnapshot().map { it.postId })
        assertEquals(30L, repository.readSnapshot().first().viewedAt)
        assertEquals(2, repository.readSnapshot().first().post.score)

        repository.mergeSnapshot(
            listOf(
                BrowsingHistoryEntry(Site.E621, post(1, score = 99), 20L),
                BrowsingHistoryEntry(Site.E621, post(3), 40L),
            ),
        )
        val merged = repository.readSnapshot()
        assertEquals(listOf(3L, 1L, 2L), merged.map { it.postId })
        assertEquals(30L, merged[1].viewedAt)
        assertEquals(2, merged[1].post.score)
        assertTrue(blep.readSnapshot().isEmpty())

        val many = (1L..505L).map { BrowsingHistoryEntry(Site.E621, post(it), it) }
        repository.replaceSnapshot(many)
        val bounded = repository.readSnapshot()
        assertEquals(500, bounded.size)
        assertEquals(505L, bounded.first().postId)
        assertEquals(6L, bounded.last().postId)

        repository.mergeSnapshot((1L..600L).map { BrowsingHistoryEntry(Site.E621, post(it), it + 1000) })
        assertEquals(500, repository.readSnapshot().size)
        assertEquals(600L, repository.readSnapshot().first().postId)
    }

    @Test
    fun snapshotsRejectEntriesFromAnotherSite() = runBlocking {
        val repository = BrowsingHistoryRepository(FakeBrowsingHistoryStore(), Site.E621)
        for (action in listOf<suspend () -> Unit>(
            { repository.replaceSnapshot(listOf(BrowsingHistoryEntry(Site.BLEP, post(1, site = Site.BLEP), 1L))) },
            { repository.mergeSnapshot(listOf(BrowsingHistoryEntry(Site.BLEP, post(1, site = Site.BLEP), 1L))) },
            { repository.record(post(1, site = Site.BLEP)) },
        )) {
            val failed = runCatching { action() }.isFailure
            assertTrue(failed)
        }
        assertTrue(repository.history.value.isEmpty())
    }

    @Test
    fun enabledPostDetailOpensRecordAndOtherViewersAreExcluded() = runBlocking {
        var enabled = false
        val store = FakeBrowsingHistoryStore()
        val repository = BrowsingHistoryRepository(store, Site.E621, now = { 10L })
        val recorder = BrowsingHistoryRecorder(repository, Site.E621) { enabled }

        suspend fun open(target: PageTarget, post: Post) {
            target.visibleDetailPost(post)?.let { recorder.postOpened(it) }
        }

        open(PageTarget(Destination.Browse, about = false, postId = 1), post(1))
        assertTrue(repository.readSnapshot().isEmpty())

        enabled = true
        open(PageTarget(Destination.Pools, about = false, postId = null, poolId = 99), post(4))
        open(PageTarget(Destination.Pools, about = false, postId = null, poolId = 99), post(5))
        open(PageTarget(Destination.Downloads, about = false, postId = null), post(6))
        open(PageTarget(Destination.Browse, about = false, postId = 3), post(3, site = Site.BLEP))
        assertTrue(repository.readSnapshot().isEmpty())

        open(PageTarget(Destination.Browse, about = false, postId = 2), post(2))
        assertEquals(listOf(2L), repository.readSnapshot().map { it.postId })
    }
}
