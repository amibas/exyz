package net.exyz.app.ui.post

import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.model.PoolReadingPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.NotesCache
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArtworkPoolReaderNoteTest {
    @get:Rule
    val compose = createComposeRule()

    private val image by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File.createTempFile("reader", ".png", context.cacheDir).also { file ->
            file.outputStream().use { out ->
                android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }
    private val uri get() = android.net.Uri.fromFile(image).toString()

    @org.junit.After
    fun removeImage() { image.delete() }

    @Test
    fun refilteringAndRevealingMediaDoNotRepeatAnOpenButPageTurnsDo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val posts = listOf(post(7), post(8))
        var rules by mutableStateOf(Blacklist("fox"))
        val opened = java.util.concurrent.CopyOnWriteArrayList<Long>()
        compose.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7, policy = PoolReadingPolicy(true, rules),
                media = MediaPreferences(), cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) },
                noteCache = androidx.compose.runtime.remember { NotesCache() },
                loadPool = { ArtworkPool("comic", listOf(7, 8)) },
                loadBatch = { PoolBatchFetchResult.from(it, posts, Site.E621) }, loadNotes = { emptyList() },
                showNotes = false, onToggleShowNotes = {}, close = {}, onPageSettled = { opened += it.postId },
            )
        }
        fun checkRedisplay() {
            val label = context.getString(R.string.post, 7)
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle { assertEquals(listOf(7L), opened) }
        }
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        compose.runOnIdle { rules = Blacklist("chapter") }
        checkRedisplay()
        compose.runOnIdle { rules = Blacklist("id:7") }
        compose.onNodeWithText(context.getString(R.string.artwork_pool_hidden)).assertIsDisplayed()
        compose.runOnIdle { rules = Blacklist("") }
        checkRedisplay()
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) { 8L in opened }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_previous_page)).performClick()
        compose.waitUntil(5_000) { opened.last() == 7L }
        assertEquals(listOf(7L, 8L, 7L), opened)
    }

    @Test
    fun delayedSettlementOfThePreviousJumpCannotOverwriteTheNewPage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val committed = java.util.concurrent.CopyOnWriteArrayList<Long>()
        compose.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 65, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) },
                noteCache = androidx.compose.runtime.remember { NotesCache() },
                loadPool = { ArtworkPool("comic", (1L..100L).toList()) },
                loadBatch = { PoolBatchFetchResult.from(it, (61L..72L).map(::post), Site.E621) }, loadNotes = { emptyList() },
                showNotes = false, onToggleShowNotes = {}, close = {},
                onPageSettled = { settlement ->
                    if (settlement.postId == 65L) withContext(NonCancellable) {
                        entered.complete(Unit)
                        withTimeout(10_000) { release.await() }
                        if (stillReadable()) committed += settlement.postId
                        finished.complete(Unit)
                    } else if (stillReadable()) committed += settlement.postId
                },
            )
        }
        compose.waitUntil(5_000) { entered.isCompleted }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) { 66L in committed }
        release.complete(Unit)
        compose.waitUntil(5_000) { finished.isCompleted }
        assertEquals(listOf(66L), committed)
    }
    @Test
    fun decodeFailureKeepsProgressAndDeliberateBackwardReadingUsesOriginalSlot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = ArtworkConnectionsCache(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        val settlements = java.util.concurrent.CopyOnWriteArrayList<net.exyz.app.model.PoolPageSettlement>()
        val missing = uri + ".missing"
        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 9, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = cache, noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", listOf(7L, 7L, 8L, 9L)) },
                loadBatch = { PoolBatchFetchResult.from(it, listOf(post(7), post(8), post(9).copy(sample = missing, original = missing, preview = missing)), Site.E621) },
                loadNotes = { emptyList() }, showNotes = false, onToggleShowNotes = {},
                onPageSettled = { settlements += it }, close = {},
            )
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.retry_image)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(emptyList<Any>(), settlements)
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_previous_page)).performClick()
        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        assertEquals(net.exyz.app.model.PoolPageSettlement(8L, 2, 4, false), settlements.single())
    }

    @Test
    fun poolLoadsNotesPerPageDismissesCardTogglesAndReusesNotesInFullscreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val posts = listOf(post(7), post(8))
        cache.pools.load(42L, { ArtworkPool("comic", posts.map(Post::id)) })
        val loads = AtomicInteger(0)
        var showNotes by mutableStateOf(true)

        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                policy = PoolReadingPolicy(false, Blacklist("")),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", posts.map(Post::id)) },
                loadBatch = { PoolBatchFetchResult.from(it, posts, Site.E621) },
                loadNotes = { post ->
                    loads.incrementAndGet()
                    listOf(Note(post.id, post.id, 20, 20, 80, 80, true, "page ${post.id}"))
                },
                showNotes = showNotes,
                onToggleShowNotes = { showNotes = it },
                close = {},
            )
        }

        val note7 = context.getString(R.string.note_item, 7)
        val note8 = context.getString(R.string.note_item, 8)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note7).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(1, loads.get()) }
        compose.onNodeWithContentDescription(note7).performClick()
        compose.onNodeWithText("page 7").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.hide_notes)).performClick()
        compose.onNodeWithText("page 7").assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, showNotes) }
        compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
        compose.runOnIdle { assertEquals(true, showNotes) }

        compose.onNodeWithContentDescription(note7).performClick()
        compose.onNodeWithText("page 7").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note8).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("page 7").assertDoesNotExist()
        compose.onNodeWithContentDescription(note8).performClick()
        compose.onNodeWithText("page 8").assertIsDisplayed()

        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        compose.onNodeWithText("page 8").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(context.getString(R.string.close_image_viewer)).assertIsDisplayed()
        compose.onAllNodesWithContentDescription(note8).onLast().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(true, showNotes)
            assertEquals(2, loads.get())
        }
    }

    @Test
    fun poolOutageKeepsOriginalPagesButCannotPromoteASparseDownloadOrCompleteIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val records = listOf(7L to 3, 9L to 9).map { (id, position) ->
            net.exyz.app.data.DownloadRecord(
                site = Site.E621.id, postId = id, filename = "$id.jpg", mime = "image/jpeg", sourceUrl = "",
                state = net.exyz.app.data.DownloadState.DONE, localUri = uri, rating = "s",
                poolId = 42, poolName = "comic", poolPosition = position, poolPostCount = 10,
            )
        }.associateBy { it.key }
        val settlements = java.util.concurrent.CopyOnWriteArrayList<net.exyz.app.model.PoolPageSettlement>()
        var bookmark: net.exyz.app.model.PoolSummary? = null
        compose.setContent {
            val cache = androidx.compose.runtime.remember { ArtworkConnectionsCache(scope) }
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 7, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = cache, noteCache = NotesCache(),
                loadPool = { throw java.io.IOException("Offline") }, loadBatch = { error("Offline") },
                loadNotes = { emptyList() }, showNotes = false, onToggleShowNotes = {},
                onPageSettled = { settlements += it }, close = {},
                onTogglePoolBookmark = { bookmark = it },
                downloadRecords = kotlinx.coroutines.flow.MutableStateFlow(records),
            )
        }
        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        assertEquals(net.exyz.app.model.PoolPageSettlement(7, 3, 10, false), settlements.last())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithContentDescription(context.getString(R.string.pool_bookmarks_save)).performClick()
        compose.runOnIdle {
            assertEquals(false, bookmark?.orderKnown)
            assertEquals(10L, bookmark?.postCount)
            assertEquals(emptyList<Long>(), bookmark?.postIds)
        }
        compose.onNodeWithText(context.getString(R.string.artwork_last_page)).performClick()
        compose.waitUntil(5_000) { settlements.last().postId == 9L }
        assertEquals(net.exyz.app.model.PoolPageSettlement(9, 9, 10, false), settlements.last())
    }

    @Test
    fun settlingRecordsBeforeLaterMetadataAndAFailedBatchCannotCompleteThePool() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val ids = (1L..13L).toList()
        val laterRequested = java.util.concurrent.atomic.AtomicBoolean(false)
        val failLater = kotlinx.coroutines.CompletableDeferred<Unit>()
        val settlements = java.util.concurrent.CopyOnWriteArrayList<net.exyz.app.model.PoolPageSettlement>()
        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621, poolId = 42, currentPost = 12, policy = PoolReadingPolicy(true, Blacklist("")),
                media = MediaPreferences(), cache = cache, noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", ids) },
                loadBatch = { ids ->
                    val query = ids.joinToString(",", prefix = "id:")
                    if (query == "id:13") {
                        laterRequested.set(true)
                        failLater.await()
                        throw java.io.IOException("Offline")
                    }
                    PoolBatchFetchResult((1L..12L).associateWith(::post))
                },
                loadNotes = { emptyList() }, showNotes = false, onToggleShowNotes = {},
                onPageSettled = { settlements += it }, close = {},
            )
        }
        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(net.exyz.app.model.PoolPageSettlement(12, 11, 13, false), settlements.single())
            assertEquals(false, laterRequested.get())
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) { laterRequested.get() }
        failLater.complete(Unit)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.retry)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(false, settlements.last().completed) }
    }

    @Test
    fun settledEligiblePagesReportFullIndexAndFinalCompletion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val posts = listOf(post(7), post(8), post(9))
        val settlements = mutableListOf<List<Any>>()

        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                policy = PoolReadingPolicy(false, Blacklist("")),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", posts.map(Post::id)) },
                loadBatch = { PoolBatchFetchResult.from(it, listOf(post(7), post(9)), Site.E621) },
                loadNotes = { emptyList() },
                showNotes = false,
                onToggleShowNotes = {},
                onPageSettled = { settlements += listOf(it.postId, it.pageIndex, it.totalPosts, it.completed) },
                close = {},
            )
        }

        compose.waitUntil(5_000) { settlements.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(7L, 0, 3, false), settlements.last()) }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.artwork_page_number, 2, 3))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(5_000) { settlements.any { it == listOf(9L, 2, 3, true) } }
        compose.runOnIdle {
            assertEquals(listOf(7L, 0, 3, false), settlements.first())
            assertEquals(listOf(9L, 2, 3, true), settlements.last())
        }
    }

    private fun post(id: Long) = Post(
        id = id,
        preview = uri,
        sample = uri,
        original = uri,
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
}
