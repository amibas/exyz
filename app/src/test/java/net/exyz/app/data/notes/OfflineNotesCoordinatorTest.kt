package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OfflineNotesCoordinatorTest {
    private val activeNote = Note(
        id = 1,
        postId = 20,
        x = 10,
        y = 20,
        width = 30,
        height = 40,
        isActive = true,
        body = "translation",
        creatorName = "translator",
    )
    private val outOfBounds = activeNote.copy(id = 2, x = 90, y = 70, width = 30, height = 30)
    private val inactive = activeNote.copy(id = 3, isActive = false)

    @Test
    fun automaticDownloadFetchesAndStoresNormalizedNotes() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 50L })
        val cache = NotesCache()
        val post = post(20, width = 100, height = 100, hasNotes = true)
        val loaded = mutableListOf<Post>()
        val coordinator = coordinator(
            repository = repository,
            cache = cache,
            loadNotes = { target ->
                loaded += target
                listOf(activeNote, outOfBounds, inactive)
            },
        )

        val job = coordinator.scheduleDownload(listOf(post))
        assertNotNull(job)
        job!!.join()

        assertEquals(listOf(20L), loaded.map { it.id })
        val stored = repository.load(20)
        assertNotNull(stored)
        assertEquals(
            listOf(
                activeNote,
                activeNote.copy(id = 2, x = 90, y = 70, width = 10, height = 30),
            ),
            stored?.notes,
        )
        assertEquals(stored?.notes, cache.get(post) { error("Cached notes should be reused") })
    }

    @Test
    fun automaticDownloadSkipsVideosPostsWithoutNotesAndDisabledSetting() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val loaded = mutableListOf<Long>()
        var saveNotes = true
        val coordinator = coordinator(
            repository = repository,
            loadNotes = { target ->
                loaded += target.id
                listOf(activeNote.copy(postId = target.id))
            },
            saveNotesEnabled = { saveNotes },
        )
        val supported = post(20, width = 100, height = 100, hasNotes = true)
        val video = post(21, width = 100, height = 100, hasNotes = true, video = "https://static.example.org/21.webm")
        val noNotes = post(22, width = 100, height = 100, hasNotes = false)

        assertNull(coordinator.scheduleDownload(listOf(video, noNotes)))
        assertTrue(loaded.isEmpty())

        saveNotes = false
        coordinator.scheduleDownload(listOf(supported))?.join()
        assertTrue(loaded.isEmpty())
        assertNull(repository.load(20))

        saveNotes = true
        coordinator.scheduleDownload(listOf(video, noNotes, supported))!!.join()
        assertEquals(listOf(20L), loaded)
        assertNotNull(repository.load(20))
        assertNull(repository.load(21))
        assertNull(repository.load(22))
    }

    @Test
    fun poolNoteFetchIsSerializedAndIsolatedBySite() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        var active = 0
        var maxActive = 0
        val loaded = mutableListOf<Long>()
        val coordinator = coordinator(
            repository = repository,
            loadNotes = { target ->
                active++
                maxActive = maxOf(maxActive, active)
                loaded += target.id
                delay(5)
                active--
                listOf(activeNote.copy(postId = target.id))
            },
        )
        val posts = listOf(
            post(20, width = 100, height = 100, hasNotes = true),
            post(21, width = 100, height = 100, hasNotes = true),
            post(22, width = 100, height = 100, hasNotes = true),
            post(99, width = 100, height = 100, hasNotes = true, site = Site.BLEP),
        )

        coordinator.scheduleDownload(posts)!!.join()

        assertEquals(1, maxActive)
        assertEquals(listOf(20L, 21L, 22L), loaded)
        assertEquals(listOf(20L, 21L, 22L), listOf(20L, 21L, 22L).mapNotNull { repository.load(it)?.postId })
        assertNull(repository.load(99))
    }

    @Test
    fun manualRefreshBackfillsLegacyMetadataAndFetchesNotes() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val legacy = record(30, state = DownloadState.DONE).copy(
            width = null,
            height = null,
            hasNotes = null,
        )
        val records = mutableListOf(legacy)
        val metadataCalls = mutableListOf<Long>()
        val notesPosts = mutableListOf<Post>()
        val metadata = post(30, width = 400, height = 300, hasNotes = true)
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadPostMetadata = { id ->
                metadataCalls += id
                metadata
            },
            loadNotes = { target ->
                notesPosts += target
                listOf(activeNote.copy(postId = target.id))
            },
            updateRecordMetadata = { id, metadata ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(
                        width = metadata.width,
                        height = metadata.height,
                        hasNotes = metadata.hasNotes,
                    )
                    true
                }
            },
        )

        val result = coordinator.refreshSingle(30)

        assertEquals(OfflineNotesRefreshResult(updated = 1), result)
        assertEquals(listOf(30L), metadataCalls)
        val backfilled = records.single()
        assertEquals(400, backfilled.width)
        assertEquals(300, backfilled.height)
        assertEquals(true, backfilled.hasNotes)
        assertEquals(400, notesPosts.single().width)
        assertEquals(300, notesPosts.single().height)
        assertEquals(listOf(activeNote.copy(postId = 30)), repository.load(30)?.notes)
    }

    @Test
    fun manualPoolRefreshBackfillsLegacyItemsAndSkipsNoNoteAndIncompleteItems() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val legacy = record(40, state = DownloadState.DONE, position = 0).copy(
            width = null,
            height = null,
            hasNotes = null,
        )
        val known = record(41, state = DownloadState.DONE, position = 1).copy(
            width = 500,
            height = 500,
            hasNotes = true,
        )
        val noNotes = record(42, state = DownloadState.DONE, position = 2).copy(
            width = 500,
            height = 500,
            hasNotes = false,
        )
        val failed = record(43, state = DownloadState.FAILED, position = 3)
        val otherPool = record(44, state = DownloadState.DONE).withSelections(
            standalone = false, memberships = listOf(PoolMembership(49, "Other", 0, 1)),
        )
        val records = mutableListOf(legacy, known, noNotes, failed, otherPool)
        val metadataCalls = mutableListOf<Long>()
        val notesPosts = mutableListOf<Long>()
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadPostMetadata = { id ->
                metadataCalls += id
                post(id, width = if (id == 42L) 500 else 400, height = if (id == 42L) 500 else 300, hasNotes = id != 42L)
            },
            loadNotes = { target ->
                notesPosts += target.id
                listOf(activeNote.copy(postId = target.id))
            },
            updateRecordMetadata = { id, metadata ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(
                        width = metadata.width,
                        height = metadata.height,
                        hasNotes = metadata.hasNotes,
                    )
                    true
                }
            },
        )

        val result = coordinator.refreshPool(48)

        assertEquals(OfflineNotesRefreshResult(updated = 2, skipped = 1), result)
        assertEquals(listOf(40L, 42L), metadataCalls)
        assertEquals(listOf(40L, 41L), notesPosts)
        assertEquals(400, records[0].width)
        assertEquals(300, records[0].height)
        assertEquals(true, records[0].hasNotes)
        assertEquals(500, records[1].width)
        assertEquals(emptyList<Note>(), repository.load(42)?.notes)
        assertNull(repository.load(43))
        assertNull(repository.load(44))
    }

    @Test
    fun refreshingASecondPoolKeepsSharedNotesWhenThatPoolIsRemovedDuringFetch() = runBlocking {
        val repository = OfflineNotesRepository(FakeOfflineNotesStore(), Site.E621, now = { 10L })
        val shared = record(20, DownloadState.DONE)
        val both = shared.withSelections(false, shared.memberships + PoolMembership(49, "Other", 1, 2))
        val records = mutableListOf(both, both.copy(site = Site.BLEP.id), record(21, DownloadState.DONE))
        val loaded = mutableListOf<Long>()
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadNotes = { post ->
                loaded += post.id
                records[0] = shared
                listOf(activeNote)
            },
        )

        assertEquals(OfflineNotesRefreshResult(updated = 1), coordinator.refreshPool(49))
        assertEquals(listOf(20L), loaded)
        assertEquals(listOf(activeNote), repository.load(20)?.notes)
    }

    @Test
    fun manualRefreshPreservesExistingNotesWhenFetchFailsAndSkipsDeletedRecord() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        repository.save(50, listOf(activeNote.copy(postId = 50)))
        val record = record(50, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = true)
        val records = mutableListOf(record)
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadNotes = { throw IOException("notes unavailable") },
        )

        val failed = coordinator.refreshSingle(50)

        assertEquals(OfflineNotesRefreshResult(failed = 1), failed)
        assertEquals(listOf(activeNote.copy(postId = 50)), repository.load(50)?.notes)

        val deleted = coordinator(
            repository = repository,
            records = { emptyList() },
            loadNotes = { error("No request for a deleted record") },
        )
        assertEquals(OfflineNotesRefreshResult(skipped = 1), deleted.refreshSingle(51))
    }

    @Test
    fun manualRefreshSkipsSavingWhenRecordIsDeletedDuringNoteFetch() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val record = record(60, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = true)
        val records = mutableListOf(record)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadNotes = {
                started.complete(Unit)
                release.await()
                listOf(activeNote.copy(postId = 60))
            },
        )
        val job = launch {
            coordinator.refreshSingle(60)
        }
        started.await()
        records.clear()
        release.complete(Unit)
        job.join()

        assertNull(repository.load(60))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun manualRefreshRechecksMetadataForPostsSavedWithoutNotes() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val record = record(70, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = false)
        val records = mutableListOf(record)
        val cache = NotesCache()
        val metadataCalls = mutableListOf<Long>()
        val coordinator = coordinator(
            repository = repository,
            cache = cache,
            records = { records },
            loadPostMetadata = { id ->
                metadataCalls += id
                post(id, width = 400, height = 300, hasNotes = true)
            },
            loadNotes = { target -> listOf(activeNote.copy(postId = target.id)) },
            updateRecordMetadata = { id, metadata ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(
                        width = metadata.width,
                        height = metadata.height,
                        hasNotes = metadata.hasNotes,
                    )
                    true
                }
            },
        )

        val result = coordinator.refreshSingle(70)

        assertEquals(OfflineNotesRefreshResult(updated = 1), result)
        assertEquals(listOf(70L), metadataCalls)
        assertEquals(400, records.single().width)
        assertEquals(300, records.single().height)
        assertEquals(true, records.single().hasNotes)
        assertEquals(listOf(activeNote.copy(postId = 70)), repository.load(70)?.notes)
        val refreshedPost = post(70, width = 400, height = 300, hasNotes = true)
        assertEquals(listOf(activeNote.copy(postId = 70)), cache.get(refreshedPost) { error("Should be cached") })
    }

    @Test
    fun manualRefreshClearsStaleCacheWhenMetadataDropsNotesSupport() = runBlocking {
        val store = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(store, Site.E621, now = { 10L })
        val record = record(71, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = false)
        val records = mutableListOf(record)
        val cache = NotesCache()
        val stalePost = post(71, width = 400, height = 300, hasNotes = true)
        cache.put(stalePost, listOf(activeNote.copy(postId = 71)))
        var loadNotesCalled = false
        val coordinator = coordinator(
            repository = repository,
            cache = cache,
            records = { records },
            loadPostMetadata = { id -> post(id, width = 400, height = 300, hasNotes = false) },
            loadNotes = {
                loadNotesCalled = true
                error("Posts without Notes must not request Notes")
            },
            updateRecordMetadata = { id, metadata ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(
                        width = metadata.width,
                        height = metadata.height,
                        hasNotes = metadata.hasNotes,
                    )
                    true
                }
            },
        )

        val result = coordinator.refreshSingle(71)

        assertEquals(OfflineNotesRefreshResult(skipped = 1), result)
        assertTrue(!loadNotesCalled)
        assertEquals(false, records.single().hasNotes)
        assertEquals(emptyList<Note>(), repository.load(71)?.notes)
        var cacheLoadCalled = false
        val fresh = listOf(activeNote.copy(postId = 71, body = "fresh"))
        assertEquals(fresh, cache.get(stalePost) {
            cacheLoadCalled = true
            fresh
        })
        assertTrue(cacheLoadCalled)
    }

    private fun CoroutineScope.coordinator(
        repository: OfflineNotesRepository,
        loadNotes: suspend (Post) -> List<Note>,
        cache: NotesCache? = null,
        records: () -> List<DownloadRecord> = {
            listOf(
                record(20, state = DownloadState.DONE),
                record(21, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = true),
                record(22, state = DownloadState.DONE).copy(width = 100, height = 100, hasNotes = true),
            )
        },
        loadPostMetadata: suspend (Long) -> Post? = { null },
        updateRecordMetadata: suspend (Long, PostNoteMetadata) -> Boolean = { _, _ -> true },
        saveNotesEnabled: suspend () -> Boolean = { true },
    ) = OfflineNotesCoordinator(
        site = Site.E621,
        repository = repository,
        scope = this,
        loadNotes = loadNotes,
        loadPostMetadata = loadPostMetadata,
        records = records,
        updateRecordMetadata = updateRecordMetadata,
        saveNotesEnabled = saveNotesEnabled,
        cache = cache,
    )

    private fun post(
        id: Long,
        width: Int = 100,
        height: Int = 100,
        hasNotes: Boolean = true,
        video: String = "",
        site: Site = Site.E621,
    ) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://static.example.org/$id.jpg",
        video = video,
        ext = "jpg",
        width = width,
        height = height,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = listOf("Artist"),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = site,
        hasNotes = hasNotes,
    )

    private fun record(
        postId: Long,
        state: DownloadState,
        position: Int = 0,
    ) = DownloadRecord(
        site = Site.E621.id,
        postId = postId,
        filename = "00${position + 1}_e621_${postId}_artist.jpg",
        mime = "image/jpeg",
        sourceUrl = "https://static.example.org/$postId.jpg",
        artists = listOf("Artist"),
        ext = "jpg",
        state = state,
        relativePath = "pools/e621_48_Forest_Walk/00${position + 1}_e621_${postId}_artist.jpg",
        createdAt = postId,
        updatedAt = postId,
        poolId = 48L,
        poolName = "Forest Walk",
        poolPosition = position,
        width = 100,
        height = 100,
        hasNotes = true,
    )
}
