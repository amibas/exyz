package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        val store = FakeNotesStore()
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
        val store = FakeNotesStore()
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
        assertNull(coordinator.scheduleDownload(listOf(supported)))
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
        val store = FakeNotesStore()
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
        assertEquals(setOf(20L, 21L, 22L), repository.loadMany(listOf(20, 21, 22, 99)).keys)
        assertNull(repository.load(99))
    }

    @Test
    fun manualRefreshBackfillsLegacyMetadataAndFetchesNotes() = runBlocking {
        val store = FakeNotesStore()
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
            updateRecordMetadata = { id, width, height, hasNotes ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(width = width, height = height, hasNotes = hasNotes)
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
        val store = FakeNotesStore()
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
        val otherPool = record(44, state = DownloadState.DONE, position = 0).copy(poolId = 49L)
        val records = mutableListOf(legacy, known, noNotes, failed, otherPool)
        val metadataCalls = mutableListOf<Long>()
        val notesPosts = mutableListOf<Long>()
        val coordinator = coordinator(
            repository = repository,
            records = { records },
            loadPostMetadata = { id ->
                metadataCalls += id
                post(id, width = 400, height = 300, hasNotes = true)
            },
            loadNotes = { target ->
                notesPosts += target.id
                listOf(activeNote.copy(postId = target.id))
            },
            updateRecordMetadata = { id, width, height, hasNotes ->
                val index = records.indexOfFirst { it.postId == id && it.site == Site.E621.id }
                if (index < 0) {
                    false
                } else {
                    records[index] = records[index].copy(width = width, height = height, hasNotes = hasNotes)
                    true
                }
            },
        )

        val result = coordinator.refreshPool(48)

        assertEquals(OfflineNotesRefreshResult(updated = 2, skipped = 1), result)
        assertEquals(listOf(40L), metadataCalls)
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
    fun manualRefreshPreservesExistingNotesWhenFetchFailsAndSkipsDeletedRecord() = runBlocking {
        val store = FakeNotesStore()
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
        val store = FakeNotesStore()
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
        val job = CoroutineScope(Dispatchers.Default).launch {
            coordinator.refreshSingle(60)
        }
        started.await()
        records.clear()
        release.complete(Unit)
        job.join()

        assertNull(repository.load(60))
        assertTrue(store.savedSitePostIds.isEmpty())
    }

    private fun coordinator(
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
        updateRecordMetadata: suspend (Long, Int, Int, Boolean) -> Boolean = { _, _, _, _ -> true },
        saveNotesEnabled: () -> Boolean = { true },
    ) = OfflineNotesCoordinator(
        site = Site.E621,
        repository = repository,
        scope = CoroutineScope(Dispatchers.Default),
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

    private class FakeNotesStore : OfflineNotesStore {
        private val rows = linkedMapOf<Pair<String, Long>, OfflineNotesRecord>()
        val savedSitePostIds: List<Pair<String, Long>> get() = rows.keys.toList()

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
