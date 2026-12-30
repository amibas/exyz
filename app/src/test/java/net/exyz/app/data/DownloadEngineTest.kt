package net.exyz.app.data

import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DownloadEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var roots: Map<DownloadLocation, File>
    private lateinit var storage: LocalDownloadStorage
    private val validJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

    @Before
    fun setUp() {
        roots = DownloadLocation.entries.associateWith { location ->
            File(temp.newFolder(location.name), "Exyz")
        }
        storage = LocalDownloadStorage(roots)
    }

    @Test
    fun coldDetailLookupReadsPersistedDownloadBeforeInitialization() = runBlocking {
        val saved = record(119, "saved.jpg", null, DownloadState.DONE, "file:///saved.jpg", listOf("artist"))
        val engine = DownloadEngine(MemoryStore(listOf(saved)), storage, FakeTransfer())

        assertEquals(saved, engine.loadRecord(119, Site.E621))
        assertNull(engine.loadRecord(119, Site.BLEP))
    }

    @Test
    fun sharedPostOpensAtEachPoolsOwnPositionAndAsASingle() = runBlocking {
        val saved = record(12, "saved.jpg", null, DownloadState.DONE, "file:///saved.jpg", listOf("artist"))
            .withSelections(
                standalone = true,
                memberships = listOf(PoolMembership(48, "Forest", 1, 3), PoolMembership(49, "Lake", 0, 2)),
            )
        val engine = DownloadEngine(MemoryStore(listOf(saved)), storage, FakeTransfer())

        val post = requireNotNull(engine.loadRecord(12, Site.E621))
        val forest = requireNotNull(post.inPool(48))
        val lake = requireNotNull(post.inPool(49))
        assertEquals("Forest", forest.poolName)
        assertEquals(1, forest.poolPosition)
        assertEquals(3, forest.poolPostCount)
        assertEquals(DownloadPoolKey(Site.E621, 49), lake.poolKey)
        assertEquals("Lake", lake.poolName)
        assertEquals(0, lake.poolPosition)
        assertEquals(2, lake.poolPostCount)
        assertEquals("file:///saved.jpg", lake.localUri)
        assertEquals(post, lake.asSingle())
        assertNull(post.poolKey)
        assertNull(post.inPool(50))

        val poolOnly = post.withSelections(false, post.memberships)
        assertNull(poolOnly.asSingle())
        assertEquals(forest, poolOnly.inPool(48)?.copy(standalone = true))
        assertEquals(48L, poolOnly.poolId)
        val legacy = record(13, "legacy.jpg", null, DownloadState.DONE, "file:///legacy.jpg", emptyList(),
            poolId = 55, poolName = "Legacy", poolPosition = 2)
        assertFalse(legacy.standalone)
        assertEquals("Legacy", requireNotNull(legacy.inPool(55)).poolName)
        assertNull(legacy.asSingle())
    }

    @Test
    fun exportingASingleCopiesItToPublicStorageAndKeepsThePrivateDownload() = runBlocking {
        val source = file(DownloadLocation.PRIVATE, "singles/e621_119_artist.jpg", "private single")
        val record = record(
            postId = 119,
            filename = source.name,
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = source.toURI().toString(),
            artists = listOf("Artist"),
            location = DownloadLocation.PRIVATE,
        )
        val store = MemoryStore(listOf(record))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(DownloadSelection.Single(record.key)))

        val exported = File(root(DownloadLocation.DOWNLOADS), "singles/e621_119_artist.jpg")
        assertEquals("private single", exported.readText())
        assertEquals("private single", source.readText())
        assertEquals(record, engine.records.value[record.key])
        assertEquals(listOf(record), store.load())
    }

    @Test
    fun cancellationWhileCopyingDoesNotPublishPrivateMedia() = runBlocking {
        val path = "singles/e621_119_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "private single")
        val record = record(
            119, source.name, path, DownloadState.DONE, source.toURI().toString(),
            listOf("Artist"), location = DownloadLocation.PRIVATE,
        )
        val copying = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delayedStorage = object : LocalDownloadStorage(roots) {
            override fun openInputStream(uri: String) = object : java.io.FilterInputStream(source.inputStream()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    copying.complete(Unit)
                    runBlocking { withTimeout(5_000) { resume.await() } }
                    return super.read(buffer, offset, length)
                }
            }
        }
        val engine = DownloadEngine(MemoryStore(listOf(record)), delayedStorage, FakeTransfer())
        val export = launch(Dispatchers.IO) { engine.exportDownload(DownloadSelection.Single(record.key)) }
        withTimeout(5_000) { copying.await() }
        export.cancel()
        resume.complete(Unit)
        export.join()
        assertFalse(File(root(DownloadLocation.DOWNLOADS), path).exists())
        assertEquals("private single", source.readText())
    }

    @Test
    fun revokedPoolAccessWhileCopyingDoesNotPublishTheFileOrStartTheNextPage() = runBlocking {
        var allowed = true
        val pages = (1L..2L).map { id ->
            val path = "singles/page$id.jpg"
            val source = file(DownloadLocation.PRIVATE, path, "page $id")
            record(
                id, source.name, path, DownloadState.DONE, source.toURI().toString(), emptyList(),
                location = DownloadLocation.PRIVATE, poolId = 10, poolName = "Chapter", poolPosition = id.toInt() - 1,
            )
        }
        val interrupted = object : LocalDownloadStorage(roots) {
            override fun openInputStream(uri: String) = object : java.io.FilterInputStream(super.openInputStream(uri)) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    allowed = false
                    return super.read(buffer, offset, length)
                }
            }
        }
        val engine = DownloadEngine(MemoryStore(pages), interrupted, FakeTransfer())
        val export = launch { engine.exportPool(DownloadPoolKey(Site.E621, 10)) { allowed } }
        export.join()
        assertTrue(export.isCancelled)
        assertTrue(filesUnder(DownloadLocation.DOWNLOADS).isEmpty())
        assertEquals(setOf("singles/page1.jpg", "singles/page2.jpg"), filesUnder(DownloadLocation.PRIVATE))
    }

    @Test
    fun exportingAPoolPreservesItsFolderAndCopiesOnlyCompletedPrivateMembers() = runBlocking {
        val firstPath = "pools/e621_48_森林/001_e621_119_artist.jpg"
        val secondPath = "pools/e621_48_森林/002_e621_120_artist.jpg"
        val first = file(DownloadLocation.PRIVATE, firstPath, "first private page")
        val second = file(DownloadLocation.PRIVATE, "singles/e621_120_artist.jpg", "second private page")
        val firstRecord = record(
            postId = 119,
            filename = first.name,
            relativePath = firstPath,
            state = DownloadState.DONE,
            localUri = first.toURI().toString(),
            artists = listOf("Artist"),
            location = DownloadLocation.PRIVATE,
            poolId = 48,
            poolName = "森林",
            poolPosition = 0,
        )
        val records = listOf(
            firstRecord,
            firstRecord.copy(
                postId = 120, filename = second.name, relativePath = "singles/${second.name}",
                localUri = second.toURI().toString(),
            ).withSelections(false, listOf(PoolMembership(48, "森林", 1, 4))),
            firstRecord.copy(postId = 121, state = DownloadState.QUEUED, localUri = null),
            firstRecord.copy(postId = 122, location = DownloadLocation.PICTURES),
            firstRecord.copy(postId = 123, site = "blep"),
        )
        val store = MemoryStore(records)
        val engine = DownloadEngine(store, storage, FakeTransfer())

        assertEquals(DownloadExportResult.Copies(exported = 2, failed = 0), engine.exportPool(DownloadPoolKey(Site.E621, 48)))

        val publicRoot = root(DownloadLocation.DOWNLOADS)
        assertEquals("first private page", File(publicRoot, firstPath).readText())
        assertEquals("second private page", File(publicRoot, secondPath).readText())
        assertEquals(setOf(firstPath, secondPath), publicRoot.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(publicRoot).invariantSeparatorsPath }.toSet())
        assertEquals("first private page", first.readText())
        assertEquals("second private page", second.readText())
        assertEquals(records.associateBy { it.key }, engine.records.value)
        assertEquals(records, store.load())
    }

    @Test
    fun aMissingPrivatePoolFileIsReportedAlongsideSuccessfulCopies() = runBlocking {
        val path = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "readable page")
        val readable = record(
            postId = 119, filename = source.name, relativePath = path, state = DownloadState.DONE,
            localUri = source.toURI().toString(), artists = listOf("Artist"),
            location = DownloadLocation.PRIVATE, poolId = 48, poolName = "Forest Walk", poolPosition = 0,
        )
        val missing = readable.copy(
            postId = 120, filename = "002_e621_120_artist.jpg", relativePath = null,
            localUri = File(source.parentFile, "002_e621_120_artist.jpg").toURI().toString(),
        ).withSelections(false, listOf(PoolMembership(48, "Forest Walk", 1, 2)))
        val store = MemoryStore(listOf(missing, readable))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        assertEquals(
            DownloadExportResult.Copies(exported = 1, failed = 0, unavailable = 1),
            engine.exportPool(DownloadPoolKey(Site.E621, 48)),
        )
        assertEquals("readable page", File(root(DownloadLocation.DOWNLOADS), path).readText())
        assertEquals("readable page", source.readText())
        assertEquals(listOf(missing, readable), store.load())
    }

    @Test
    fun anUnavailablePrivatePoolHasNothingToExportEvenWithoutStoragePermission() = runBlocking {
        val path = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg"
        val missing = record(
            postId = 119, filename = "001_e621_119_artist.jpg", relativePath = path,
            state = DownloadState.DONE, localUri = File(root(DownloadLocation.PRIVATE), path).toURI().toString(),
            artists = listOf("Artist"), location = DownloadLocation.PRIVATE,
            poolId = 48, poolName = "Forest Walk", poolPosition = 0,
        )
        val store = MemoryStore(listOf(missing))
        val engine = DownloadEngine(store, storage, FakeTransfer(), permissionRequired = { true })

        assertEquals(
            DownloadExportResult.Copies(exported = 0, failed = 0, unavailable = 1),
            engine.exportPool(DownloadPoolKey(Site.E621, 48)),
        )
        assertFalse(root(DownloadLocation.DOWNLOADS).exists())
        assertEquals(listOf(missing), store.load())
    }

    @Test
    fun exportUsesEachPoolsPositionAfterReorderingAndFiltering() = runBlocking {
        val transfer = successfulTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        engine.startPool(2, "Lake", listOf(shared, post(14)))
        engine.startPool(1, "Forest", listOf(post(11), shared), listOf(11, 12, 13))
        engine.drainQueue()

        assertEquals(DownloadExportResult.Copies(0, 0), engine.exportDownload(DownloadSelection.Single(downloadKey(shared))))
        assertEquals(DownloadExportResult.Copies(0, 0), engine.exportDownload(DownloadSelection.Pool(downloadKey(shared), 3)))
        assertEquals(DownloadExportResult.Copies(1, 0), engine.exportDownload(DownloadSelection.Pool(downloadKey(shared), 2)))
        assertEquals(
            DownloadExportResult.Copies(1, 0),
            engine.exportPool(DownloadPoolKey(Site.E621, 1)) { it.postId == 12L },
        )
        assertEquals(
            setOf("pools/e621_1_Forest/002_e621_12_artist.jpg", "pools/e621_2_Lake/001_e621_12_artist.jpg"),
            filesUnder(DownloadLocation.DOWNLOADS),
        )
    }

    @Test
    fun exportingAPoolMemberLeavesExistingPublicFilesAndOtherMembersAlone() = runBlocking {
        val directory = "pools/e621_48_Forest_Walk"
        val path = "$directory/001_e621_119_artist.jpg"
        val otherPath = "$directory/002_e621_120_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "private first page")
        val otherSource = file(DownloadLocation.PRIVATE, otherPath, "private second page")
        val existing = file(DownloadLocation.DOWNLOADS, path, "previous public file")
        val first = record(
            postId = 119, filename = source.name, relativePath = path, state = DownloadState.DONE,
            localUri = source.toURI().toString(), artists = listOf("Artist"),
            location = DownloadLocation.PRIVATE, poolId = 48, poolName = "Forest Walk", poolPosition = 0,
        )
        val second = first.copy(
            postId = 120, filename = otherSource.name, relativePath = otherPath,
            localUri = otherSource.toURI().toString(),
        ).withSelections(false, listOf(PoolMembership(48, "Forest Walk", 1, 2)))
        val store = MemoryStore(listOf(first, second))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(DownloadSelection.Pool(first.key, 48)))

        val publicDirectory = File(root(DownloadLocation.DOWNLOADS), directory)
        assertEquals(
            setOf("previous public file", "private first page"),
            publicDirectory.listFiles()!!.map { it.readText() }.toSet(),
        )
        assertEquals("previous public file", existing.readText())
        assertEquals("private first page", source.readText())
        assertEquals("private second page", otherSource.readText())
        assertEquals(listOf(first, second), store.load())
    }

    @Test
    fun exportReportsPermissionAndWriteFailureWithoutChangingThePrivateDownload() = runBlocking {
        val path = "singles/e621_119_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "private single")
        val blockedDirectory = file(DownloadLocation.DOWNLOADS, "singles", "existing public file")
        val record = record(
            postId = 119, filename = source.name, relativePath = path, state = DownloadState.DONE,
            localUri = source.toURI().toString(), artists = listOf("Artist"), location = DownloadLocation.PRIVATE,
        )
        val store = MemoryStore(listOf(record))
        var granted = false
        val engine = DownloadEngine(store, storage, FakeTransfer(), permissionRequired = { !granted })

        assertEquals(DownloadExportResult.PermissionDenied, engine.exportDownload(DownloadSelection.Single(record.key)))
        granted = true
        assertEquals(DownloadExportResult.Copies(exported = 0, failed = 1), engine.exportDownload(DownloadSelection.Single(record.key)))

        assertEquals("existing public file", blockedDirectory.readText())
        assertEquals("private single", source.readText())
        assertEquals(listOf(record), store.load())
    }

    @Test
    fun newSingleDownloadsQueueAndScheduleWorkerWithSinglesLayout() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS, wifiOnly = true))
        val scheduler = RecordingScheduler()
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)

        assertTrue(engine.start(post(119)))

        val record = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals("e621_119_artist.jpg", record.filename)
        assertEquals("singles/e621_119_artist.jpg", record.relativePath)
        assertEquals(DownloadState.QUEUED, record.state)
        assertEquals(DownloadLocation.DOWNLOADS, record.location)
        assertEquals(listOf(true), scheduler.scheduled)
    }

    @Test
    fun downloadInitiationPersistsPostDimensionsAndHasNotesForSingleAndPool() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        val single = post(119, width = 1280, height = 960, hasNotes = true)
        assertTrue(engine.start(single))
        val singleRecord = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals(1280, singleRecord.width)
        assertEquals(960, singleRecord.height)
        assertEquals(true, singleRecord.hasNotes)

        val first = post(120, width = 640, height = 480, hasNotes = false)
        val second = post(121, width = 900, height = 1200, hasNotes = true)
        assertEquals(PoolStartResult(2, 0), engine.startPool(48, "Forest Walk", listOf(first, second)))
        val firstRecord = engine.records.value.getValue(DownloadKey("e621", 120))
        val secondRecord = engine.records.value.getValue(DownloadKey("e621", 121))
        assertEquals(640, firstRecord.width)
        assertEquals(480, firstRecord.height)
        assertEquals(false, firstRecord.hasNotes)
        assertEquals(900, secondRecord.width)
        assertEquals(1200, secondRecord.height)
        assertEquals(true, secondRecord.hasNotes)
        val persisted = store.load().associateBy { it.key }
        assertEquals(1280 to 960, persisted.getValue(singleRecord.key).let { it.width to it.height })
        assertEquals(true, persisted.getValue(singleRecord.key).hasNotes)
        assertEquals(640 to 480, persisted.getValue(firstRecord.key).let { it.width to it.height })
        assertEquals(false, persisted.getValue(firstRecord.key).hasNotes)
        assertEquals(900 to 1200, persisted.getValue(secondRecord.key).let { it.width to it.height })
        assertEquals(true, persisted.getValue(secondRecord.key).hasNotes)
    }

    @Test
    fun retryingKeepsPersistedNoteMetadataAndRestartRefreshesIt() = runBlocking {
        val failed = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
        ).copy(width = 640, height = 480, hasNotes = true)
        val store = MemoryStore(listOf(failed), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        engine.initialize()
        assertTrue(engine.retry(failed.key))
        val retried = engine.records.value.getValue(failed.key)
        assertEquals(640, retried.width)
        assertEquals(480, retried.height)
        assertEquals(true, retried.hasNotes)

        val refreshed = post(119, width = 1024, height = 768, hasNotes = false)
        engine.cancel(DownloadSelection.Single(failed.key))
        assertTrue(engine.start(refreshed))
        val restarted = engine.records.value.getValue(failed.key)
        assertEquals(1024, restarted.width)
        assertEquals(768, restarted.height)
        assertEquals(false, restarted.hasNotes)
    }

    @Test
    fun privateDownloadStreamsToHiddenPartBesideTargetWithoutStagingAndCommitsAtomically() = runBlocking {
        val privateRoot = root(DownloadLocation.PRIVATE)
        val legacyStaging = File(privateRoot, "_staging").apply {
            mkdirs()
            File(this, "leftover.part").writeText("old")
        }
        val observedPart = mutableListOf<File>()
        val transfer = FakeTransfer { _, partFile, _, _ ->
            observedPart += partFile
            assertTrue(File(privateRoot, ".nomedia").isFile)
            assertFalse(legacyStaging.exists())
            assertEquals("singles/.e621_119_artist.jpg.part", partFile.relativeTo(privateRoot).invariantSeparatorsPath)
            partFile.writeBytes(validJpeg)
            writePartMetadata(partMetaFile(partFile), PartMetadata(etag = "\"e1\"", totalBytes = validJpeg.size.toLong()))
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.PRIVATE))
        val engine = DownloadEngine(store, storage, transfer)

        engine.initialize()
        assertFalse(legacyStaging.exists())
        assertTrue(engine.start(post(119)))
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())

        val target = File(privateRoot, "singles/e621_119_artist.jpg")
        val completed = requireNotNull(engine.record(post(119)))
        assertEquals(DownloadState.DONE, completed.state)
        assertNull(completed.downloadId)
        assertEquals(target.toURI().toString(), completed.localUri)
        assertTrue(validJpeg.contentEquals(target.readBytes()))
        assertFalse(observedPart.single().exists())
        assertFalse(partMetaFile(observedPart.single()).exists())
        assertFalse(File(privateRoot, "_staging").exists())
        assertEquals(listOf(completed), store.load())
    }

    @Test
    fun publicDownloadUsesAppPrivatePartFileAndCommitsToPublicRoot() = runBlocking {
        val privateRoot = root(DownloadLocation.PRIVATE)
        val publicRoot = root(DownloadLocation.PICTURES)
        val observedPart = mutableListOf<File>()
        val transfer = FakeTransfer { _, partFile, _, _ ->
            observedPart += partFile
            assertTrue(partFile.toPath().startsWith(privateRoot.toPath()))
            assertFalse(File(publicRoot, "singles/e621_119_artist.jpg").exists())
            partFile.writeBytes(validJpeg)
            writePartMetadata(partMetaFile(partFile), PartMetadata(etag = "\"p1\"", totalBytes = validJpeg.size.toLong()))
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.PICTURES))
        val engine = DownloadEngine(store, storage, transfer)

        assertTrue(engine.start(post(119)))
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())

        val target = File(publicRoot, "singles/e621_119_artist.jpg")
        val completed = requireNotNull(engine.record(post(119)))
        assertEquals(DownloadState.DONE, completed.state)
        assertEquals(target.toURI().toString(), completed.localUri)
        assertTrue(validJpeg.contentEquals(target.readBytes()))
        assertFalse(observedPart.single().exists())
        assertFalse(partMetaFile(observedPart.single()).exists())
    }

    @Test
    fun pushProgressUpdatesRecordsAndSpeedsThenClearsSpeedOnCompletion() = runBlocking {
        val store = MemoryStore(emptyList())
        val progressSeen = CompletableDeferred<Unit>()
        val allowFinish = CompletableDeferred<Unit>()
        val transfer = FakeTransfer { _, partFile, _, onProgress ->
            partFile.writeBytes(validJpeg)
            onProgress(DownloadTransferProgress(bytesDownloaded = 400L, totalBytes = 1000L, progress = 0.4f, speedBytesPerSec = 200_000L))
            progressSeen.complete(Unit)
            allowFinish.await()
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        val engine = DownloadEngine(store, storage, transfer)
        val post = post(119)
        assertTrue(engine.start(post))

        val drainJob = launch(Dispatchers.IO) { engine.drainQueue() }
        withTimeout(3_000L) { progressSeen.await() }
        val mid = requireNotNull(engine.record(post))
        assertEquals(DownloadState.DOWNLOADING, mid.state)
        assertEquals(400L, mid.bytesDownloaded)
        assertEquals(1000L, mid.totalBytes)
        assertEquals(0.4f, mid.progress)
        assertEquals(200_000L, engine.speeds.value[mid.key])

        allowFinish.complete(Unit)
        withTimeout(3_000L) { drainJob.join() }
        assertEquals(DownloadState.DONE, engine.record(post)?.state)
        assertNull(engine.speeds.value[mid.key])
    }

    @Test
    fun drainQueueHonorsMaxConcurrentLimit() = runBlocking {
        val active = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val transfer = FakeTransfer { _, partFile, _, _ ->
            val nowActive = active.incrementAndGet()
            peakActive.accumulateAndGet(nowActive, ::maxOf)
            Thread.sleep(60)
            partFile.writeBytes(validJpeg)
            active.decrementAndGet()
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        val store = MemoryStore(emptyList(), DownloadPreferences(maxConcurrent = 2))
        val engine = DownloadEngine(store, storage, transfer)
        val posts = (1L..5L).map { post(it) }
        assertEquals(PoolStartResult(5, 0), engine.startPool(48, "Forest Walk", posts))

        val result = kotlinx.coroutines.withContext(Dispatchers.IO) { engine.drainQueue() }
        assertEquals(DownloadDrainResult.Completed, result)
        assertEquals(2, peakActive.get())
        assertTrue(posts.all { engine.record(it)?.state == DownloadState.DONE })
    }

    @Test
    fun retryableFailurePreservesPartReturnsBackoffAndFailsAfterMaxRetries() = runBlocking {
        val store = MemoryStore(emptyList())
        val transfer = FakeTransfer { _, partFile, metaFile, _ ->
            partFile.writeBytes(byteArrayOf(1, 2, 3))
            writePartMetadata(metaFile, PartMetadata(etag = "\"partial\"", totalBytes = 100L))
            DownloadTransferOutcome.Failed(
                DownloadTransferError(DownloadFailureKind.RETRYABLE, "HTTP 429", retryAfterMs = 7_000L, httpCode = 429),
                bytesDownloaded = 3L,
                totalBytes = 100L,
            )
        }
        val engine = DownloadEngine(store, storage, transfer, maxAutoRetries = 2)
        val post = post(119)
        assertTrue(engine.start(post))

        val partFile = File(root(DownloadLocation.PRIVATE), "singles/.e621_119_artist.jpg.part")
        val first = engine.drainQueue()
        assertEquals(DownloadDrainResult.Retry(7_000L, wifiOnly = false), first)
        assertEquals(DownloadState.QUEUED, engine.record(post)?.state)
        assertEquals(DownloadPauseReason.WAITING_TO_RETRY, engine.record(post)?.pauseReason)
        assertTrue(partFile.isFile)
        assertTrue(partMetaFile(partFile).isFile)

        val second = engine.drainQueue()
        assertEquals(DownloadDrainResult.Retry(7_000L, wifiOnly = false), second)
        assertEquals(DownloadState.QUEUED, engine.record(post)?.state)

        // Third attempt exceeds maxAutoRetries=2 and fails terminally while keeping .part for manual retry.
        val third = engine.drainQueue()
        assertEquals(DownloadDrainResult.Completed, third)
        val failed = requireNotNull(engine.record(post))
        assertEquals(DownloadState.FAILED, failed.state)
        assertNull(failed.pauseReason)
        assertTrue(partFile.isFile)
    }

    @Test
    fun permanentFailureAndInvalidHeaderDeletePartAndFailImmediately() = runBlocking {
        val transfer = FakeTransfer { request, partFile, metaFile, _ ->
            partFile.writeText("not an image")
            writePartMetadata(metaFile, PartMetadata(etag = "\"bad\"", totalBytes = 12L))
            if (request.sourceUrl.endsWith("/119.jpg")) {
                DownloadTransferOutcome.Failed(
                    DownloadTransferError(DownloadFailureKind.PERMANENT, "HTTP 404", httpCode = 404),
                )
            } else {
                DownloadTransferOutcome.Completed(partFile, 12L, 12L)
            }
        }
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        assertTrue(engine.start(post(119)))
        assertTrue(engine.start(post(120)))

        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())

        assertEquals(DownloadState.FAILED, engine.record(post(119))?.state)
        assertEquals(DownloadState.FAILED, engine.record(post(120))?.state)
        assertFalse(File(root(DownloadLocation.PRIVATE), "singles/.e621_119_artist.jpg.part").exists())
        assertFalse(File(root(DownloadLocation.PRIVATE), "singles/.e621_120_artist.jpg.part").exists())
        assertFalse(File(root(DownloadLocation.PRIVATE), "singles/.e621_120_artist.jpg.part.meta").exists())
    }

    @Test
    fun networkDisallowedPausesDrainQueueAndReportsWifiReason() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(wifiOnly = true))
        val engine = DownloadEngine(store, storage, FakeTransfer())
        assertTrue(engine.start(post(119)))

        val result = engine.drainQueue(networkAllowed = { false })

        assertEquals(DownloadDrainResult.Paused(DownloadPauseReason.QUEUED_FOR_WIFI, wifiOnly = true), result)
        val record = requireNotNull(engine.record(post(119)))
        assertEquals(DownloadState.QUEUED, record.state)
        assertEquals(DownloadPauseReason.QUEUED_FOR_WIFI, record.pauseReason)
    }

    @Test
    fun activeDrainCancellationRequeuesRecordAndPreservesPartFile() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val transfer = FakeTransfer { _, partFile, metaFile, _ ->
            partFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            writePartMetadata(metaFile, PartMetadata(etag = "\"keep\"", totalBytes = 100L))
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
            error("unreachable")
        }
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        val post = post(119)
        assertTrue(engine.start(post))

        val job = launch(Dispatchers.IO) { engine.drainQueue() }
        withTimeout(3_000L) { started.await() }
        job.cancel()
        withTimeout(3_000L) { job.join() }

        val record = requireNotNull(engine.record(post))
        assertEquals(DownloadState.QUEUED, record.state)
        assertNull(record.pauseReason)
        val partFile = File(root(DownloadLocation.PRIVATE), "singles/.e621_119_artist.jpg.part")
        assertTrue(partFile.isFile)
        assertEquals(4L, partFile.length())
    }

    @Test
    fun startupMigrationCancelsActiveLegacyDownloadManagerIdsAndLeavesDoneFilesUntouched() = runBlocking {
        val doneFile = file(DownloadLocation.DOWNLOADS, "singles/e621_120_artist.jpg", "done")
        val legacyActive = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DOWNLOADING,
            localUri = null,
            artists = listOf("Artist"),
            downloadId = 55L,
            location = DownloadLocation.PRIVATE,
        )
        val legacyDone = record(
            postId = 120,
            filename = "e621_120_artist.jpg",
            relativePath = "singles/e621_120_artist.jpg",
            state = DownloadState.DONE,
            localUri = doneFile.toURI().toString(),
            artists = listOf("Artist"),
            downloadId = 66L,
            location = DownloadLocation.DOWNLOADS,
        )
        val legacyFailed = record(
            postId = 121,
            filename = "e621_121_artist.jpg",
            relativePath = "singles/e621_121_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            downloadId = 77L,
            location = DownloadLocation.PRIVATE,
        )
        val cleanup = RecordingLegacyCleanup()
        val scheduler = RecordingScheduler()
        val store = MemoryStore(listOf(legacyActive, legacyDone, legacyFailed))
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler, legacyCleanup = cleanup)

        engine.initialize()

        assertEquals(listOf(55L), cleanup.cancelled)
        assertEquals(listOf(false), scheduler.scheduled)
        assertEquals(DownloadState.QUEUED, engine.record(119, Site.E621)?.state)
        assertNull(engine.record(119, Site.E621)?.downloadId)
        assertEquals(DownloadState.DONE, engine.record(120, Site.E621)?.state)
        assertNull(engine.record(120, Site.E621)?.downloadId)
        assertTrue(doneFile.isFile)
        assertEquals(DownloadState.FAILED, engine.record(121, Site.E621)?.state)
        assertNull(engine.record(121, Site.E621)?.downloadId)
    }

    @Test
    fun updateSettingsReschedulesWorkerWhenWifiOnlyChangesWithPendingWork() = runBlocking {
        val scheduler = RecordingScheduler()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, FakeTransfer(), scheduler = scheduler)
        assertTrue(engine.start(post(119)))
        scheduler.scheduled.clear()

        engine.updateSettings(DownloadPreferences(wifiOnly = true))
        assertEquals(listOf(true), scheduler.rescheduled)
        assertTrue(scheduler.scheduled.isEmpty())

        engine.updateSettings(DownloadPreferences(wifiOnly = true, maxConcurrent = 2))
        assertEquals(listOf(true), scheduler.scheduled)
    }

    @Test
    fun reloadSettingsReportsPreviousAndCurrentAndPropagatesReadError() = runBlocking<Unit> {
        val initial = DownloadPreferences(location = DownloadLocation.PRIVATE, wifiOnly = false)
        val updated = DownloadPreferences(location = DownloadLocation.PICTURES, wifiOnly = true)
        val store = MemoryStore(emptyList(), initial)
        val scheduler = RecordingScheduler()
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)
        assertTrue(engine.start(post(119)))
        scheduler.scheduled.clear()

        assertEquals(DownloadSettingsReload(initial, initial), engine.reloadSettings())
        store.savePreferences(updated)
        assertEquals(DownloadSettingsReload(initial, updated), engine.reloadSettings())
        assertEquals(listOf(true), scheduler.rescheduled)
        assertEquals(DownloadSettingsReload(updated, updated), engine.reloadSettings())

        store.failLoadPreferences = true
        assertThrows(IOException::class.java) {
            runBlocking { engine.reloadSettings() }
        }
    }

    @Test
    fun reloadSettingsRetriesWifiRescheduleUntilSchedulerConfirmsWithoutFalseMatch() = runBlocking {
        val initial = DownloadPreferences(location = DownloadLocation.PRIVATE, wifiOnly = false)
        val updated = DownloadPreferences(location = DownloadLocation.PICTURES, wifiOnly = true)
        val store = MemoryStore(emptyList(), initial)
        var remainingFailures = 2
        val scheduler = RecordingScheduler(
            onReschedule = {
                if (remainingFailures > 0) {
                    remainingFailures--
                    throw IllegalStateException("WorkManager unavailable")
                }
            },
        )
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)
        assertTrue(engine.start(post(119)))
        val queuedBefore = requireNotNull(engine.record(119, Site.E621))
        scheduler.scheduled.clear()

        store.savePreferences(updated)
        assertTrue(runCatching { engine.reloadSettings() }.exceptionOrNull() is IllegalStateException)
        assertFalse(engine.currentWifiOnly())
        assertEquals(queuedBefore, engine.record(119, Site.E621))

        assertTrue(runCatching { engine.reloadSettings() }.exceptionOrNull() is IllegalStateException)
        assertFalse(engine.currentWifiOnly())

        assertEquals(DownloadSettingsReload(initial, updated), engine.reloadSettings())
        assertTrue(engine.currentWifiOnly())
        assertEquals(listOf(true, true, true), scheduler.rescheduled)
        assertTrue(scheduler.scheduled.isEmpty())
        assertEquals(queuedBefore, engine.record(119, Site.E621))

        assertEquals(DownloadSettingsReload(updated, updated), engine.reloadSettings())
        assertEquals(listOf(true, true, true), scheduler.rescheduled)
        assertEquals(listOf(true), scheduler.scheduled)
    }

    @Test
    fun reloadSettingsWithWorkManagerSchedulerAwaitsAndReplacesConstraintOnRetry() = runBlocking {
        val initial = DownloadPreferences(location = DownloadLocation.PRIVATE, wifiOnly = false)
        val updated = initial.copy(wifiOnly = true)
        val store = MemoryStore(emptyList(), initial)
        val calls = CopyOnWriteArrayList<Pair<ExistingWorkPolicy, NetworkType>>()
        var failNext = false
        var entered: CompletableDeferred<Unit>? = null
        var gate: CompletableDeferred<Unit>? = null
        val scheduler = WorkManagerDownloadScheduler { _, policy, request ->
            calls += policy to request.workSpec.constraints.requiredNetworkType
            if (failNext) {
                failNext = false
                throw IOException("WorkManager enqueue failed")
            }
            entered?.complete(Unit)
            gate?.await()
        }
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)
        assertTrue(engine.start(post(119)))
        val queuedBefore = requireNotNull(engine.record(119, Site.E621))
        calls.clear()

        store.savePreferences(updated)
        failNext = true
        assertTrue(runCatching { engine.reloadSettings() }.exceptionOrNull() is IOException)
        assertEquals(listOf(ExistingWorkPolicy.REPLACE to NetworkType.UNMETERED), calls)
        assertFalse(engine.currentWifiOnly())

        val retryEntered = CompletableDeferred<Unit>()
        val retryGate = CompletableDeferred<Unit>()
        entered = retryEntered
        gate = retryGate
        val retryJob = async { engine.reloadSettings() }
        withTimeout(3_000L) { retryEntered.await() }
        assertFalse(retryJob.isCompleted)
        assertEquals(
            listOf(
                ExistingWorkPolicy.REPLACE to NetworkType.UNMETERED,
                ExistingWorkPolicy.REPLACE to NetworkType.UNMETERED,
            ),
            calls,
        )
        retryGate.complete(Unit)
        assertEquals(DownloadSettingsReload(initial, updated), retryJob.await())
        assertTrue(engine.currentWifiOnly())
        assertEquals(queuedBefore, engine.record(119, Site.E621))

        gate = null
        assertEquals(DownloadSettingsReload(updated, updated), engine.reloadSettings())
        assertEquals(ExistingWorkPolicy.KEEP to NetworkType.UNMETERED, calls.last())
    }

    @Test
    fun failedUpdateSettingsRescheduleRemainsRetriableAndStartupStaysResilient() = runBlocking {
        val initial = DownloadPreferences(location = DownloadLocation.PRIVATE, wifiOnly = false)
        val updated = initial.copy(wifiOnly = true)
        val queued = record(119, "queued.jpg", null, DownloadState.QUEUED, null, listOf("artist"))
        val store = MemoryStore(listOf(queued), initial)
        var failSchedule = true
        var failReschedule = true
        val scheduler = RecordingScheduler(
            onSchedule = { if (failSchedule) throw IllegalStateException("WorkManager not initialized") },
            onReschedule = { if (failReschedule) throw IllegalStateException("WorkManager not initialized") },
        )
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)

        engine.initialize()
        assertEquals(DownloadState.QUEUED, engine.record(119, Site.E621)?.state)
        assertTrue(engine.start(post(120)))
        assertEquals(DownloadState.QUEUED, engine.record(120, Site.E621)?.state)

        failSchedule = false
        scheduler.scheduled.clear()
        engine.updateSettings(updated)
        assertEquals(updated, store.loadPreferences())
        assertEquals(listOf(true), scheduler.rescheduled)
        assertTrue(scheduler.scheduled.isEmpty())

        assertTrue(runCatching { engine.reloadSettings() }.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf(true, true), scheduler.rescheduled)
        assertTrue(scheduler.scheduled.isEmpty())

        failReschedule = false
        assertEquals(DownloadSettingsReload(initial, updated), engine.reloadSettings())
        assertEquals(listOf(true, true, true), scheduler.rescheduled)
        assertTrue(scheduler.scheduled.isEmpty())

        assertEquals(DownloadSettingsReload(updated, updated), engine.reloadSettings())
        assertEquals(listOf(true), scheduler.scheduled)
    }

    @Test
    fun activeSingleCompletesInPlaceWhenAPoolIsAddedForEitherDownloadLocation() = runBlocking {
        for (location in listOf(DownloadLocation.PRIVATE, DownloadLocation.DOWNLOADS)) {
            val store = MemoryStore(emptyList(), DownloadPreferences(location = location))
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val transfer = FakeTransfer { _, partFile, _, _ ->
                partFile.writeBytes(validJpeg)
                started.complete(Unit)
                release.await()
                DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
            }
            val engine = DownloadEngine(store, storage, transfer)
            val post = post(119)
            assertTrue(engine.start(post))

            val drainJob = launch(Dispatchers.IO) { engine.drainQueue() }
            withTimeout(3_000L) { started.await() }
            assertEquals(PoolStartResult(0, 1), engine.startPool(48, "Forest Walk", listOf(post)))
            assertEquals(0, engine.record(post)?.inPool(48)?.poolPosition)
            release.complete(Unit)
            withTimeout(3_000L) { drainJob.join() }

            val completed = requireNotNull(engine.record(post))
            val relativePath = "singles/e621_119_artist.jpg"
            val target = File(root(location), relativePath)
            assertEquals(DownloadState.DONE, completed.state)
            assertEquals("e621_119_artist.jpg", completed.filename)
            assertEquals(relativePath, completed.relativePath)
            assertEquals(target.toURI().toString(), completed.localUri)
            assertNull(completed.downloadId)
            assertTrue(target.isFile)
            assertEquals(completed.localUri, completed.inPool(48)?.localUri)
            assertEquals(completed.localUri, completed.asSingle()?.localUri)
        }
    }

    @Test
    fun privateDownloadFailsBeforeDrainWhenTheMarkerCannotBeCreated() = runBlocking {
        assertTrue(File(root(DownloadLocation.PRIVATE), ".nomedia").mkdirs())
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)

        assertTrue(engine.start(post(119)))
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())

        assertEquals(DownloadState.FAILED, engine.records.value.getValue(DownloadKey("e621", 119)).state)
        assertTrue(transfer.requests.isEmpty())
    }

    @Test
    fun cancellingOrDeletingActiveDownloadAbortsTransferAndCleansUpPartFile() = runBlocking {
        val operations: List<suspend (DownloadEngine, DownloadSelection) -> Boolean> =
            listOf(DownloadEngine::cancel, DownloadEngine::delete)
        for (operation in operations) {
            val started = CompletableDeferred<Unit>()
            val aborted = CompletableDeferred<Unit>()
            val transfer = FakeTransfer { _, partFile, metaFile, _ ->
                partFile.writeText("partial bytes")
                writePartMetadata(metaFile, PartMetadata(etag = "\"x\"", totalBytes = 100L))
                started.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                    error("unreachable")
                } catch (e: CancellationException) {
                    aborted.complete(Unit)
                    throw e
                }
            }
            val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
            val post = post(119)
            assertTrue(engine.start(post))

            val drainJob = launch(Dispatchers.IO) { engine.drainQueue() }
            withTimeout(3_000L) { started.await() }
            assertTrue(operation(engine, DownloadSelection.Single(downloadKey(post))))
            withTimeout(3_000L) { aborted.await() }
            withTimeout(3_000L) { drainJob.join() }

            assertNull(engine.record(post))
            assertFalse(File(root(DownloadLocation.PRIVATE), "singles/.e621_119_artist.jpg.part").exists())
            assertFalse(File(root(DownloadLocation.PRIVATE), "singles/.e621_119_artist.jpg.part.meta").exists())
        }
    }

    @Test
    fun poolPermissionChecksUseSavedLocationsAndTheDefaultForNewPostsOnApi28() = runBlocking {
        val publicRecord = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = "file:///missing.jpg",
            artists = listOf("Artist"),
        )
        val privateRecord = publicRecord.copy(
            postId = 120,
            localUri = "file:///missing-private.jpg",
            filename = "e621_120_artist.jpg",
            relativePath = "singles/e621_120_artist.jpg",
            sourceUrl = "https://static.example.org/120.jpg",
            location = DownloadLocation.PRIVATE,
        )
        val engine = DownloadEngine(
            MemoryStore(listOf(publicRecord, privateRecord)),
            storage,
            FakeTransfer(),
            permissionRequired = { requiresLegacyStoragePermission(it, sdkInt = 28) { false } },
        )

        assertFalse(engine.poolNeedsStoragePermission(listOf(post(120), post(121))))
        assertTrue(engine.poolNeedsStoragePermission(listOf(post(119), post(120))))
        engine.updateSettings(DownloadPreferences(location = DownloadLocation.PICTURES))
        assertFalse(engine.poolNeedsStoragePermission(listOf(post(120))))
        assertTrue(engine.poolNeedsStoragePermission(listOf(post(120), post(121))))

        assertEquals(PoolStartResult(1, 0, 2), engine.startPool(48, "Forest Walk", listOf(post(119), post(120), post(121))))
        assertTrue(engine.records.value.getValue(publicRecord.key).permissionDenied)
        assertTrue(engine.records.value.getValue(DownloadKey("e621", 121)).permissionDenied)
        assertEquals(DownloadState.QUEUED, engine.records.value.getValue(privateRecord.key).state)
    }

    @Test
    fun applyingBackupPreferencesChangesNextScheduledTransferAndSaveNotes() = runBlocking {
        val store = MemoryStore(emptyList())
        val scheduler = RecordingScheduler()
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler)
        engine.initialize()

        val backup = BackupSettings.fromAppSettings(AppSettings(downloadPreferences = DownloadPreferences(
            maxConcurrent = 1, location = DownloadLocation.PICTURES, wifiOnly = true,
            showNotification = false, saveNotes = false,
        )))
        val restored = checkNotNull(decodeBackup(encodeBackup(BackupPayload(1, BackupSnapshot(settings = backup)))).snapshot.settings)
        engine.updateSettings(restored.applyTo(AppSettings()).downloadPreferences)
        assertEquals(PoolStartResult(2, 0), engine.startPool(48, "Forest Walk", listOf(post(119), post(120))))

        assertEquals(DownloadLocation.PICTURES, engine.record(119, Site.E621)?.location)
        assertEquals(listOf(true), scheduler.scheduled)
        assertFalse(store.loadPreferences().saveNotes)
    }

    @Test
    fun sharedPageSurvivesRestartAndEitherPoolRemovalInBothStorageModes() = runBlocking {
        val pools = listOf(1L to listOf(11L, 12L, 13L), 2L to listOf(12L, 14L))
        val sites = listOf(Site.E621, Site.BLEP)
        fun page(site: Site, id: Long) = post(id).copy(site = site, original = "https://static.example.org/${site.id}/$id.jpg")
        for (location in listOf(DownloadLocation.PRIVATE, DownloadLocation.DOWNLOADS)) {
            for (order in listOf(pools, pools.reversed())) {
                for (standalone in listOf(false, true)) {
                    val store = MemoryStore(emptyList(), DownloadPreferences(location = location))
                    val transfer = FakeTransfer { request, part, _, _ ->
                        part.writeBytes(validJpeg + request.sourceUrl.toByteArray())
                        DownloadTransferOutcome.Completed(part, part.length(), part.length())
                    }
                    fun engine() = DownloadEngine(store, storage, transfer)
                    val first = engine()
                    val (initial, next) = order
                    val originals = sites.associateWith { site ->
                        val shared = page(site, 12)
                        if (standalone) {
                            assertTrue(first.start(shared))
                            first.drainQueue()
                        }
                        first.startPool(initial.first, "Initial", initial.second.map { page(site, it) })
                        first.drainQueue()
                        val original = requireNotNull(first.localRecord(shared))
                        store.offlineNotes[site.id to 12L] = "Translation ${site.id}"
                        first.startPool(next.first, "Next", next.second.map { page(site, it) })
                        first.drainQueue()
                        original
                    }
                    val sources = sites.flatMap { site -> (11L..14L).map { page(site, it).original } }
                    assertEquals(sources.sorted(), transfer.requests.map { it.sourceUrl }.sorted())
                    suspend fun restart() = engine().also { it.initialize() }
                    var current = restart()
                    fun checkSite(site: Site, expected: List<Pair<Long, List<Long>>>) {
                        val records = current.records.value.values.filter { it.site == site.id }
                        for ((poolId, ids) in expected) {
                            val pages = records.mapNotNull { it.inPool(poolId) }.sortedBy { it.poolPosition }
                            assertEquals(ids, pages.map { it.postId })
                            assertTrue(pages.all { it.poolPostCount == ids.size && it.state == DownloadState.DONE })
                        }
                        val shared = requireNotNull(current.localRecord(page(site, 12)))
                        assertEquals(expected.map { it.first }.toSet(), shared.memberships.map { it.poolId }.toSet())
                        assertEquals(originals.getValue(site).localUri, shared.localUri)
                        val file = requireNotNull(storage.fileFromUri(shared.localUri))
                        assertTrue(file.readBytes().contentEquals(validJpeg + page(site, 12).original.toByteArray()))
                        assertEquals("Translation ${site.id}", store.offlineNotes[site.id to 12L])
                    }
                    for (site in sites) {
                        checkSite(site, pools)
                        val files = current.records.value.values.filter { it.site == site.id }.associate {
                            it.postId to requireNotNull(storage.fileFromUri(it.localUri))
                        }
                        assertEquals(next.second.size, current.deletePool(DownloadPoolKey(site, next.first)))
                        current = restart()
                        checkSite(site, listOf(initial))
                        assertTrue((next.second - initial.second.toSet()).all { !files.getValue(it).exists() })
                        if (site == Site.E621) checkSite(Site.BLEP, pools)
                        assertEquals(initial.second.size, current.deletePool(DownloadPoolKey(site, initial.first)))
                        current = restart()
                        if (site == Site.E621) checkSite(Site.BLEP, pools)
                        if (standalone) {
                            checkSite(site, emptyList())
                            assertTrue(current.delete(DownloadSelection.Single(originals.getValue(site).key)))
                        }
                        assertTrue(current.records.value.keys.none { it.site == site.id })
                        assertTrue(files.values.none { it.exists() })
                        assertNull(store.offlineNotes[site.id to 12L])
                    }
                    assertTrue(current.records.value.isEmpty())
                    assertTrue(store.offlineNotes.isEmpty())
                }
            }
        }
    }

    @Test
    fun legacyCompletedFilesStayInPlaceWhileRetriedFailedLegacyDownloadsUseTheNewLayout() = runBlocking {
        val legacyDoneFile = file(DownloadLocation.DOWNLOADS, "exyz_e621_119.jpg", "legacy")
        val legacyDone = record(
            postId = 119,
            filename = "exyz_e621_119.jpg",
            relativePath = null,
            state = DownloadState.DONE,
            localUri = legacyDoneFile.toURI().toString(),
            artists = listOf("Artist"),
            createdAt = 1L,
        )
        val legacyFailed = record(
            postId = 120,
            filename = "exyz_e621_120.jpg",
            relativePath = null,
            state = DownloadState.FAILED,
            localUri = null,
            artists = emptyList(),
            createdAt = 2L,
        )
        val engine = DownloadEngine(MemoryStore(listOf(legacyDone, legacyFailed)), storage, FakeTransfer())

        engine.initialize()
        val kept = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals("exyz_e621_119.jpg", kept.filename)
        assertNull(kept.relativePath)
        assertTrue(legacyDoneFile.isFile)

        assertTrue(engine.retry(DownloadKey("e621", 120)))
        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals("e621_120.jpg", retried.filename)
        assertEquals("singles/e621_120.jpg", retried.relativePath)
        assertEquals(DownloadState.QUEUED, retried.state)

        assertTrue(engine.delete(DownloadSelection.Single(DownloadKey("e621", 119))))
        assertFalse(legacyDoneFile.exists())
        assertNull(engine.records.value[DownloadKey("e621", 119)])
    }

    @Test
    fun retriedFailedLegacyPoolDownloadUsesThePoolLayout() = runBlocking {
        val legacyFailed = record(
            postId = 120,
            filename = "exyz_e621_120_artist.jpg",
            relativePath = null,
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "森林 / 散步",
            poolPosition = 1,
        )
        val engine = DownloadEngine(MemoryStore(listOf(legacyFailed)), storage, FakeTransfer())

        engine.initialize()
        assertTrue(engine.retry(DownloadKey("e621", 120)))

        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals("002_e621_120_artist.jpg", retried.filename)
        assertEquals("pools/e621_48_森林_散步/002_e621_120_artist.jpg", retried.relativePath)
        assertEquals(DownloadState.QUEUED, retried.state)
    }

    @Test
    fun deletingPoolRemovesMemberRecordsFilesAndEmptyPoolFolder() = runBlocking {
        val firstFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", "one")
        val secondFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg", "two")
        val singleFile = file(DownloadLocation.DOWNLOADS, "singles/e621_121.jpg", "single")
        val poolFirst = record(
            postId = 119,
            filename = "001_e621_119_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = firstFile.toURI().toString(),
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 0,
        )
        val poolSecond = poolFirst.copy(
            postId = 120,
            filename = "002_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg",
            localUri = secondFile.toURI().toString(),
        ).withSelections(false, listOf(PoolMembership(48, "Forest Walk", 1, 2)))
        val single = record(
            postId = 121,
            filename = "e621_121.jpg",
            relativePath = "singles/e621_121.jpg",
            state = DownloadState.DONE,
            localUri = singleFile.toURI().toString(),
            artists = emptyList(),
        )
        val engine = DownloadEngine(MemoryStore(listOf(poolFirst, poolSecond, single)), storage, FakeTransfer())

        engine.initialize()
        assertEquals(2, engine.deletePool(DownloadPoolKey(Site.E621, 48)))

        assertNull(engine.records.value[DownloadKey("e621", 119)])
        assertNull(engine.records.value[DownloadKey("e621", 120)])
        assertFalse(firstFile.exists())
        assertFalse(secondFile.exists())
        assertFalse(File(root(DownloadLocation.DOWNLOADS), "pools/e621_48_Forest_Walk").exists())
        assertTrue(singleFile.isFile)
        assertTrue(engine.records.value.containsKey(DownloadKey("e621", 121)))
    }

    @Test
    fun requestsRefreshKnownPositionsEvenWhenMetadataIsMissingAndRemainSiteScoped() = runBlocking {
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, FakeTransfer())
        val first = post(11)
        val shared = post(12)
        val otherSite = shared.copy(site = Site.BLEP)
        engine.startPool(1, "Forest", listOf(first, shared), listOf(11, 12, 12, 13))
        engine.startPool(1, "Forest", listOf(shared, shared), listOf(12, 11))
        engine.startPool(1, "Other Site", listOf(otherSite))
        assertEquals(1, engine.record(first)?.inPool(1)?.poolPosition)
        assertEquals(2, engine.record(first)?.inPool(1)?.poolPostCount)
        assertEquals(0, engine.record(shared)?.inPool(1)?.poolPosition)
        assertEquals(1, engine.record(shared)?.memberships?.size)
        assertEquals(2, engine.deletePool(DownloadPoolKey(Site.E621, 1)))
        assertNotNull(engine.record(otherSite)?.inPool(1))
    }

    @Test
    fun failedLegacyPoolPageRecoversItsSourceForRetry() = runBlocking {
        val legacy = record(12, "exyz_12", null, DownloadState.FAILED, null, emptyList()).copy(sourceUrl = "", ext = "")
        val engine = DownloadEngine(MemoryStore(listOf(legacy)), storage, FakeTransfer())
        engine.startPool(1, "Forest", listOf(post(12)))
        assertEquals(1, engine.retryPoolFailed(Site.E621, 1))
        assertEquals(DownloadState.QUEUED, engine.record(post(12))?.state)
    }

    @Test
    fun cancellingUncommittedPublicPagePreservesExistingExport() = runBlocking {
        val existing = file(DownloadLocation.DOWNLOADS, "pools/e621_1_Forest/001_e621_12_artist.jpg", "export")
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val transfer = successfulTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        engine.startPool(1, "Forest", listOf(post(12)))
        assertTrue(engine.cancel(DownloadSelection.Pool(downloadKey(post(12)), 1)))
        assertEquals("export", existing.readText())
        engine.startPool(1, "Forest", listOf(post(12)))
        engine.drainQueue()
        val managed = requireNotNull(storage.fileFromUri(engine.localRecord(post(12))?.localUri))
        assertTrue(managed.readBytes().contentEquals(validJpeg))
        engine.deletePool(DownloadPoolKey(Site.E621, 1))
        assertFalse(managed.exists())
        assertEquals("export", existing.readText())
    }

    @Test
    fun rejectedStartupReconciliationRetriesBeforeTransfer() = runBlocking {
        val original = record(12, "12.jpg", "singles/12.jpg", DownloadState.DOWNLOADING, null, emptyList())
        val store = MemoryStore(listOf(original))
        val transfer = successfulTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        store.rejectSave = true
        engine.initialize()
        assertTrue(engine.drainQueue() is DownloadDrainResult.Retry)
        assertTrue(transfer.requests.isEmpty())
        store.rejectSave = false
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
        assertEquals(DownloadState.DONE, engine.record(post(12))?.state)
    }

    @Test
    fun missingCompletedFileIsRepairedWithoutDiscardingOtherSelections() = runBlocking {
        val transfer = successfulTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        engine.drainQueue()
        val original = requireNotNull(engine.record(shared))
        requireNotNull(storage.fileFromUri(original.localUri)).delete()
        engine.startPool(2, "Lake", listOf(shared))
        assertEquals(DownloadState.QUEUED, engine.record(shared)?.state)
        assertEquals(original.relativePath, engine.record(shared)?.relativePath)
        engine.drainQueue()
        assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(1)?.state)
        assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(2)?.state)
        assertEquals(2, transfer.requests.size)
    }

    @Test
    fun standaloneSelectionCanBeAddedAndRemovedWithoutCancellingAPoolTransfer() = runBlocking {
        val transfer = successfulTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        assertFalse(engine.start(shared))
        assertNotNull(engine.record(shared)?.asSingle())
        assertTrue(engine.cancel(DownloadSelection.Single(downloadKey(shared))))
        assertNull(engine.record(shared)?.asSingle())
        engine.drainQueue()
        assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(1)?.state)
        assertEquals(1, transfer.requests.size)
    }

    @Test
    fun removingOnePoolDuringTransferKeepsTheSharedTransferAndNotes() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transfer = FakeTransfer { _, part, _, progress ->
            part.writeBytes(validJpeg)
            progress(DownloadTransferProgress(4L, 8L, 0.5f, 100L))
            started.complete(Unit)
            release.await()
            DownloadTransferOutcome.Completed(part, part.length(), part.length())
        }
        val store = MemoryStore(emptyList())
        val engine = DownloadEngine(store, storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        engine.startPool(2, "Lake", listOf(shared))
        val queuedPath = requireNotNull(engine.record(shared)?.relativePath)
        val drain = launch(Dispatchers.IO) { engine.drainQueue() }
        withTimeout(3_000) { started.await() }
        store.offlineNotes["e621" to 12L] = "Translation"
        assertTrue(engine.delete(DownloadSelection.Pool(downloadKey(shared), 1)))
        val active = requireNotNull(engine.record(shared))
        assertEquals(DownloadState.DOWNLOADING, active.state)
        assertEquals(4L, active.bytesDownloaded)
        assertEquals(queuedPath, active.relativePath)
        assertEquals(100L, engine.speeds.value[active.key])
        assertEquals("Translation", store.offlineNotes["e621" to 12L])
        release.complete(Unit)
        withTimeout(3_000) { drain.join() }
        assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(2)?.state)
        assertEquals(1, transfer.requests.size)
    }

    @Test
    fun addingAndRemovingPoolWhileWaitingForRetryPreservesAttemptsAndPartialBytes() = runBlocking {
        val transfer = FakeTransfer { _, part, meta, _ ->
            part.writeBytes(byteArrayOf(1, 2, 3))
            writePartMetadata(meta, PartMetadata(etag = "retry", totalBytes = 100L))
            DownloadTransferOutcome.Failed(
                DownloadTransferError(DownloadFailureKind.RETRYABLE, "retry"), 3, 100,
            )
        }
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer, maxAutoRetries = 1)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        assertTrue(engine.drainQueue() is DownloadDrainResult.Retry)
        val waiting = requireNotNull(engine.record(shared))
        val part = storage.existingPartFileFor(waiting.location, requireNotNull(waiting.relativePath))
        engine.startPool(2, "Lake", listOf(shared))
        assertTrue(engine.cancel(DownloadSelection.Pool(downloadKey(shared), 1)))
        val retained = requireNotNull(engine.record(shared)?.inPool(2))
        assertEquals(DownloadPauseReason.WAITING_TO_RETRY, retained.pauseReason)
        assertEquals(3L, retained.bytesDownloaded)
        assertEquals(waiting.relativePath, retained.relativePath)
        assertTrue(part.isFile)
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
        assertEquals(DownloadState.FAILED, engine.record(shared)?.state)
        assertEquals(2, transfer.requests.size)
        assertEquals(1, engine.retryPoolFailed(Site.E621, 2))
        assertEquals(DownloadState.QUEUED, engine.record(shared)?.state)
    }

    @Test
    fun addingPoolToFailedPageKeepsFailureUntilRetriedFromEitherPool() = runBlocking {
        for (retryPool in listOf(1L, 2L)) {
            val transfer = FakeTransfer { _, part, _, _ ->
                if (part.exists()) {
                    part.writeBytes(validJpeg)
                    DownloadTransferOutcome.Completed(part, part.length(), part.length())
                } else {
                    part.writeBytes(byteArrayOf(1, 2, 3))
                    DownloadTransferOutcome.Failed(DownloadTransferError(DownloadFailureKind.RETRYABLE, "retry"), 3, 100)
                }
            }
            val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer, maxAutoRetries = 0)
            val shared = post(12)
            engine.startPool(1, "Forest", listOf(shared))
            engine.drainQueue()
            val failed = requireNotNull(engine.record(shared))
            engine.startPool(2, "Lake", listOf(shared))
            assertEquals(DownloadState.FAILED, engine.record(shared)?.state)
            assertEquals(failed.relativePath, engine.record(shared)?.relativePath)
            assertEquals(1, engine.retryPoolFailed(Site.E621, retryPool))
            engine.drainQueue()
            assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(1)?.state)
            assertEquals(DownloadState.DONE, engine.record(shared)?.inPool(2)?.state)
            assertEquals(2, transfer.requests.size)
            assertEquals(1, engine.deletePool(DownloadPoolKey(Site.E621, 1)))
            assertEquals(1, engine.deletePool(DownloadPoolKey(Site.E621, 2)))
        }
    }

    @Test
    fun lateCompletionAfterFinalRemovalCannotRecreateTheDownload() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transfer = FakeTransfer { _, part, _, _ ->
            part.writeBytes(validJpeg)
            entered.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            DownloadTransferOutcome.Completed(part, part.length(), part.length())
        }
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        val drain = launch(Dispatchers.IO) { engine.drainQueue() }
        withTimeout(3_000) { entered.await() }
        assertTrue(engine.delete(DownloadSelection.Pool(downloadKey(shared), 1)))
        release.complete(Unit)
        withTimeout(3_000) { drain.join() }
        assertNull(engine.record(shared))
        assertFalse(storage.isReadable(File(root(DownloadLocation.PRIVATE), "pools/e621_1_Forest/001_e621_12_artist.jpg").toURI().toString()))
    }

    @Test
    fun failedCompletionSaveRecoversPublishedUriAcrossProcessDeath() = runBlocking {
        for (location in listOf(DownloadLocation.PRIVATE, DownloadLocation.DOWNLOADS)) {
            val store = MemoryStore(emptyList(), DownloadPreferences(location = location))
            val transfer = FakeTransfer { _, part, _, _ ->
                part.writeBytes(validJpeg)
                store.rejectSave = true
                DownloadTransferOutcome.Completed(part, part.length(), part.length())
            }
            val engine = DownloadEngine(store, storage, transfer)
            val shared = post(12)
            engine.startPool(1, "Forest", listOf(shared))
            engine.startPool(2, "Lake", listOf(shared))
            assertTrue(engine.drainQueue() is DownloadDrainResult.Retry)
            val completed = requireNotNull(engine.localRecord(shared))
            assertTrue(storage.isReadable(completed.localUri))
            store.rejectSave = false
            val restarted = DownloadEngine(store, storage, transfer)
            restarted.initialize()
            assertEquals(completed.localUri, restarted.localRecord(shared)?.inPool(2)?.localUri)
            assertEquals(completed.localUri, restarted.localRecord(shared)?.inPool(1)?.localUri)
            assertEquals(DownloadDrainResult.Completed, restarted.drainQueue())
            assertEquals(1, transfer.requests.size)
        }
    }

    @Test
    fun rejectedSnapshotBeforeTransferLeavesQueuedWorkForRetry() = runBlocking {
        val store = MemoryStore(emptyList())
        val transfer = successfulTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        store.rejectSave = true
        assertTrue(engine.drainQueue() is DownloadDrainResult.Retry)
        assertTrue(transfer.requests.isEmpty())
        assertEquals(DownloadState.QUEUED, engine.record(shared)?.state)
        store.rejectSave = false
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
        assertEquals(DownloadState.DONE, engine.record(shared)?.state)
    }

    @Test
    fun failedSnapshotKeepsSelectionsMediaAndNotesUntilRemovalSucceeds() = runBlocking {
        val store = MemoryStore(emptyList())
        val transfer = successfulTransfer()
        val scheduler = RecordingScheduler()
        val engine = DownloadEngine(store, storage, transfer, scheduler)
        val shared = post(12)
        engine.startPool(1, "Forest", listOf(shared))
        engine.startPool(2, "Lake", listOf(shared, post(14)))
        engine.drainQueue()
        store.offlineNotes["e621" to 14L] = "Translation"
        val before = engine.records.value
        store.rejectSave = true
        assertEquals(0, engine.deletePool(DownloadPoolKey(Site.E621, 2)))
        assertFalse(engine.cancel(DownloadSelection.Pool(downloadKey(shared), 1)))
        assertFalse(engine.start(post(15)))
        assertEquals(PoolStartResult(0, 0), engine.startPool(3, "Hill", listOf(shared, post(16))))
        assertEquals(2, scheduler.scheduled.size)
        assertEquals(before, engine.records.value)
        assertEquals("Translation", store.offlineNotes["e621" to 14L])
        assertTrue(before.values.all { storage.isReadable(it.localUri) })

        store.rejectSave = false
        val restarted = DownloadEngine(store, storage, transfer)
        restarted.initialize()
        assertEquals(before, restarted.records.value)
        assertEquals(2, restarted.deletePool(DownloadPoolKey(Site.E621, 2)))
        assertTrue(store.offlineNotes.isEmpty())
        assertTrue(storage.isReadable(restarted.localRecord(shared)?.localUri))
        assertFalse(storage.isReadable(before.getValue(DownloadKey("e621", 14)).localUri))
    }

    @Test
    fun deletingPoolKeepsNonEmptyPoolFolder() = runBlocking {
        val memberFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", "one")
        val extraFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/notes.txt", "keep")
        val member = record(
            postId = 119,
            filename = "001_e621_119_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = memberFile.toURI().toString(),
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 0,
        )
        val engine = DownloadEngine(MemoryStore(listOf(member)), storage, FakeTransfer())

        engine.initialize()
        assertEquals(1, engine.deletePool(DownloadPoolKey(Site.E621, 48)))

        assertFalse(memberFile.exists())
        assertTrue(extraFile.isFile)
        assertTrue(File(root(DownloadLocation.DOWNLOADS), "pools/e621_48_Forest_Walk").isDirectory)
    }

    @Test
    fun deletingSinglePoolOrCancellingRemovesOnlyTargetOfflineNotes() = runBlocking {
        val targetFile = file(DownloadLocation.DOWNLOADS, "singles/e621_119.jpg", "one")
        val otherSiteFile = file(DownloadLocation.DOWNLOADS, "singles/blep_119.jpg", "blep")
        val target = record(
            postId = 119,
            filename = "e621_119.jpg",
            relativePath = "singles/e621_119.jpg",
            state = DownloadState.DONE,
            localUri = targetFile.toURI().toString(),
            artists = listOf("Artist"),
        )
        val otherSite = target.copy(site = "blep", filename = "blep_119.jpg", localUri = otherSiteFile.toURI().toString())
        val store = MemoryStore(listOf(target, otherSite))
        store.offlineNotes["e621" to 119L] = "[]"
        store.offlineNotes["blep" to 119L] = "[]"
        val engine = DownloadEngine(store, storage, FakeTransfer())

        engine.initialize()
        assertTrue(engine.delete(DownloadSelection.Single(DownloadKey("e621", 119))))
        assertEquals(setOf("blep" to 119L), store.offlineNotes.keys)
        assertFalse(targetFile.exists())
        assertTrue(otherSiteFile.isFile)
    }

    @Test
    fun retryPoolFailedRequeuesOnlyFailedRecordsForThatPoolAndClearsStaleState() = runBlocking {
        val doneFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", "done")
        val done = record(
            postId = 119,
            filename = "001_e621_119_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = doneFile.toURI().toString(),
            artists = listOf("Artist"),
            createdAt = 1L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 0,
        )
        val failed = record(
            postId = 120,
            filename = "002_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg",
            state = DownloadState.FAILED,
            localUri = "content://stale",
            artists = listOf("Artist"),
            createdAt = 2L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 1,
            downloadId = 77L,
            progress = 0.4f,
            bytesDownloaded = 40L,
            totalBytes = 100L,
            permissionDenied = true,
        )
        val otherPoolFailed = record(
            postId = 130,
            filename = "001_e621_130_artist.jpg",
            relativePath = "pools/e621_49_Other/001_e621_130_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 5L,
            poolId = 49L,
            poolName = "Other",
            poolPosition = 0,
        )
        val cleanup = RecordingLegacyCleanup()
        val scheduler = RecordingScheduler()
        val store = MemoryStore(listOf(done, failed, otherPoolFailed))
        val engine = DownloadEngine(store, storage, FakeTransfer(), scheduler = scheduler, legacyCleanup = cleanup)

        engine.initialize()
        val requeued = engine.retryPoolFailed(Site.E621, 48)

        assertEquals(1, requeued)
        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals(DownloadState.QUEUED, retried.state)
        assertNull(retried.downloadId)
        assertNull(retried.localUri)
        assertNull(retried.progress)
        assertFalse(retried.permissionDenied)
        assertTrue(cleanup.cancelled.isEmpty())
        assertEquals(done, engine.records.value.getValue(DownloadKey("e621", 119)))
        assertEquals(otherPoolFailed, engine.records.value.getValue(DownloadKey("e621", 130)))
        assertTrue(scheduler.scheduled.isNotEmpty())
    }

    @Test
    fun completedImageTriggersBackgroundOfflineNoteSyncWithoutBlockingDoneStatus() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.PRIVATE, saveNotes = true))
        val notesStore = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(notesStore, Site.E621, now = { 20L })
        val completedCallbacks = mutableListOf<DownloadRecord>()
        lateinit var engine: DownloadEngine
        val notesCoordinator = OfflineNotesCoordinator(
            site = Site.E621,
            repository = repository,
            scope = this,
            loadNotes = {
                listOf(Note(1, 119, 10, 10, 20, 20, true, "translated"))
            },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata -> engine.updatePostMetadata(DownloadKey(Site.E621.id, id), metadata) },
            saveNotesEnabled = { true },
        )
        val transfer = FakeTransfer { _, partFile, _, _ ->
            partFile.writeBytes(validJpeg)
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        val noteJobs = mutableListOf<kotlinx.coroutines.Job>()
        engine = DownloadEngine(
            store = store,
            storage = storage,
            transfer = transfer,
            onDownloadCompleted = { completed ->
                completedCallbacks += completed
                notesCoordinator.syncCompleted(completed)?.let(noteJobs::add)
            },
        )
        val imagePost = post(119, width = 400, height = 300, hasNotes = true)
        val videoPost = post(120, ext = "webm", width = 400, height = 300, hasNotes = true)
        assertTrue(engine.start(imagePost))
        assertTrue(engine.start(videoPost))

        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
        noteJobs.forEach { it.join() }

        assertEquals(listOf(119L), completedCallbacks.map { it.postId })
        assertEquals(DownloadState.DONE, engine.record(imagePost)?.state)
        assertEquals(DownloadState.DONE, engine.record(videoPost)?.state)
        assertNotNull(repository.load(119))
        assertNull(repository.load(120))
    }

    @Test
    fun backgroundOfflineNoteFailureNeverRollsBackCompletedMediaDownload() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS, saveNotes = true))
        val notesStore = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(notesStore, Site.E621)
        lateinit var engine: DownloadEngine
        val coordinator = OfflineNotesCoordinator(
            site = Site.E621,
            repository = repository,
            scope = this,
            loadNotes = { throw IOException("notes endpoint unavailable") },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata -> engine.updatePostMetadata(DownloadKey(Site.E621.id, id), metadata) },
            saveNotesEnabled = { true },
        )
        val noteJobs = mutableListOf<kotlinx.coroutines.Job>()
        val transfer = FakeTransfer { _, partFile, _, _ ->
            partFile.writeBytes(validJpeg)
            DownloadTransferOutcome.Completed(partFile, validJpeg.size.toLong(), validJpeg.size.toLong())
        }
        engine = DownloadEngine(
            store = store,
            storage = storage,
            transfer = transfer,
            onDownloadCompleted = { completed ->
                coordinator.syncCompleted(completed)?.let(noteJobs::add)
            },
        )
        val post = post(119, width = 400, height = 300, hasNotes = true)
        assertTrue(engine.start(post))

        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
        noteJobs.forEach { it.join() }

        val completed = requireNotNull(engine.record(post))
        assertEquals(DownloadState.DONE, completed.state)
        assertEquals(400, completed.width)
        assertEquals(300, completed.height)
        assertEquals(true, completed.hasNotes)
        assertEquals(listOf(completed), store.load())
        assertNull(repository.load(119))
        assertTrue(notesStore.rows.isEmpty())
    }

    @Test
    fun deletingDownloadDuringNoteFetchPreventsOrphanOfflineNotes() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val engine = DownloadEngine(store, storage, FakeTransfer())
        val post = post(119, width = 400, height = 300, hasNotes = true)
        assertTrue(engine.start(post))
        val notesStore = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(notesStore, Site.E621, now = { 25L })
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val coordinator = OfflineNotesCoordinator(
            site = Site.E621,
            repository = repository,
            scope = this,
            loadNotes = {
                fetchStarted.complete(Unit)
                releaseFetch.await()
                listOf(Note(id = 1, postId = 119, x = 10, y = 10, width = 20, height = 20, isActive = true, body = "translation"))
            },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata -> engine.updatePostMetadata(DownloadKey(Site.E621.id, id), metadata) },
            saveNotesEnabled = { true },
        )

        val job = coordinator.scheduleDownload(listOf(post))!!
        fetchStarted.await()
        assertTrue(engine.delete(DownloadSelection.Single(DownloadKey(Site.E621.id, 119))))
        releaseFetch.complete(Unit)
        job.join()

        assertNull(engine.record(post))
        assertNull(repository.load(119))
        assertTrue(notesStore.rows.isEmpty())
    }

    @Test
    fun offlineNotesStayInRoomWithoutSidecarsAndExportsRemainMediaOnly() = runBlocking {
        val path = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "private page")
        val record = record(
            postId = 119,
            filename = source.name,
            relativePath = path,
            state = DownloadState.DONE,
            localUri = source.toURI().toString(),
            artists = listOf("Artist"),
            location = DownloadLocation.PRIVATE,
            poolId = 48,
            poolName = "Forest Walk",
            poolPosition = 0,
        ).copy(width = 400, height = 400, hasNotes = true)
        val engine = DownloadEngine(MemoryStore(listOf(record)), storage, FakeTransfer())
        engine.initialize()
        val notesStore = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(notesStore, Site.E621, now = { 20L })
        val coordinator = OfflineNotesCoordinator(
            site = Site.E621,
            repository = repository,
            scope = this,
            loadNotes = { listOf(Note(1, 119, 10, 10, 20, 20, true, "translation")) },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata -> engine.updatePostMetadata(DownloadKey("e621", id), metadata) },
            saveNotesEnabled = { true },
        )

        assertEquals(OfflineNotesRefreshResult(updated = 1), coordinator.refreshSingle(119))
        assertEquals(setOf("e621" to 119L), notesStore.rows.keys)
        assertEquals(setOf(path), filesUnder(DownloadLocation.PRIVATE))

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(DownloadSelection.Pool(record.key, 48)))
        assertEquals(setOf(path), filesUnder(DownloadLocation.DOWNLOADS))
        assertEquals("private page", File(root(DownloadLocation.DOWNLOADS), path).readText())
        assertTrue(filesUnder(DownloadLocation.PRIVATE).none { it.endsWith(".json") || it.contains(".notes") })
        assertTrue(filesUnder(DownloadLocation.DOWNLOADS).none { it.endsWith(".json") || it.contains(".notes") })
    }

    private fun filesUnder(location: DownloadLocation): Set<String> {
        val base = root(location)
        return base.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(base).invariantSeparatorsPath }
            .toSet()
    }

    @Test
    fun cancellingDrainQueueCleansUpActiveJobWithNonCancellable() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val started = CompletableDeferred<Unit>()
        val transfer = FakeTransfer { _, partFile, _, _ ->
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        val engine = DownloadEngine(store = store, storage = storage, transfer = transfer)
        val item = post(301)
        assertTrue(engine.start(item))

        val drainJob = launch { engine.drainQueue() }
        withTimeout(2_000) { started.await() }
        drainJob.cancel()
        drainJob.join()

        // After cancellation cleanup, deleting or re-queueing the item must not hang.
        assertTrue(engine.cancel(DownloadSelection.Single(DownloadKey(Site.E621.id, 301L))))
        assertEquals(DownloadDrainResult.Completed, engine.drainQueue())
    }

    private fun root(location: DownloadLocation): File = roots.getValue(location)

    private fun file(location: DownloadLocation, relativePath: String, content: String): File {
        val file = File(root(location), relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content)
        return file
    }

    private fun record(
        postId: Long,
        filename: String,
        relativePath: String?,
        state: DownloadState,
        localUri: String?,
        artists: List<String>,
        createdAt: Long = 0L,
        poolId: Long? = null,
        poolName: String? = null,
        poolPosition: Int? = null,
        downloadId: Long? = null,
        progress: Float? = null,
        bytesDownloaded: Long = 0L,
        totalBytes: Long = -1L,
        permissionDenied: Boolean = false,
        location: DownloadLocation = DownloadLocation.DOWNLOADS,
    ) = DownloadRecord(
        site = "e621",
        postId = postId,
        filename = filename,
        mime = "image/jpeg",
        sourceUrl = "https://static.example.org/$postId.jpg",
        artists = artists,
        ext = "jpg",
        location = location,
        state = state,
        progress = progress,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        downloadId = downloadId,
        localUri = localUri,
        relativePath = relativePath,
        permissionDenied = permissionDenied,
        createdAt = createdAt,
        updatedAt = createdAt,
        poolId = poolId,
        poolName = poolName,
        poolPosition = poolPosition,
    )

    private fun post(
        id: Long,
        ext: String = "jpg",
        width: Int = 100,
        height: Int = 100,
        hasNotes: Boolean = false,
    ) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://static.example.org/$id.$ext",
        video = "",
        ext = ext,
        width = width,
        height = height,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = listOf("Artist"),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
        hasNotes = hasNotes,
    )

    private class MemoryStore(
        initial: List<DownloadRecord>,
        initialPreferences: DownloadPreferences = DownloadPreferences(),
    ) : DownloadStore {
        private val records = LinkedHashMap<DownloadKey, DownloadRecord>().apply {
            initial.forEach { put(it.key, it) }
        }
        private var preferences = initialPreferences
        val offlineNotes = linkedMapOf<Pair<String, Long>, String>()
        var rejectSave = false
        var failLoadPreferences = false

        override suspend fun load(): List<DownloadRecord> = records.values.toList()

        override suspend fun save(records: List<DownloadRecord>, removedNotes: Collection<DownloadKey>): Boolean {
            if (rejectSave) return false
            this.records.clear()
            records.forEach { this.records[it.key] = it }
            removedNotes.forEach { offlineNotes.remove(it.site to it.postId) }
            return true
        }

        override suspend fun loadPreferences(): DownloadPreferences {
            if (failLoadPreferences) throw IOException("preferences unreadable")
            return preferences
        }

        override suspend fun savePreferences(preferences: DownloadPreferences) {
            this.preferences = preferences
        }
    }

    private class RecordingScheduler(
        private val onSchedule: suspend (Boolean) -> Unit = {},
        private val onReschedule: suspend (Boolean) -> Unit = {},
    ) : DownloadScheduler {
        val scheduled = CopyOnWriteArrayList<Boolean>()
        val rescheduled = CopyOnWriteArrayList<Boolean>()

        override suspend fun schedule(wifiOnly: Boolean) {
            scheduled += wifiOnly
            onSchedule(wifiOnly)
        }

        override suspend fun reschedule(wifiOnly: Boolean) {
            rescheduled += wifiOnly
            onReschedule(wifiOnly)
        }
    }

    private class RecordingLegacyCleanup : LegacyDownloadCleanup {
        val cancelled = CopyOnWriteArrayList<Long>()

        override fun cancel(id: Long) {
            cancelled += id
        }
    }

    private fun successfulTransfer() = FakeTransfer { _, part, _, _ ->
        part.writeBytes(validJpeg)
        DownloadTransferOutcome.Completed(part, part.length(), part.length())
    }

    private class FakeTransfer(
        private val handler: suspend (
            request: DownloadTransferRequest,
            partFile: File,
            metaFile: File,
            onProgress: (DownloadTransferProgress) -> Unit,
        ) -> DownloadTransferOutcome = { _, partFile, _, _ ->
            DownloadTransferOutcome.Completed(partFile, partFile.length(), partFile.length())
        },
    ) : DownloadTransfer {
        val requests = CopyOnWriteArrayList<DownloadTransferRequest>()

        override suspend fun download(
            request: DownloadTransferRequest,
            partFile: File,
            metaFile: File,
            isValidHeader: (File) -> Boolean,
            onProgress: (DownloadTransferProgress) -> Unit,
        ): DownloadTransferOutcome {
            requests += request
            return handler(request, partFile, metaFile, onProgress)
        }
    }
}
