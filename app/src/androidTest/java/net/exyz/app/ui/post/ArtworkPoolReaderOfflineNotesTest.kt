package net.exyz.app.ui.post

import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.model.PoolReadingPolicy
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.PoolMembership
import net.exyz.app.data.withSelections
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.state.PreferenceState
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.resolvePoolBookmarkStart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class ArtworkPoolReaderOfflineNotesTest {
    @get:Rule
    val compose = createComposeRule()

    private val tempFiles = mutableListOf<File>()

    @After
    fun deleteTempFiles() {
        tempFiles.forEach(File::delete)
        tempFiles.clear()
    }

    @Test
    fun sharedPageKeepsEachPoolsProgressAndNotesAfterRemovingAAndReopeningB() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("shared_page", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        fun page(id: Long, vararg memberships: PoolMembership) = DownloadRecord(
            site = Site.E621.id, postId = id, filename = "$id.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "png",
            tags = listOf(if (id == 13L) "blocked" else "comic"), width = 400, height = 400, hasNotes = true,
        ).withSelections(false, memberships.toList())
        val a = page(11, PoolMembership(42, "A", 0, 3))
        val shared = page(12, PoolMembership(42, "A", 1, 3), PoolMembership(43, "B", 0, 2))
        val hidden = page(13, PoolMembership(42, "A", 2, 3))
        val b = page(14, PoolMembership(43, "B", 1, 2))
        var records by mutableStateOf(MutableStateFlow(listOf(b, hidden, shared, a).associateBy { it.key }))
        val rules = Blacklist("blocked")
        val progress = mutableMapOf<Long, PoolPageSettlement>()
        val requests = AtomicInteger()
        var pool by mutableStateOf(42L)
        var start by mutableStateOf(11L)
        var generation by mutableStateOf(0)
        val translation = "Original translation"
        var preferences by mutableStateOf(PreferenceState(error = R.string.network_error))
        compose.setContent {
            key(generation) {
                ReaderPreferenceGate(preferences, retry = { requests.incrementAndGet() }, offlineOnly = true) {
                    val scope = rememberCoroutineScope()
                    val cache = remember { ArtworkConnectionsCache(scope) }
                    ArtworkPoolReader(
                        site = Site.E621, poolId = pool, currentPost = start,
                        policy = PoolReadingPolicy(true, rules, offlineOnly = true), media = MediaPreferences(), cache = cache, noteCache = remember { NotesCache() },
                        loadPool = { requests.incrementAndGet(); error("Offline") },
                        loadBatch = { requests.incrementAndGet(); error("Offline") },
                        loadNotes = { requests.incrementAndGet(); error("Offline") },
                        loadOfflineNotes = { post ->
                            check(post.id != 13L)
                            listOf(Note(post.id, post.id, 20, 20, 80, 80, true, translation))
                        },
                        onRefreshNotes = { requests.incrementAndGet(); error("Offline") },
                        showNotes = true, onToggleShowNotes = {}, close = {},
                        onPageSettled = { progress[pool] = it }, downloadRecords = records,
                    )
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.network_error)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 11)).assertDoesNotExist()
        compose.runOnIdle { assertTrue(progress.isEmpty()) }
        compose.onNodeWithText(context.getString(R.string.retry)).assertDoesNotExist()
        compose.runOnIdle { preferences = PreferenceState(ready = true) }
        fun waitForPage(poolId: Long, expected: PoolPageSettlement) {
            val number = context.getString(R.string.artwork_page_number, expected.pageIndex + 1, expected.totalPosts)
            val note = context.getString(R.string.note_item, expected.postId)
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(number).assertIsDisplayed()
            compose.runOnIdle { assertEquals(expected, progress[poolId]) }
        }
        val aShared = PoolPageSettlement(12, 1, 3, false)
        val bShared = PoolPageSettlement(12, 0, 2, false)
        waitForPage(42, PoolPageSettlement(11, 0, 3, false))
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        waitForPage(42, aShared)
        compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.retry_notes)).assertDoesNotExist()
        compose.runOnIdle {
            pool = 43
            start = 12
            generation++
        }
        waitForPage(43, bShared)
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 12)).performClick()
        compose.onNodeWithText("Original translation").assertIsDisplayed()
        val remaining = shared.withSelections(false, listOf(PoolMembership(43, "B", 0, 2)))
        val local = downloadedPoolRecords(listOf(b, remaining), Site.E621, 43)
        val saved = ReadingProgress(Site.E621, 43, 12, 0, 2, false, 100)
        val restored = runBlocking { resolvePoolBookmarkStart(null, local, saved, PoolReadingPolicy(true, rules)) { error("Offline") } }
        compose.runOnIdle {
            assertEquals(aShared, progress[42])
            records = MutableStateFlow(listOf(b, remaining).associateBy { it.key })
            start = checkNotNull(restored).startPostId
            generation++
        }
        waitForPage(43, bShared)
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 12)).performClick()
        compose.onNodeWithText("Original translation").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        waitForPage(43, PoolPageSettlement(14, 1, 2, true))
        assertEquals(0, requests.get())
    }

    @Test
    fun summaryOnlyReaderRetriesTheOrderInsteadOfOpeningADownloadOrShowingEmpty() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads()
            gallery.summaryOnly = true
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.PoolReader(42, 65)) }
            val retry = context.getString(R.string.retry)
            compose.waitUntil(8000) { compose.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(R.string.artwork_connections_empty)).assertDoesNotExist()
            assertEquals(1L, gallery.progress().updatedAt)
            gallery.summaryOnly = false
            compose.onNodeWithText(retry).performClick()
            compose.waitUntil(8000) { gallery.progress().updatedAt > 1L }
            assertEquals(2, gallery.requests.count { "\"op\":\"pool\"" in it })
            assertEquals(64, gallery.progress().lastPageIndex)
        }
    }

    @Test
    fun timedOutGalleryBatchOpensLocalPage65AndReadsItsRoomNotes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads()
            gallery.timeout = true
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.PoolReader(42, 65)) }
            val note = context.getString(R.string.note_item, 65)
            compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note).performClick()
            compose.onNodeWithText("Saved translation").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertDoesNotExist()
            compose.waitUntil(8_000) { gallery.progress().updatedAt > 1L }
            assertEquals(64, gallery.progress().lastPageIndex)
            assertTrue(gallery.requests.any { "id:61,62,63,64,65,66,67,68,69,70,71,72" in it })
            assertFalse(gallery.requests.any { "\"notes\"" in it })
        }
    }

    @Test
    fun transientBatchUsesOnlyRoomNotesAndKeepsNeighborGapRetryable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("fallback", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        val record = DownloadRecord(
            site = Site.E621.id, postId = 65, filename = "65.png", mime = "image/png", sourceUrl = "https://example.test/65.png",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "png",
            tags = listOf("comic"), width = 400, height = 400, hasNotes = true, poolId = 42, poolPosition = 3, poolPostCount = 100,
        )
        var denied by mutableStateOf(emptySet<Long>())
        val settlements = mutableListOf<PoolPageSettlement>()
        val remoteNotes = AtomicInteger()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 65, policy = PoolReadingPolicy(true, Blacklist("blocked"), deniedIds = denied),
                media = MediaPreferences(), cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { ArtworkPool("comic", (1L..100L).toList()) },
                loadBatch = { throw java.net.SocketTimeoutException() },
                loadNotes = { remoteNotes.incrementAndGet(); emptyList() },
                loadOfflineNotes = { listOf(Note(65, 65, 20, 20, 80, 80, true, "Saved note")) },
                onRefreshNotes = { remoteNotes.incrementAndGet(); OfflineNotesRefreshResult() },
                showNotes = true, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { it.localUri.takeIf { file.isFile } }, onPageSettled = { settlements += it },
            )
        }
        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.artwork_page_number, 65, 100)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 65)).performClick()
        compose.onNodeWithText("Saved note").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.onNodeWithText(context.getString(R.string.retry)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pool_detail_open_alternative, 65)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(PoolPageSettlement(65, 64, 100, false), settlements.last())
            assertEquals(0, remoteNotes.get())
            denied = setOf(65)
        }
        compose.onNodeWithText(context.getString(R.string.pool_detail_open_alternative, 65)).assertDoesNotExist()
    }

    @Test
    fun omittedPageGetsOneConfirmationPerAttemptAndNeverUsesTheOldCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val old = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///7.png", rating = "s", ext = "png", poolId = 42,
        )
        val confirmations = AtomicInteger()
        val settlements = mutableListOf<PoolPageSettlement>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { ArtworkPool("comic", listOf(7L, 8L)) }, loadBatch = { PoolBatchFetchResult.from(it, emptyList(), Site.E621) },
                confirmSinglePost = {
                    check(it == 7L)
                    confirmations.incrementAndGet()
                    net.exyz.app.model.PoolOnlineEvidence.TransientError("timeout")
                },
                loadNotes = { error("no online notes") }, showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(old.key to old)) },
                onPageSettled = { settlements += it },
            )
        }
        compose.waitUntil(5_000) { confirmations.get() == 1 }
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.waitUntil(5_000) { confirmations.get() == 2 }
        compose.runOnIdle { assertTrue(settlements.isEmpty()) }
    }

    @Test
    fun unavailableFallbackCannotSettleOrOfferOnlineNotesRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val record = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///missing.png", rating = "s", ext = "png",
            poolId = 42, poolPosition = 0, poolPostCount = 1,
        )
        val settlements = mutableListOf<PoolPageSettlement>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7,
                policy = PoolReadingPolicy(true, Blacklist("")), media = MediaPreferences(),
                cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { ArtworkPool("comic", listOf(7L)) }, loadBatch = { throw java.io.IOException("offline") },
                loadNotes = { error("offline") }, showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { null }, onPageSettled = { settlements += it },
            )
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.artwork_connections_error)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertDoesNotExist()
        compose.runOnIdle { assertTrue(settlements.isEmpty()) }
    }

    @Test
    fun onlineReaderRevalidatesTheDisplayedDownloadBeforeZoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("removed_before_zoom", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        val record = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "png",
            poolId = 42, poolPosition = 0, poolPostCount = 1,
        )
        val settled = java.util.concurrent.atomic.AtomicBoolean()
        val missing = java.util.concurrent.atomic.AtomicBoolean()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { ArtworkPool("comic", listOf(7L)) }, loadBatch = { PoolBatchFetchResult.from(it, listOf(post(7)), Site.E621) },
                loadNotes = { emptyList() }, showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { item ->
                    if (file.isFile) item.localUri else { missing.set(true); null }
                },
                onPageSettled = { settled.set(true) },
            )
        }
        compose.waitUntil(5_000) { settled.get() }
        assertTrue(file.delete())
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        val close = context.getString(R.string.close_image_viewer)
        compose.waitUntil(5_000) { missing.get() || compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(close).assertDoesNotExist()
    }
    @Test
    fun localVideoSettlesAfterFirstFrameWithoutSiteAccess() {
        // Silent one-second 64x64 blue H.264 baseline clip generated from a solid color.
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("pool-blue.mp4").use { it.readBytes() }
        val settlements = openOfflineVideo(bytes)
        compose.waitUntil(10_000) { settlements.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(PoolPageSettlement(7, 0, 1, true), settlements.single())
            // Dispose Media3 listeners on the main thread before the test scheduler shuts down.
            showVideo = false
        }
        compose.waitForIdle()
    }

    @Test
    fun unreadableVideoNeverSettlesOrRequestsSiteMedia() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settlements = openOfflineVideo(byteArrayOf(1, 2, 3))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.download_open_failed)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertTrue(settlements.isEmpty()) }
    }

    private var showVideo by mutableStateOf(true)

    private fun openOfflineVideo(bytes: ByteArray): List<PoolPageSettlement> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("pool_video", ".mp4", context.cacheDir)
        tempFiles += file
        file.writeBytes(bytes)
        val record = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.mp4", mime = "video/mp4", sourceUrl = "",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "mp4",
            poolId = 42, poolPosition = 0, poolPostCount = 1,
        )
        val settlements = mutableListOf<PoolPageSettlement>()
        compose.setContent {
            if (!showVideo) return@setContent
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7,
                policy = PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), media = MediaPreferences(),
                cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { error("offline") }, loadBatch = { error("offline") }, loadNotes = { error("offline") },
                showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { it.localUri.takeIf { file.isFile } }, onPageSettled = { settlements += it },
            )
        }
        return settlements
    }

    @Test
    fun disappearingFileBetweenSelectionAndOpeningCannotSettle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("disappearing", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        val record = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "png",
            poolId = 42, poolName = "comic", poolPosition = 0, poolPostCount = 1,
        )
        val settlements = mutableListOf<PoolPageSettlement>()
        val checks = AtomicInteger()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7,
                policy = PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), media = MediaPreferences(),
                cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { error("offline") }, loadBatch = { error("offline") }, loadNotes = { error("offline") },
                showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { item ->
                    check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
                    if (checks.incrementAndGet() == 2) file.delete()
                    item.localUri.takeIf { file.isFile }
                },
                onPageSettled = { settlements += it },
            )
        }
        compose.waitUntil(5_000) { checks.get() >= 2 }
        val unavailable = context.getString(R.string.pool_bookmarks_pages_unavailable)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(unavailable).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.runOnIdle { assertTrue(settlements.isEmpty()) }
    }

    @Test
    fun timedOutLastBatchOffersAPageKnownOnlyToTheDetailGrid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PoolGalleryFixture().use { gallery ->
            gallery.timeoutId = "100"
            gallery.timeout = true
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.PoolDetail(42)) }
            val resume = context.getString(R.string.pool_detail_continue_reading, 65, 100)
            compose.waitUntil(8000) { compose.onAllNodes(hasText(resume) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(resume).performClick()
            compose.waitUntil(8000) { gallery.progress().updatedAt > 1L }
            compose.onNodeWithText(context.getString(R.string.artwork_last_page)).performClick()
            compose.runOnIdle { gallery.hideTargetBatch() }
            val alternative = context.getString(R.string.pool_detail_open_alternative, 12)
            compose.waitUntil(8000) { compose.onAllNodesWithText(alternative).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(65L, gallery.progress().lastPostId)
            compose.onNodeWithText(alternative).performClick()
            compose.waitUntil(8000) { gallery.progress().lastPostId == 12L }
        }
    }

    @Test
    fun detailTimeoutKeepsLocalSelectionAndRoomNotesAcrossNavigation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads()
            gallery.timeout = true
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.PoolDetail(42)) }
            val resume = context.getString(R.string.pool_detail_continue_reading, 65, 100)
            compose.waitUntil(8000) { compose.onAllNodes(hasText(resume) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(resume).performClick()
            val note = context.getString(R.string.note_item, 65)
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note).performClick()
            compose.onNodeWithText("Saved translation").assertIsDisplayed()
            assertEquals(1, gallery.requests.count { "id:61,62,63,64,65,66,67,68,69,70,71,72" in it })
            assertFalse(gallery.requests.any { "\"notes\"" in it })
        }
    }

    @Test
    fun pageThirtyOfHundredStaysUnfinishedAndTightenedPolicyImmediatelyHidesTheCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("partial", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        val records = (1L..30L).map { id ->
            DownloadRecord(
                site = Site.E621.id, postId = id, filename = "$id.png", mime = "image/png", sourceUrl = "",
                state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "e", ext = "png",
                tags = listOf("comic"), poolId = 42, poolName = "comic", poolPosition = id.toInt() - 1, poolPostCount = 100,
            )
        }.associateBy { it.key }
        var safe by mutableStateOf(false)
        var rules by mutableStateOf(Blacklist(""))
        var revoked by mutableStateOf(emptySet<Long>())
        var settled by mutableStateOf<PoolPageSettlement?>(null)
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 30,
                policy = PoolReadingPolicy(safe, rules, offlineOnly = true, revokedIds = revoked),  media = MediaPreferences(),
                cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { error("offline") }, loadBatch = { error("offline") }, loadNotes = { error("offline") },
                showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(records) },
                resolveDisplayUri = { it.localUri.takeIf { file.isFile } },
                onPageSettled = { settled = it },
            )
        }
        compose.waitUntil(5_000) { settled != null }
        compose.onNodeWithText(context.getString(R.string.artwork_page_number, 30, 100)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(PoolPageSettlement(30, 29, 100, false), settled)
            safe = true
        }
        val hidden = context.getString(R.string.artwork_pool_hidden)
        compose.waitUntil(5000) { compose.onAllNodesWithText(hidden).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { safe = false; rules = Blacklist("comic") }
        compose.waitUntil(5000) { compose.onAllNodesWithText(hidden).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { rules = Blacklist(""); revoked = setOf(30L) }
        compose.waitUntil(5000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.post, 29)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.artwork_page_number, 29, 100)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(PoolPageSettlement(30, 29, 100, false), settled) }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_previous_page)).performClick()
        compose.waitUntil(5000) { settled?.postId == 28L }
        compose.runOnIdle { revoked = (1L..30L).toSet() }
        val unavailable = context.getString(R.string.pool_bookmarks_pages_unavailable)
        compose.waitUntil(5000) { compose.onAllNodesWithText(unavailable).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun unavailableOfflinePageCannotAdvanceReadingProgress() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("missing_page", ".png", context.cacheDir)
        file.delete()
        val record = DownloadRecord(
            site = Site.E621.id, postId = 7, filename = "7.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = Uri.fromFile(file).toString(), rating = "s", ext = "png",
            poolId = 42, poolName = "comic", poolPosition = 0, poolPostCount = 1,
        )
        val settlements = mutableListOf<PoolPageSettlement>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7,
                policy = PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), media = MediaPreferences(),
                cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                loadPool = { error("offline") }, loadBatch = { error("offline") }, loadNotes = { error("offline") },
                showNotes = false, onToggleShowNotes = {}, close = {},
                downloadRecords = remember { MutableStateFlow(mapOf(record.key to record)) },
                resolveDisplayUri = { if (file.isFile) it.localUri else null },
                onPageSettled = { settlements += it },
            )
        }
        val unavailable = context.getString(R.string.pool_bookmarks_pages_unavailable)
        compose.waitUntil(5000) { compose.onAllNodesWithText(unavailable).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertTrue(settlements.isEmpty()) }
    }
    @Test
    fun offlinePoolReaderHydratesSavedNotesInPagedAndFullscreenViewsWithoutRemoteRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val file = File(context.cacheDir, "offline_pool_${System.nanoTime()}.png")
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        tempFiles += file
        val uri = Uri.fromFile(file).toString()
        val records = listOf(7L to 0, 9L to 1).map { (id, position) ->
            DownloadRecord(
                site = Site.E621.id,
                postId = id,
                filename = "$id.png",
                mime = "image/png",
                sourceUrl = "https://static.example.org/$id.png",
                state = DownloadState.DONE,
                localUri = uri,
                rating = "s",
                ext = "png",
                location = DownloadLocation.PRIVATE,
                poolId = 42,
                poolName = "comic",
                poolPosition = position,
                poolPostCount = 2,
                width = 400,
                height = 400,
                hasNotes = true,
            )
        }.associateBy { it.key }
        val notesByPost = mapOf(
            7L to listOf(Note(1, 7, 20, 20, 80, 80, true, "Page 7 translation")),
            9L to listOf(Note(2, 9, 20, 20, 80, 80, true, "Page 9 translation")),
        )
        val liveLoads = AtomicInteger(0)
        var refreshedPostId: Long? = null
        var showNotes by mutableStateOf(true)
        compose.setContent {
            val cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) }
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42,
                currentPost = 7,
               
                policy = PoolReadingPolicy(false, Blacklist(""), offlineOnly = true),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { throw java.io.IOException("Offline") },
                loadBatch = { throw java.io.IOException("Offline") },
                loadNotes = {
                    liveLoads.incrementAndGet()
                    error("Offline downloaded pages must read Room notes")
                },
                loadOfflineNotes = { post -> notesByPost[post.id] },
                onRefreshNotes = { postId ->
                    refreshedPostId = postId
                    OfflineNotesRefreshResult(updated = 1)
                },
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
                downloadRecords = MutableStateFlow(records),
            )
        }

        val note7 = context.getString(R.string.note_item, 1)
        val refreshLabel = context.getString(R.string.download_refresh_notes)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note7).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(0, liveLoads.get()) }
        compose.onNodeWithContentDescription(note7).performClick()
        compose.onNodeWithText("Page 7 translation").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.hide_notes)).performClick()
        compose.runOnIdle { assertFalse(showNotes) }
        compose.onNodeWithText("Page 7 translation").assertDoesNotExist()
        compose.onNodeWithContentDescription(note7).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
        compose.runOnIdle { assertTrue(showNotes) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note7).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(refreshLabel).assertDoesNotExist()

        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.close_image_viewer))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(refreshLabel).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.retry_notes)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(null, refreshedPostId) }
        compose.onAllNodesWithContentDescription(note7).onLast().assertIsDisplayed()
        compose.onAllNodesWithContentDescription(note7).onLast().performClick()
        compose.onNodeWithText("Page 7 translation").assertIsDisplayed()
    }

    @Test
    fun onlineRefreshFailureKeepsRetryActionAndRetryRefreshesNotes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val file = File(context.cacheDir, "offline_pool_retry_${System.nanoTime()}.png")
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        tempFiles += file
        val uri = Uri.fromFile(file).toString()
        val record = DownloadRecord(
            site = Site.E621.id,
            postId = 7,
            filename = "7.png",
            mime = "image/png",
            sourceUrl = "https://static.example.org/7.png",
            state = DownloadState.DONE,
            localUri = uri,
            rating = "s",
            ext = "png",
            location = DownloadLocation.PRIVATE,
            poolId = 42,
            poolName = "comic",
            poolPosition = 0,
            poolPostCount = 1,
            width = 400,
            height = 400,
            hasNotes = true,
        )
        val records = mapOf(record.key to record)
        var savedNotes by mutableStateOf<List<Note>?>(emptyList())
        var refreshes = 0
        var showNotes by mutableStateOf(true)
        compose.setContent {
            val cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) }
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42,
                currentPost = 7,
                policy = PoolReadingPolicy(false, Blacklist("")),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", listOf(7L)) },
                loadBatch = { PoolBatchFetchResult.from(it, listOf(post(7)), Site.E621) },
                loadNotes = { throw java.io.IOException("Notes unavailable") },
                loadOfflineNotes = { savedNotes },
                onRefreshNotes = {
                    refreshes++
                    if (refreshes == 1) throw java.io.IOException("No network")
                    savedNotes = listOf(Note(1, 7, 20, 20, 80, 80, true, "Recovered translation"))
                    OfflineNotesRefreshResult(updated = 1)
                },
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
                downloadRecords = MutableStateFlow(records),
            )
        }

        val refreshLabel = context.getString(R.string.download_refresh_notes)
        val retryLabel = context.getString(R.string.retry_notes)
        val failedMessage = context.getString(R.string.download_notes_refresh_failed)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(refreshLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(refreshLabel).performClick()
        compose.waitUntil(5_000) { refreshes == 1 }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(retryLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(failedMessage).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(retryLabel).assertIsDisplayed()
        compose.onNodeWithText(retryLabel).performClick()
        compose.waitUntil(5_000) { refreshes == 2 }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.note_item, 1))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(retryLabel).assertDoesNotExist()
    }

    @Test
    fun onlineFullscreenZoomHydratesBackfilledMetadataAndNotesAfterRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val file = File(context.cacheDir, "offline_pool_zoom_${System.nanoTime()}.png")
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        tempFiles += file
        val uri = Uri.fromFile(file).toString()
        val legacy = DownloadRecord(
            site = Site.E621.id,
            postId = 7,
            filename = "7.png",
            mime = "image/png",
            sourceUrl = "https://static.example.org/7.png",
            state = DownloadState.DONE,
            localUri = uri,
            rating = "s",
            ext = "png",
            location = DownloadLocation.PRIVATE,
            poolId = 42,
            poolName = "comic",
            poolPosition = 0,
            poolPostCount = 1,
            width = null,
            height = null,
            hasNotes = null,
        )
        val records = MutableStateFlow(mapOf(legacy.key to legacy))
        var savedNotes by mutableStateOf<List<Note>?>(emptyList())
        var refreshedPostId: Long? = null
        var showNotes by mutableStateOf(true)
        compose.setContent {
            val cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) }
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42,
                currentPost = 7,
                policy = PoolReadingPolicy(false, Blacklist("")),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", listOf(7L)) },
                loadBatch = { PoolBatchFetchResult.from(it, listOf(post(7)), Site.E621) },
                loadNotes = { throw java.io.IOException("Notes unavailable") },
                loadOfflineNotes = { savedNotes },
                onRefreshNotes = { postId ->
                    refreshedPostId = postId
                    savedNotes = listOf(Note(1, 7, 20, 20, 80, 80, true, "Zoom translation"))
                    val updated = legacy.copy(width = 400, height = 400, hasNotes = true)
                    records.value = mapOf(updated.key to updated)
                    OfflineNotesRefreshResult(updated = 1)
                },
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
                downloadRecords = records,
            )
        }

        val refreshLabel = context.getString(R.string.download_refresh_notes)
        val closeLabel = context.getString(R.string.close_image_viewer)
        val noteLabel = context.getString(R.string.note_item, 1)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(refreshLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(closeLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(refreshLabel).onLast().performClick()
        compose.waitUntil(5_000) { refreshedPostId == 7L }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(noteLabel).fetchSemanticsNodes().size == 2
        }
    }

    @Test
    fun onlinePoolReaderFallsBackToOfflineNotesWhenLiveFetchFails() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val file = File.createTempFile("online_notes", ".png", context.cacheDir)
        tempFiles += file
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        val uri = Uri.fromFile(file).toString()
        val post = post(7).copy(sample = uri, original = uri, preview = uri)
        val cache = ArtworkConnectionsCache(scope)
        cache.pools.load(42L, { ArtworkPool("comic", listOf(7L)) })
        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                policy = PoolReadingPolicy(false, Blacklist("")),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", listOf(7L)) },
                loadBatch = { PoolBatchFetchResult.from(it, listOf(post), Site.E621) },
                loadNotes = { throw java.io.IOException("notes unavailable") },
                loadOfflineNotes = {
                    listOf(Note(1, 7, 20, 20, 80, 80, true, "Offline fallback"))
                },
                showNotes = true,
                onToggleShowNotes = {},
                close = {},
            )
        }

        val note = context.getString(R.string.note_item, 1)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.retry_notes)).assertDoesNotExist()
        compose.onNodeWithContentDescription(note).performClick()
        compose.onNodeWithText("Offline fallback").assertIsDisplayed()
    }

    private fun post(id: Long) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://example.test/$id.png",
        video = "",
        ext = "png",
        width = 400,
        height = 400,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = emptyList(),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
        hasNotes = true,
    )

    private companion object {
        const val ONE_PIXEL_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    }
}
