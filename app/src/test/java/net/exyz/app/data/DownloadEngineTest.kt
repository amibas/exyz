package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DownloadEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var roots: Map<DownloadLocation, File>
    private lateinit var storage: LocalDownloadStorage

    @Before
    fun setUp() {
        roots = DownloadLocation.entries.associateWith { location ->
            File(temp.newFolder(location.name), "Exyz")
        }
        storage = LocalDownloadStorage(roots)
    }

    @Test
    fun pausedTransferSurfacesPauseReasonClearsSpeedAndRecoversOnResume() = runBlocking {
        var now = 1_000L
        val record = record(
            postId = 150,
            filename = "e621_150_artist.jpg",
            relativePath = "singles/e621_150_artist.jpg",
            state = DownloadState.DOWNLOADING,
            localUri = null,
            artists = listOf("Artist"),
            downloadId = 55L,
            location = DownloadLocation.PRIVATE,
        )
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(listOf(record)), storage, transfer, clock = { now })

        // First active sample establishes baseline, second produces positive speed.
        transfer.snapshots = mapOf(
            55L to DownloadTransferSnapshot(
                55L, DownloadTransferStatus.ACTIVE, null, null, null, null,
                100_000L, 1_000_000L, 0.10f, pauseReason = null,
            ),
        )
        engine.sync(activeOnly = true)
        now += 1_000L
        transfer.snapshots = mapOf(
            55L to DownloadTransferSnapshot(
                55L, DownloadTransferStatus.ACTIVE, null, null, null, null,
                400_000L, 1_000_000L, 0.40f, pauseReason = null,
            ),
        )
        engine.sync(activeOnly = true)
        assertNull(engine.records.value[record.key]?.pauseReason)
        assertTrue((engine.speeds.value[record.key] ?: 0L) > 0L)

        // System pauses download waiting to retry -> pauseReason exposed and speed cleared.
        now += 1_000L
        transfer.snapshots = mapOf(
            55L to DownloadTransferSnapshot(
                55L, DownloadTransferStatus.ACTIVE, null, null, null, null,
                400_000L, 1_000_000L, 0.40f, pauseReason = DownloadPauseReason.WAITING_TO_RETRY,
            ),
        )
        engine.sync(activeOnly = true)
        assertEquals(DownloadPauseReason.WAITING_TO_RETRY, engine.records.value[record.key]?.pauseReason)
        assertEquals(0L, engine.speeds.value[record.key] ?: 0L)

        // Resuming clears pauseReason and reports progress again.
        now += 1_000L
        transfer.snapshots = mapOf(
            55L to DownloadTransferSnapshot(
                55L, DownloadTransferStatus.ACTIVE, null, null, null, null,
                800_000L, 1_000_000L, 0.80f, pauseReason = null,
            ),
        )
        engine.sync(activeOnly = true)
        assertNull(engine.records.value[record.key]?.pauseReason)
        assertEquals(0.80f, engine.records.value[record.key]?.progress)
    }

    @Test
    fun downloadPauseReasonMapsAndroidDownloadManagerStatusAndReason() {
        assertEquals(
            DownloadPauseReason.WAITING_TO_RETRY,
            downloadPauseReason(
                android.app.DownloadManager.STATUS_PAUSED,
                android.app.DownloadManager.PAUSED_WAITING_TO_RETRY,
            ),
        )
        assertEquals(
            DownloadPauseReason.WAITING_FOR_NETWORK,
            downloadPauseReason(
                android.app.DownloadManager.STATUS_PAUSED,
                android.app.DownloadManager.PAUSED_WAITING_FOR_NETWORK,
            ),
        )
        assertEquals(
            DownloadPauseReason.QUEUED_FOR_WIFI,
            downloadPauseReason(
                android.app.DownloadManager.STATUS_PAUSED,
                android.app.DownloadManager.PAUSED_QUEUED_FOR_WIFI,
            ),
        )
        assertEquals(
            DownloadPauseReason.PAUSED,
            downloadPauseReason(
                android.app.DownloadManager.STATUS_PAUSED,
                android.app.DownloadManager.PAUSED_UNKNOWN,
            ),
        )
        assertNull(
            downloadPauseReason(
                android.app.DownloadManager.STATUS_RUNNING,
                android.app.DownloadManager.PAUSED_WAITING_TO_RETRY,
            ),
        )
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

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(record.key))

        val exported = File(root(DownloadLocation.DOWNLOADS), "singles/e621_119_artist.jpg")
        assertEquals("private single", exported.readText())
        assertEquals("private single", source.readText())
        assertEquals(record, engine.records.value[record.key])
        assertEquals(listOf(record), store.load())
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
                localUri = second.toURI().toString(), poolPosition = 1,
            ),
            firstRecord.copy(postId = 121, state = DownloadState.QUEUED, localUri = null, poolPosition = 2),
            firstRecord.copy(postId = 122, location = DownloadLocation.PICTURES, poolPosition = 3),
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
            postId = 120, filename = "002_e621_120_artist.jpg", relativePath = null, poolPosition = 1,
            localUri = File(source.parentFile, "002_e621_120_artist.jpg").toURI().toString(),
        )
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
    fun exportingAPoolMemberLeavesExistingPublicFilesAndOtherMembersAlone() = runBlocking {
        val directory = "pools/e621_48_Forest_Walk"
        val path = "$directory/001_e621_119_artist.jpg"
        val otherPath = "$directory/002_e621_120_artist.jpg"
        val source = file(DownloadLocation.PRIVATE, path, "private first page")
        val otherSource = file(DownloadLocation.PRIVATE, otherPath, "private second page")
        val existing = file(DownloadLocation.DOWNLOADS, path, "previous public file")
        val first = record(
            postId = 119, filename = source.name, relativePath = path, state = DownloadState.DONE,
            localUri = source.toURI().toString(), artists = listOf("Artist"), location = DownloadLocation.PRIVATE,
            poolId = 48, poolName = "Forest Walk", poolPosition = 0,
        )
        val second = first.copy(
            postId = 120, filename = otherSource.name, relativePath = otherPath, poolPosition = 1,
            localUri = otherSource.toURI().toString(),
        )
        val store = MemoryStore(listOf(first, second))
        val engine = DownloadEngine(store, storage, FakeTransfer())

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(first.key))

        val publicDirectory = File(root(DownloadLocation.DOWNLOADS), directory)
        assertEquals(setOf("previous public file", "private first page"), publicDirectory.listFiles()!!.map { it.readText() }.toSet())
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

        assertEquals(DownloadExportResult.PermissionDenied, engine.exportDownload(record.key))
        granted = true
        assertEquals(DownloadExportResult.Copies(exported = 0, failed = 1), engine.exportDownload(record.key))

        assertEquals("existing public file", blockedDirectory.readText())
        assertEquals("private single", source.readText())
        assertEquals(listOf(record), store.load())
    }

    @Test
    fun newSingleDownloadsUseTheSinglesLayoutWithoutTheLegacyPrefix() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)

        assertTrue(engine.start(post(119)))

        val record = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals("e621_119_artist.jpg", record.filename)
        assertEquals("singles/e621_119_artist.jpg", record.relativePath)
        assertEquals(DownloadState.DOWNLOADING, record.state)
        assertEquals(DownloadLocation.DOWNLOADS, record.location)
        assertEquals("singles/e621_119_artist.jpg", transfer.requests.single().relativePath)
        assertTrue(File(root(DownloadLocation.DOWNLOADS), "singles").isDirectory)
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
        assertEquals(2, engine.startPool(48, "Forest Walk", listOf(first, second)))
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
        engine.cancel(failed.key)
        assertTrue(engine.start(refreshed))
        val restarted = engine.records.value.getValue(failed.key)
        assertEquals(1024, restarted.width)
        assertEquals(768, restarted.height)
        assertEquals(false, restarted.hasNotes)
    }

    @Test
    fun defaultLocationPreparesPrivateDirectoryAndMarkerBeforeEnqueueing() = runBlocking {
        val privateRoot = root(DownloadLocation.PRIVATE)
        val transfer = FakeTransfer(onEnqueue = {
            assertTrue(File(privateRoot, "_staging").isDirectory)
            assertTrue(File(privateRoot, ".nomedia").isFile)
        })
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)

        assertTrue(engine.start(post(119)))

        val record = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals(DownloadLocation.PRIVATE, record.location)
        assertEquals("singles/e621_119_artist.jpg", record.relativePath)
        assertEquals(DownloadLocation.PRIVATE, transfer.requests.single().location)
        assertFalse(File(root(DownloadLocation.DOWNLOADS), ".nomedia").exists())
    }

    @Test
    fun completedPrivateSingleIsDetachedFromDownloadManager() = runBlocking {
        val store = MemoryStore(emptyList())
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        val post = post(119)

        assertTrue(engine.start(post))
        val inProgress = requireNotNull(engine.record(post))
        val stagePath = transfer.requests.single().relativePath
        assertTrue(stagePath.startsWith("_staging/") && stagePath.endsWith(".part"))
        val staged = File(root(DownloadLocation.PRIVATE), stagePath)
        val image = byteArrayOf(-1, -40, -1, 1, 2, 3)
        staged.writeBytes(image)
        transfer.complete(requireNotNull(inProgress.downloadId), staged, reportUri = false)

        engine.sync()

        val target = File(root(DownloadLocation.PRIVATE), "singles/e621_119_artist.jpg")
        val completed = requireNotNull(engine.record(post))
        assertEquals(DownloadState.DONE, completed.state)
        assertNull(completed.downloadId)
        assertEquals(target.toURI().toString(), completed.localUri)
        assertEquals(listOf(inProgress.downloadId), transfer.removed)
        assertFalse(staged.exists())
        assertTrue(image.contentEquals(target.readBytes()))
        assertEquals(listOf(completed), store.load())

        engine.sync()
        assertEquals(completed, engine.record(post))
    }

    @Test
    fun activeSingleCompletesInThePoolFolderForEitherDownloadLocation() = runBlocking {
        for (location in listOf(DownloadLocation.PRIVATE, DownloadLocation.DOWNLOADS)) {
            val store = MemoryStore(emptyList(), DownloadPreferences(location = location))
            val transfer = FakeTransfer()
            val engine = DownloadEngine(store, storage, transfer)
            val post = post(119)
            assertTrue(engine.start(post))
            val id = requireNotNull(engine.record(post)?.downloadId)
            val original = File(root(location), transfer.requests.single().relativePath)
            transfer.snapshots = mapOf(id to snapshot(id, DownloadTransferStatus.ACTIVE))

            assertEquals(0, engine.startPool(48, "Forest Walk", listOf(post)))
            assertEquals(48L, engine.record(post)?.poolId)
            original.writeBytes(byteArrayOf(-1, -40, -1, 1, 2, 3))
            transfer.complete(id, original)
            engine.sync()
            engine.sync()

            val completed = requireNotNull(engine.record(post))
            val relativePath = "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg"
            val target = File(root(location), relativePath)
            assertEquals(DownloadState.DONE, completed.state)
            assertEquals("001_e621_119_artist.jpg", completed.filename)
            assertEquals(relativePath, completed.relativePath)
            assertEquals(target.toURI().toString(), completed.localUri)
            assertNull(completed.downloadId)
            assertEquals(listOf(id), transfer.removed)
            assertTrue(target.isFile)
            assertFalse(original.exists())
            assertFalse(File(root(location), "singles/e621_119_artist.jpg").exists())
        }
    }

    @Test
    fun missingOrInvalidPrivateStagingFileFailsAndDetachesTheTransfer() = runBlocking {
        for (hasInvalidBody in listOf(false, true)) {
            val transfer = FakeTransfer()
            val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
            val post = post(119)
            assertTrue(engine.start(post))
            val id = requireNotNull(engine.record(post)?.downloadId)
            val staged = File(root(DownloadLocation.PRIVATE), transfer.requests.single().relativePath)
            if (hasInvalidBody) staged.writeText("not an image")
            transfer.complete(id, staged)

            engine.sync()

            val failed = requireNotNull(engine.record(post))
            assertEquals(DownloadState.FAILED, failed.state)
            assertNull(failed.downloadId)
            assertNull(failed.localUri)
            assertEquals(listOf(id), transfer.removed)
            assertFalse(staged.exists())
        }
    }

    @Test
    fun privateRelocationFailureCleansUpTheStagedFileAndTransfer() = runBlocking {
        val unavailableStorage = object : LocalDownloadStorage(roots) {
            override fun moveFile(source: File, target: File) = false
            override fun copyVerifyDelete(source: File, target: File) = false
        }
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), unavailableStorage, transfer)
        val post = post(119)
        assertTrue(engine.start(post))
        val id = requireNotNull(engine.record(post)?.downloadId)
        val staged = File(root(DownloadLocation.PRIVATE), transfer.requests.single().relativePath)
        staged.writeBytes(byteArrayOf(-1, -40, -1, 1, 2, 3))
        transfer.complete(id, staged)

        engine.sync()

        assertEquals(DownloadState.FAILED, engine.record(post)?.state)
        assertNull(engine.record(post)?.downloadId)
        assertEquals(listOf(id), transfer.removed)
        assertFalse(staged.exists())
    }

    @Test
    fun aPrivateTransferAlreadyRegisteredAtItsFinalPathIsDetachedWithoutDeletingTheFile() = runBlocking {
        val record = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = null,
            artists = listOf("Artist"),
            downloadId = 1L,
            location = DownloadLocation.PRIVATE,
        )
        val target = File(root(DownloadLocation.PRIVATE), requireNotNull(record.relativePath))
        requireNotNull(target.parentFile).mkdirs()
        val image = byteArrayOf(-1, -40, -1, 1, 2, 3)
        target.writeBytes(image)
        val transfer = FakeTransfer()
        transfer.complete(1L, target)
        val engine = DownloadEngine(MemoryStore(listOf(record)), storage, transfer)

        engine.initialize()
        engine.sync()

        val completed = engine.records.value.getValue(record.key)
        assertEquals(DownloadState.DONE, completed.state)
        assertNull(completed.downloadId)
        assertEquals(target.toURI().toString(), completed.localUri)
        assertEquals(listOf(1L), transfer.removed)
        assertTrue(image.contentEquals(target.readBytes()))
    }

    @Test
    fun cancellingDeletingOrRetryingAPrivateTransferCleansUpItsPartialFile() = runBlocking {
        val operations: List<suspend (DownloadEngine, DownloadKey) -> Boolean> =
            listOf(DownloadEngine::cancel, DownloadEngine::delete, DownloadEngine::retry)
        for (operation in operations) {
            val transfer = FakeTransfer()
            val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)
            val post = post(119)
            assertTrue(engine.start(post))
            val record = requireNotNull(engine.record(post))
            val staged = File(root(DownloadLocation.PRIVATE), transfer.requests.single().relativePath)
            staged.writeText("partial bytes")

            assertTrue(operation(engine, record.key))

            assertEquals(listOf(record.downloadId), transfer.removed)
            assertFalse(staged.exists())
            if (operation == DownloadEngine::retry) {
                assertEquals(2, transfer.requests.size)
                assertTrue(transfer.requests.last().relativePath != transfer.requests.first().relativePath)
                assertEquals(DownloadState.DOWNLOADING, engine.record(post)?.state)
            } else {
                assertEquals(1, transfer.requests.size)
                assertNull(engine.record(post))
            }
        }
    }

    @Test
    fun privateDownloadFailsBeforeEnqueueingWhenTheMarkerCannotBeCreated() = runBlocking {
        assertTrue(File(root(DownloadLocation.PRIVATE), ".nomedia").mkdirs())
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(emptyList()), storage, transfer)

        assertFalse(engine.start(post(119)))

        assertEquals(DownloadState.FAILED, engine.records.value.getValue(DownloadKey("e621", 119)).state)
        assertTrue(transfer.requests.isEmpty())
    }

    @Test
    fun poolPermissionChecksUseSavedLocationsAndTheDefaultForNewPostsOnApi28() = runBlocking {
        val publicRecord = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
        )
        val privateRecord = publicRecord.copy(
            postId = 120,
            filename = "e621_120_artist.jpg",
            relativePath = "singles/e621_120_artist.jpg",
            sourceUrl = "https://static.example.org/120.jpg",
            location = DownloadLocation.PRIVATE,
        )
        val transfer = FakeTransfer()
        val engine = DownloadEngine(
            MemoryStore(listOf(publicRecord, privateRecord)),
            storage,
            transfer,
            permissionRequired = { requiresLegacyStoragePermission(it, sdkInt = 28) { false } },
        )

        assertFalse(engine.poolNeedsStoragePermission(listOf(post(120), post(121))))
        assertTrue(engine.poolNeedsStoragePermission(listOf(post(119), post(120))))
        engine.updateSettings(DownloadPreferences(location = DownloadLocation.PICTURES))
        assertFalse(engine.poolNeedsStoragePermission(listOf(post(120))))
        assertTrue(engine.poolNeedsStoragePermission(listOf(post(120), post(121))))

        assertEquals(1, engine.startPool(48, "Forest Walk", listOf(post(119), post(120), post(121))))
        assertTrue(engine.records.value.getValue(publicRecord.key).permissionDenied)
        assertTrue(engine.records.value.getValue(DownloadKey("e621", 121)).permissionDenied)
        assertEquals(DownloadLocation.PRIVATE, transfer.requests.single().location)
    }

    @Test
    fun applyingBackupPreferencesChangesTheNextTransferWithoutRestartingTheEngine() = runBlocking {
        val store = MemoryStore(emptyList())
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        engine.initialize()

        val backup = BackupSettings.fromAppSettings(AppSettings(downloadPreferences = DownloadPreferences(
            maxConcurrent = 1, location = DownloadLocation.PICTURES, wifiOnly = true,
            showNotification = false, saveNotes = false,
        )))
        val restored = checkNotNull(decodeBackup(encodeBackup(BackupPayload(1, BackupSnapshot(settings = backup)))).snapshot.settings)
        engine.updateSettings(restored.applyTo(AppSettings()).downloadPreferences)
        assertEquals(2, engine.startPool(48, "Forest Walk", listOf(post(119), post(120))))

        val request = transfer.requests.single()
        assertEquals(DownloadLocation.PICTURES, request.location)
        assertTrue(request.wifiOnly)
        assertFalse(request.showNotification)
        assertFalse(store.loadPreferences().saveNotes)
        assertEquals(DownloadState.QUEUED, engine.record(120, Site.E621)?.state)
    }

    @Test
    fun completedSingleIsRelocatedIntoItsPoolFolderWithPageIndex() = runBlocking {
        val oldFile = file(DownloadLocation.DOWNLOADS, "singles/e621_119_artist.jpg", "image-bytes")
        val completed = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = oldFile.toURI().toString(),
            artists = listOf("Artist"),
        )
        val store = MemoryStore(listOf(completed), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)

        engine.initialize()
        val queued = engine.startPool(48, "Forest Walk", listOf(post(119), post(120)))
        assertEquals(1, queued)

        val moved = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals(DownloadState.DONE, moved.state)
        assertEquals("001_e621_119_artist.jpg", moved.filename)
        assertEquals("pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", moved.relativePath)
        assertEquals(48L, moved.poolId)
        assertEquals("Forest Walk", moved.poolName)
        assertEquals(0, moved.poolPosition)
        assertFalse(oldFile.exists())
        val target = File(root(DownloadLocation.DOWNLOADS), "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg")
        assertTrue(target.isFile)
        assertEquals("image-bytes", target.readText())
        assertEquals(target.toURI().toString(), moved.localUri)

        val other = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals("pools/e621_48_Forest_Walk/002_e621_120_artist.jpg", other.relativePath)
        assertEquals("pools/e621_48_Forest_Walk/002_e621_120_artist.jpg", transfer.requests.single().relativePath)
    }

    @Test
    fun relocationFallsBackToCopyVerifyDeleteWhenMoveFails() = runBlocking {
        val copyOnlyStorage = object : LocalDownloadStorage(roots) {
            override fun moveFile(source: File, target: File): Boolean = false
        }
        val oldFile = file(DownloadLocation.DOWNLOADS, "singles/e621_119_artist.jpg", "image-bytes")
        val completed = record(
            postId = 119,
            filename = "e621_119_artist.jpg",
            relativePath = "singles/e621_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = oldFile.toURI().toString(),
            artists = listOf("Artist"),
        )
        val store = MemoryStore(listOf(completed))
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, copyOnlyStorage, transfer)

        engine.initialize()
        engine.startPool(48, "Forest Walk", listOf(post(119)))

        val moved = engine.records.value.getValue(DownloadKey("e621", 119))
        val target = File(root(DownloadLocation.DOWNLOADS), "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg")
        assertFalse(oldFile.exists())
        assertTrue(target.isFile)
        assertEquals("image-bytes", target.readText())
        assertEquals(target.toURI().toString(), moved.localUri)
        assertEquals("pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", moved.relativePath)
        assertEquals("001_e621_119_artist.jpg", moved.filename)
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
        val store = MemoryStore(listOf(legacyDone, legacyFailed))
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)

        engine.initialize()
        val kept = engine.records.value.getValue(DownloadKey("e621", 119))
        assertEquals("exyz_e621_119.jpg", kept.filename)
        assertNull(kept.relativePath)
        assertTrue(legacyDoneFile.isFile)
        assertTrue(storage.isReadable(kept.localUri))

        assertTrue(engine.retry(DownloadKey("e621", 120)))
        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals("e621_120.jpg", retried.filename)
        assertEquals("singles/e621_120.jpg", retried.relativePath)
        assertEquals(DownloadState.DOWNLOADING, retried.state)
        assertEquals("singles/e621_120.jpg", transfer.requests.single().relativePath)

        assertEquals(kept, engine.records.value.getValue(DownloadKey("e621", 119)))
        assertTrue(legacyDoneFile.isFile)

        assertTrue(engine.delete(DownloadKey("e621", 119)))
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
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(listOf(legacyFailed)), storage, transfer)

        engine.initialize()
        assertTrue(engine.retry(DownloadKey("e621", 120)))

        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals("002_e621_120_artist.jpg", retried.filename)
        assertEquals("pools/e621_48_森林_散步/002_e621_120_artist.jpg", retried.relativePath)
        assertEquals(DownloadState.DOWNLOADING, retried.state)
        assertEquals("pools/e621_48_森林_散步/002_e621_120_artist.jpg", transfer.requests.single().relativePath)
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
        val poolSecond = record(
            postId = 120,
            filename = "002_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg",
            state = DownloadState.DONE,
            localUri = secondFile.toURI().toString(),
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 1,
        )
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
        val deleted = engine.deletePool(DownloadPoolKey(Site.E621, 48))

        assertEquals(2, deleted)
        assertNull(engine.records.value[DownloadKey("e621", 119)])
        assertNull(engine.records.value[DownloadKey("e621", 120)])
        assertFalse(firstFile.exists())
        assertFalse(secondFile.exists())
        assertFalse(File(root(DownloadLocation.DOWNLOADS), "pools/e621_48_Forest_Walk").exists())
        assertTrue(singleFile.isFile)
        assertTrue(engine.records.value.containsKey(DownloadKey("e621", 121)))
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
    fun deletingSingleDownloadRemovesOnlyItsOfflineNotes() = runBlocking {
        val targetFile = file(DownloadLocation.DOWNLOADS, "singles/e621_119.jpg", "one")
        val unrelatedFile = file(DownloadLocation.DOWNLOADS, "singles/e621_120.jpg", "other")
        val otherSiteFile = file(DownloadLocation.DOWNLOADS, "singles/blep_119.jpg", "blep")
        val target = record(
            postId = 119,
            filename = "e621_119.jpg",
            relativePath = "singles/e621_119.jpg",
            state = DownloadState.DONE,
            localUri = targetFile.toURI().toString(),
            artists = listOf("Artist"),
        )
        val unrelated = record(
            postId = 120,
            filename = "e621_120.jpg",
            relativePath = "singles/e621_120.jpg",
            state = DownloadState.DONE,
            localUri = unrelatedFile.toURI().toString(),
            artists = listOf("Artist"),
        )
        val otherSite = record(
            postId = 119,
            filename = "blep_119.jpg",
            relativePath = "singles/blep_119.jpg",
            state = DownloadState.DONE,
            localUri = otherSiteFile.toURI().toString(),
            artists = listOf("Artist"),
        ).copy(site = "blep")
        val store = MemoryStore(listOf(target, unrelated, otherSite))
        store.offlineNotes["e621" to 119L] = "[]"
        store.offlineNotes["e621" to 120L] = "[]"
        store.offlineNotes["blep" to 119L] = "[]"
        val engine = DownloadEngine(store, storage, FakeTransfer())

        engine.initialize()
        assertTrue(engine.delete(DownloadKey("e621", 119)))

        assertEquals(setOf("e621" to 120L, "blep" to 119L), store.offlineNotes.keys)
        assertFalse(targetFile.exists())
        assertTrue(unrelatedFile.isFile)
        assertTrue(otherSiteFile.isFile)
    }

    @Test
    fun deletingPoolRemovesMemberOfflineNotesWithoutTouchingSinglesOrOtherSites() = runBlocking {
        val firstFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg", "one")
        val secondFile = file(DownloadLocation.DOWNLOADS, "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg", "two")
        val singleFile = file(DownloadLocation.DOWNLOADS, "singles/e621_121.jpg", "single")
        val otherSiteFile = file(DownloadLocation.DOWNLOADS, "pools/blep_48_Other/001_blep_119_artist.jpg", "blep")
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
        val poolSecond = record(
            postId = 120,
            filename = "002_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/002_e621_120_artist.jpg",
            state = DownloadState.DONE,
            localUri = secondFile.toURI().toString(),
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 1,
        )
        val single = record(
            postId = 121,
            filename = "e621_121.jpg",
            relativePath = "singles/e621_121.jpg",
            state = DownloadState.DONE,
            localUri = singleFile.toURI().toString(),
            artists = emptyList(),
        )
        val otherSiteMember = record(
            postId = 119,
            filename = "001_blep_119_artist.jpg",
            relativePath = "pools/blep_48_Other/001_blep_119_artist.jpg",
            state = DownloadState.DONE,
            localUri = otherSiteFile.toURI().toString(),
            artists = listOf("Artist"),
            poolId = 48L,
            poolName = "Other",
            poolPosition = 0,
        ).copy(site = "blep")
        val store = MemoryStore(listOf(poolFirst, poolSecond, single, otherSiteMember))
        store.offlineNotes["e621" to 119L] = "[]"
        store.offlineNotes["e621" to 120L] = "[]"
        store.offlineNotes["e621" to 121L] = "[]"
        store.offlineNotes["blep" to 119L] = "[]"
        val engine = DownloadEngine(store, storage, FakeTransfer())

        engine.initialize()
        assertEquals(2, engine.deletePool(DownloadPoolKey(Site.E621, 48)))

        assertEquals(setOf("e621" to 121L, "blep" to 119L), store.offlineNotes.keys)
        assertFalse(firstFile.exists())
        assertFalse(secondFile.exists())
        assertTrue(singleFile.isFile)
        assertTrue(otherSiteFile.isFile)
    }

    @Test
    fun cancellingDownloadRemovesItsOfflineNotes() = runBlocking {
        val active = record(
            postId = 119,
            filename = "e621_119.jpg",
            relativePath = "singles/e621_119.jpg",
            state = DownloadState.DOWNLOADING,
            localUri = null,
            artists = listOf("Artist"),
            downloadId = 55L,
        )
        val store = MemoryStore(listOf(active))
        store.offlineNotes["e621" to 119L] = "[]"
        store.offlineNotes["blep" to 119L] = "[]"
        val engine = DownloadEngine(store, storage, FakeTransfer())

        engine.initialize()
        assertTrue(engine.cancel(DownloadKey("e621", 119)))

        assertEquals(setOf("blep" to 119L), store.offlineNotes.keys)
    }

    @Test
    fun retryPoolFailedRequeuesOnlyFailedRecordsForThatPoolAndClearsStaleState() = runBlocking {
        val doneFile = file(
            DownloadLocation.DOWNLOADS,
            "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg",
            "done",
        )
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
        val queued = record(
            postId = 121,
            filename = "003_e621_121_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/003_e621_121_artist.jpg",
            state = DownloadState.QUEUED,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 3L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 2,
        )
        val downloading = record(
            postId = 122,
            filename = "004_e621_122_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/004_e621_122_artist.jpg",
            state = DownloadState.DOWNLOADING,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 4L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 3,
            downloadId = 88L,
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
        val singleFailed = record(
            postId = 131,
            filename = "e621_131_artist.jpg",
            relativePath = "singles/e621_131_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 6L,
        )
        val store = MemoryStore(
            listOf(done, failed, queued, downloading, otherPoolFailed, singleFailed),
            DownloadPreferences(maxConcurrent = 1),
        )
        val transfer = FakeTransfer()
        transfer.snapshots = mapOf(
            88L to DownloadTransferSnapshot(
                id = 88L,
                status = DownloadTransferStatus.ACTIVE,
                title = null,
                mime = null,
                uri = null,
                localUri = null,
                bytesDownloaded = 0L,
                totalBytes = -1L,
                progress = null,
            ),
        )
        val engine = DownloadEngine(store, storage, transfer, clock = { 1000L })

        engine.initialize()
        val requeued = engine.retryPoolFailed(Site.E621, 48)

        assertEquals(1, requeued)
        val retried = engine.records.value.getValue(DownloadKey("e621", 120))
        assertEquals(DownloadState.QUEUED, retried.state)
        assertNull(retried.downloadId)
        assertNull(retried.localUri)
        assertNull(retried.progress)
        assertEquals(0L, retried.bytesDownloaded)
        assertEquals(-1L, retried.totalBytes)
        assertFalse(retried.permissionDenied)
        assertEquals(1000L, retried.updatedAt)
        assertEquals(listOf(77L), transfer.removed)
        assertTrue(transfer.requests.isEmpty())

        assertEquals(done, engine.records.value.getValue(DownloadKey("e621", 119)))
        assertEquals(queued, engine.records.value.getValue(DownloadKey("e621", 121)))
        assertEquals(downloading, engine.records.value.getValue(DownloadKey("e621", 122)))
        assertEquals(otherPoolFailed, engine.records.value.getValue(DownloadKey("e621", 130)))
        assertEquals(singleFailed, engine.records.value.getValue(DownloadKey("e621", 131)))
    }

    @Test
    fun retryPoolFailedDrainsUpToMaxConcurrent() = runBlocking {
        val failedRecords = (1L..3L).map { index ->
            record(
                postId = 120L + index,
                filename = "00${index}_e621_${120L + index}_artist.jpg",
                relativePath = "pools/e621_48_Forest_Walk/00${index}_e621_${120L + index}_artist.jpg",
                state = DownloadState.FAILED,
                localUri = null,
                artists = listOf("Artist"),
                createdAt = index,
                poolId = 48L,
                poolName = "Forest Walk",
                poolPosition = (index - 1L).toInt(),
            )
        }
        val transfer = FakeTransfer()
        val engine = DownloadEngine(
            MemoryStore(failedRecords, DownloadPreferences(maxConcurrent = 2)),
            storage,
            transfer,
        )

        engine.initialize()
        assertEquals(3, engine.retryPoolFailed(Site.E621, 48))

        val states = failedRecords.map { engine.records.value.getValue(it.key).state }
        assertEquals(2, states.count { it == DownloadState.DOWNLOADING })
        assertEquals(1, states.count { it == DownloadState.QUEUED })
        assertEquals(2, transfer.requests.size)
        assertTrue(transfer.requests.all {
            it.relativePath.startsWith("pools/e621_48_Forest_Walk/")
        })
    }

    @Test
    fun retryPoolFailedRetriesPrivateAndMarksPublicPermissionDeniedOnApi28() = runBlocking {
        val failed = record(
            postId = 120,
            filename = "001_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/001_e621_120_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 1L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 0,
            location = DownloadLocation.PICTURES,
        )
        val privateFailed = failed.copy(
            postId = 121,
            filename = "002_e621_121_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/002_e621_121_artist.jpg",
            sourceUrl = "https://static.example.org/121.jpg",
            location = DownloadLocation.PRIVATE,
            poolPosition = 1,
        )
        val transfer = FakeTransfer()
        val checkedLocations = mutableListOf<DownloadLocation>()
        val engine = DownloadEngine(
            MemoryStore(listOf(failed, privateFailed)),
            storage,
            transfer,
            clock = { 2000L },
            permissionRequired = { location ->
                requiresLegacyStoragePermission(location, sdkInt = 28) {
                    checkedLocations += location
                    false
                }
            },
        )

        engine.initialize()
        assertEquals(1, engine.retryPoolFailed(Site.E621, 48))

        val marked = engine.records.value.getValue(failed.key)
        assertEquals(DownloadState.FAILED, marked.state)
        assertTrue(marked.permissionDenied)
        assertEquals(2000L, marked.updatedAt)
        assertEquals(listOf(DownloadLocation.PICTURES), checkedLocations)
        val retried = engine.records.value.getValue(privateFailed.key)
        assertEquals(DownloadState.DOWNLOADING, retried.state)
        assertFalse(retried.permissionDenied)
        assertEquals(DownloadLocation.PRIVATE, transfer.requests.single().location)
    }

    @Test
    fun failedDownloadsStayFailedUntilExplicitlyRetried() = runBlocking {
        val failed = record(
            postId = 120,
            filename = "001_e621_120_artist.jpg",
            relativePath = "pools/e621_48_Forest_Walk/001_e621_120_artist.jpg",
            state = DownloadState.FAILED,
            localUri = null,
            artists = listOf("Artist"),
            createdAt = 1L,
            poolId = 48L,
            poolName = "Forest Walk",
            poolPosition = 0,
        )
        val transfer = FakeTransfer()
        val engine = DownloadEngine(MemoryStore(listOf(failed)), storage, transfer)

        engine.initialize()
        engine.sync()
        assertEquals(DownloadState.FAILED, engine.records.value.getValue(DownloadKey("e621", 120)).state)
        engine.sync(activeOnly = false)
        assertEquals(DownloadState.FAILED, engine.records.value.getValue(DownloadKey("e621", 120)).state)
        assertTrue(transfer.requests.isEmpty())
    }

    @Test
    fun noteFetchFailureDoesNotFailCompletedMediaDownload() = runBlocking {
        val store = MemoryStore(emptyList(), DownloadPreferences(location = DownloadLocation.DOWNLOADS))
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)
        val post = post(119, width = 400, height = 300, hasNotes = true)
        assertTrue(engine.start(post))
        val started = requireNotNull(engine.record(post))
        val destination = File(root(DownloadLocation.DOWNLOADS), requireNotNull(started.relativePath))
        destination.parentFile?.mkdirs()
        destination.writeBytes(byteArrayOf(-1, -40, -1, 1, 2, 3))
        transfer.complete(requireNotNull(started.downloadId), destination)
        val notesStore = FakeOfflineNotesStore()
        val repository = OfflineNotesRepository(notesStore, Site.E621)
        val coordinator = OfflineNotesCoordinator(
            site = Site.E621,
            repository = repository,
            scope = this,
            loadNotes = { throw IOException("notes endpoint unavailable") },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata ->
                engine.updatePostMetadata(DownloadKey(Site.E621.id, id), metadata)
            },
            saveNotesEnabled = { true },
        )

        coordinator.scheduleDownload(listOf(post))!!.join()
        engine.sync()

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
        val transfer = FakeTransfer()
        val engine = DownloadEngine(store, storage, transfer)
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
                listOf(
                    Note(
                        id = 1, postId = 119, x = 10, y = 10, width = 20, height = 20,
                        isActive = true, body = "translation",
                    ),
                )
            },
            loadPostMetadata = { null },
            records = { engine.records.value.values.toList() },
            updateRecordMetadata = { id, metadata ->
                engine.updatePostMetadata(DownloadKey(Site.E621.id, id), metadata)
            },
            saveNotesEnabled = { true },
        )

        val job = coordinator.scheduleDownload(listOf(post))!!
        fetchStarted.await()
        assertTrue(engine.delete(DownloadKey(Site.E621.id, 119)))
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
        val store = MemoryStore(listOf(record))
        val engine = DownloadEngine(store, storage, FakeTransfer())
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
            updateRecordMetadata = { id, metadata ->
                engine.updatePostMetadata(DownloadKey("e621", id), metadata)
            },
            saveNotesEnabled = { true },
        )

        assertEquals(OfflineNotesRefreshResult(updated = 1), coordinator.refreshSingle(119))
        assertEquals(setOf("e621" to 119L), notesStore.rows.keys)
        assertEquals(setOf(path), filesUnder(DownloadLocation.PRIVATE))

        assertEquals(DownloadExportResult.Copies(exported = 1, failed = 0), engine.exportDownload(record.key))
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

        override suspend fun load(): List<DownloadRecord> = records.values.toList()

        override suspend fun save(records: List<DownloadRecord>, removedNotes: Collection<DownloadKey>): Boolean {
            this.records.clear()
            records.forEach { this.records[it.key] = it }
            removedNotes.forEach { offlineNotes.remove(it.site to it.postId) }
            return true
        }

        override suspend fun loadPreferences(): DownloadPreferences = preferences

        override suspend fun savePreferences(preferences: DownloadPreferences) {
            this.preferences = preferences
        }
    }

    private fun snapshot(id: Long, status: DownloadTransferStatus) = DownloadTransferSnapshot(
        id, status, null, null, null, null, 0L, -1L, null,
    )

    private class FakeTransfer(private val onEnqueue: () -> Unit = {}) : DownloadTransfer {
        val requests = mutableListOf<DownloadTransferRequest>()
        val removed = mutableListOf<Long>()
        private val managedFiles = mutableMapOf<Long, File>()
        var snapshots: Map<Long, DownloadTransferSnapshot> = emptyMap()
        private var nextId = 1L

        override fun enqueue(request: DownloadTransferRequest): Long? {
            onEnqueue()
            requests += request
            return nextId++
        }

        fun complete(id: Long, destination: File, reportUri: Boolean = true) {
            managedFiles[id] = destination
            snapshots = snapshots + (id to DownloadTransferSnapshot(
                id, DownloadTransferStatus.SUCCESSFUL, null, null, null,
                destination.toURI().toString().takeIf { reportUri },
                destination.length(), destination.length(), 1f,
            ))
        }

        override fun remove(id: Long) {
            removed += id
            managedFiles.remove(id)?.delete()
            snapshots = snapshots - id
        }

        override fun query(ids: LongArray): Map<Long, DownloadTransferSnapshot> =
            ids.toList().mapNotNull { id -> snapshots[id]?.let { id to it } }.toMap()

        override fun downloadedUri(id: Long): String? = null
    }
}
