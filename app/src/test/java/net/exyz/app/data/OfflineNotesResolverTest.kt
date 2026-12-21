package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class OfflineNotesResolverTest {
    private val note = Note(1, 20, 10, 20, 30, 40, true, "Stored translation", "translator")

    @Test
    fun liveSuccessKeepsStoredOfflineNotesFreshForDownloadedPosts() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 100L })
        val resolver = OfflineNotesResolver(repository, Site.E621, shouldPersist = { true })
        val post = post(20, Site.E621)
        val live = listOf(Note(2, 20, 80, 20, 40, 40, true, "Live translation"))

        val loaded = resolver.loadLive(post) { live }

        assertEquals(live, loaded)
        assertEquals(
            OfflineNotesRecord(
                "e621",
                20,
                listOf(Note(2, 20, 80, 20, 20, 40, true, "Live translation")),
                100L,
            ),
            repository.load(20),
        )

        val notDownloaded = OfflineNotesResolver(repository, Site.E621, shouldPersist = { false })
        val newer = listOf(Note(3, 20, 10, 10, 20, 20, true, "Not persisted"))
        assertEquals(newer, notDownloaded.loadLive(post) { newer })
        assertEquals("Live translation", repository.load(20)?.notes?.single()?.body)
    }

    @Test
    fun liveFailureFallsBackToStoredOfflineNotesNormalizedToPostDimensions() = runBlocking {
        val store = FakeOfflineNotesStore()
        store.save(OfflineNotesRecord("e621", 20, listOf(note.copy(x = 80, y = 70, width = 40, height = 50)), 50L))
        val repository = OfflineNotesRepository(store, Site.E621)
        val resolver = OfflineNotesResolver(repository, Site.E621)
        val post = post(20, Site.E621)

        val loaded = NotesCache().getWithFallback(
            post,
            load = { resolver.loadLive(post) { throw IOException("offline") } },
            fallback = { resolver.loadOffline(post) },
        )

        assertEquals(listOf(note.copy(x = 80, y = 70, width = 20, height = 30)), loaded)
    }

    @Test
    fun liveFailurePropagatesWhenNoOfflineNotesExist() {
        val resolver = OfflineNotesResolver(OfflineNotesRepository(FakeOfflineNotesStore(), Site.E621), Site.E621)
        val post = post(20, Site.E621)

        assertThrows(IOException::class.java) {
            runBlocking {
                NotesCache().getWithFallback(
                    post,
                    load = { resolver.loadLive(post) { throw IOException("offline") } },
                    fallback = { resolver.loadOffline(post) },
                )
            }
        }
    }

    @Test
    fun cancellationIsNeverSwallowedOrReplacedByOfflineFallback() {
        val store = FakeOfflineNotesStore()
        runBlocking { store.save(OfflineNotesRecord("e621", 20, listOf(note), 50L)) }
        val resolver = OfflineNotesResolver(OfflineNotesRepository(store, Site.E621), Site.E621)

        assertThrows(CancellationException::class.java) {
            runBlocking {
                resolver.loadLive(post(20, Site.E621)) { throw CancellationException("session changed") }
            }
        }
    }

    @Test
    fun offlineFallbackNeverCrossesSitesBetweenE621AndBlep() = runBlocking {
        val store = FakeOfflineNotesStore()
        store.save(OfflineNotesRecord("e621", 20, listOf(note), 50L))
        val e621 = OfflineNotesResolver(OfflineNotesRepository(store, Site.E621), Site.E621)
        val blep = OfflineNotesResolver(OfflineNotesRepository(store, Site.BLEP), Site.BLEP)

        assertEquals(listOf(note), e621.loadOffline(post(20, Site.E621)))
        assertNull(blep.loadOffline(post(20, Site.BLEP)))
        assertThrows(IOException::class.java) {
            runBlocking {
                val post = post(20, Site.BLEP)
                NotesCache().getWithFallback(
                    post,
                    load = { blep.loadLive(post) { throw IOException("offline") } },
                    fallback = { blep.loadOffline(post) },
                )
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking { e621.loadLive(post(20, Site.BLEP)) { throw IOException("offline") } }
        }
        assertNull(e621.loadOffline(post(20, Site.BLEP)))

        val blepLive = listOf(Note(9, 20, 5, 5, 10, 10, true, "Blep live"))
        assertEquals(blepLive, blep.loadLive(post(20, Site.BLEP)) { blepLive })
        assertEquals("Stored translation", store.rows["e621" to 20L]?.notes?.single()?.body)
        assertEquals(blepLive, store.rows["blep" to 20L]?.notes)
    }

    @Test
    fun notesCacheCachesLiveNotesButNotOfflineFallback() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621)
        val resolver = OfflineNotesResolver(repository, Site.E621)
        store.save(OfflineNotesRecord("e621", 20, listOf(note), 50L))
        val cache = NotesCache()
        val post = post(20, Site.E621)
        var liveCalls = 0

        val fallback = cache.getWithFallback(
            post,
            load = {
                liveCalls++
                throw IOException("offline")
            },
            fallback = { resolver.loadOffline(post) },
        )
        assertEquals(listOf(note), fallback)
        assertEquals(1, liveCalls)

        val fresh = listOf(Note(4, 20, 5, 5, 20, 20, true, "Fresh live"))
        val live = cache.getWithFallback(
            post,
            load = {
                liveCalls++
                fresh
            },
            fallback = { resolver.loadOffline(post) },
        )
        assertEquals(fresh, live)
        assertEquals(2, liveCalls)
        assertEquals(live, cache.get(post) { error("Cache should serve live success") })
    }

    @Test
    fun livePersistenceRespectsSuspendOptOutPolicyAndUpdatesExistingRows() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val post = post(20, Site.E621)
        var saveNotes = false
        val resolver = OfflineNotesResolver(repository, Site.E621) {
            saveNotes || repository.load(it.id) != null
        }
        val live = listOf(Note(2, 20, 80, 20, 40, 40, true, "Live translation"))

        resolver.loadLive(post) { live }
        assertNull(repository.load(20))

        saveNotes = true
        resolver.loadLive(post) { live }
        assertNotNull(repository.load(20))

        saveNotes = false
        val newer = listOf(Note(3, 20, 10, 10, 20, 20, true, "Newer translation"))
        resolver.loadLive(post) { newer }
        assertEquals(newer, repository.load(20)?.notes)
    }

    @Test
    fun notesCacheDoesNotFallbackOnCancellationAndPropagatesWhenFallbackMissing() {
        val cache = NotesCache()
        val post = post(20, Site.E621)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                cache.getWithFallback(
                    post,
                    load = { throw CancellationException("cancelled") },
                    fallback = { listOf(note) },
                )
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking {
                cache.getWithFallback(
                    post,
                    load = { throw IOException("offline") },
                    fallback = { null },
                )
            }
        }
    }

    private fun post(id: Long, site: Site, width: Int = 100, height: Int = 100) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://static.example.org/$id.jpg",
        video = "",
        ext = "jpg",
        width = width,
        height = height,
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
