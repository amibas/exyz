package net.exyz.app.data

import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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
    fun repositoryDistinguishesAbsentFromCachedEmpty() = runBlocking {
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
    fun notesAreIsolatedBySite() = runBlocking {
        val store = FakeOfflineNotesStore()
        val e621 = OfflineNotesRepository(store, Site.E621, now = { 10 })
        val blep = OfflineNotesRepository(store, Site.BLEP, now = { 10 })
        e621.save(7, listOf(first))
        blep.save(7, listOf(second))
        e621.save(8, listOf(first.copy(id = 9, postId = 8)))

        assertEquals(listOf(first), e621.load(7)?.notes)
        assertEquals(listOf(second), blep.load(7)?.notes)
        assertNull(blep.load(8))
        assertEquals(listOf(first.copy(id = 9, postId = 8)), e621.load(8)?.notes)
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

    @Test
    fun concurrentSavesSerializePerSite() = runBlocking {
        val store = FakeOfflineNotesStore(loadDelayMillis = 5L)
        val repository = OfflineNotesRepository(store, Site.E621, now = { 100L })
        val saves = List(4) { index ->
            launch { repository.save(20, listOf(first.copy(id = index.toLong() + 1))) }
        }
        saves.joinAll()

        assertEquals(1, store.maxConcurrentLoads)
        assertEquals(100L, repository.load(20)?.updatedAt)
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

}
