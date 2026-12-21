package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineNotesRepositoryTest {
    private val first = Note(
        id = 1,
        postId = 20,
        x = 10,
        y = 20,
        width = 30,
        height = 40,
        isActive = true,
        body = "こんにちは \"quoted\"\nline",
        creatorName = "translator",
    )
    private val second = Note(
        id = 2,
        postId = 20,
        x = 5,
        y = 60,
        width = 12,
        height = 8,
        isActive = false,
        body = "inactive",
        creatorName = null,
    )

    @Test
    fun notesSerializeAndRoundTripAllFields() {
        val encoded = encodeOfflineNotes(listOf(first, second))

        assertEquals(listOf(first, second), decodeOfflineNotes(encoded))
        assertEquals(emptyList<Note>(), decodeOfflineNotes(encodeOfflineNotes(emptyList())))
        assertEquals(emptyList<Note>(), decodeOfflineNotes("not-json"))
        assertEquals(emptyList<Note>(), decodeOfflineNotes(""))
    }

    @Test
    fun repositoryDistinguishesAbsentFromCachedEmptyAndSupportsDelete() = runBlocking {
        val store = FakeOfflineNotesStore()
        var now = 100L
        val repository = OfflineNotesRepository(store, Site.E621, now = { now })

        assertNull(repository.load(20))

        val saved = repository.save(20, listOf(first))
        assertEquals(OfflineNotesRecord("e621", 20, listOf(first), 100), saved)
        assertEquals(saved, repository.load(20))

        now = 200
        val empty = repository.save(20, emptyList())
        assertEquals(OfflineNotesRecord("e621", 20, emptyList(), 200), empty)
        assertTrue(repository.load(20) != null)
        assertEquals(emptyList<Note>(), repository.load(20)?.notes)

        repository.delete(20)
        assertNull(repository.load(20))
    }

    @Test
    fun savingForPostStoresNormalizedNotes() = runBlocking {
        val repository = OfflineNotesRepository(FakeOfflineNotesStore(), Site.E621, now = { 10 })
        val post = post(Site.E621, 20)
        val outOfBounds = first.copy(id = 2, x = 90, y = 70, width = 30, height = 30)
        val inactive = first.copy(id = 3, isActive = false)
        val high = first.copy(id = 1, x = 40, y = 50)

        val record = repository.save(post, listOf(outOfBounds, inactive, high))

        assertEquals(
            listOf(
                first.copy(id = 1, x = 40, y = 50, height = 30),
                first.copy(id = 2, x = 90, y = 70, width = 10, height = 10),
            ),
            record.notes,
        )
    }

    @Test
    fun notesAreIsolatedBySiteForEveryOperation() = runBlocking {
        val store = FakeOfflineNotesStore()
        val e621 = OfflineNotesRepository(store, Site.E621, now = { 10 })
        val blep = OfflineNotesRepository(store, Site.BLEP, now = { 10 })
        e621.save(7, listOf(first))
        blep.save(7, listOf(second))
        e621.save(8, listOf(first.copy(id = 9, postId = 8)))

        assertEquals(listOf(first), e621.load(7)?.notes)
        assertEquals(listOf(second), blep.load(7)?.notes)
        assertNull(blep.load(8))
        assertEquals(setOf(7L, 8L), e621.loadMany(listOf(7, 8, 9)).keys)
        assertEquals(setOf(7L), blep.loadMany(listOf(7, 8, 9)).keys)

        e621.delete(7)
        assertNull(e621.load(7))
        assertEquals(listOf(second), blep.load(7)?.notes)

        e621.deleteMany(listOf(8))
        assertNull(e621.load(8))
        assertEquals(listOf(second), blep.load(7)?.notes)

        blep.clear()
        assertNull(blep.load(7))
        assertTrue(e621.loadMany(listOf(7, 8)).isEmpty())
    }

    @Test
    fun updatedAtNeverMovesBackwardForTheSamePost() = runBlocking {
        val store = FakeOfflineNotesStore()
        var now = 100L
        val repository = OfflineNotesRepository(store, Site.E621, now = { now })

        assertEquals(100L, repository.save(7, listOf(first)).updatedAt)
        now = 40
        assertEquals(100L, repository.save(7, listOf(second)).updatedAt)
        now = 250
        assertEquals(250L, repository.save(7, emptyList()).updatedAt)
        assertEquals(250L, repository.load(7)?.updatedAt)
    }

    private fun post(site: Site, id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://static.example.org/$id.jpg",
        video = "",
        ext = "jpg",
        width = 100,
        height = 80,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = site,
        hasNotes = true,
    )

    private class FakeOfflineNotesStore : OfflineNotesStore {
        private val rows = linkedMapOf<Pair<String, Long>, OfflineNotesRecord>()

        override suspend fun load(site: String, postId: Long): OfflineNotesRecord? = rows[site to postId]

        override suspend fun loadBatch(site: String, postIds: List<Long>): List<OfflineNotesRecord> =
            postIds.distinct().mapNotNull { rows[site to it] }

        override suspend fun save(record: OfflineNotesRecord) {
            rows[record.site to record.postId] = record
        }

        override suspend fun delete(site: String, postId: Long) {
            rows.remove(site to postId)
        }

        override suspend fun deleteBatch(site: String, postIds: List<Long>) {
            postIds.distinct().forEach { rows.remove(site to it) }
        }

        override suspend fun clear(site: String) {
            rows.keys.filter { it.first == site }.forEach(rows::remove)
        }
    }
}
