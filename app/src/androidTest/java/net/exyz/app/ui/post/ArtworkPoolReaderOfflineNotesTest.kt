package net.exyz.app.ui.post

import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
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
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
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
    fun offlinePoolReaderHydratesSavedNotesInPagedAndFullscreenViewsAndRefreshes() {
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
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { throw java.io.IOException("Offline") },
                loadRelated = { throw java.io.IOException("Offline") },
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

        compose.onNodeWithText(refreshLabel).performClick()
        compose.waitUntil(5_000) { refreshedPostId == 7L }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(note7).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onRoot().performTouchInput { click(Offset(350f, 350f)) }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.close))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithContentDescription(note7).onLast().assertIsDisplayed()
        compose.onAllNodesWithContentDescription(note7).onLast().performClick()
        compose.onNodeWithText("Page 7 translation").assertIsDisplayed()
    }

    @Test
    fun offlineRefreshFailureKeepsRetryActionAndRetryRefreshesNotes() {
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
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { throw java.io.IOException("Offline") },
                loadRelated = { throw java.io.IOException("Offline") },
                loadNotes = { error("Offline downloaded pages must read Room notes") },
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
    fun fullscreenZoomHydratesBackfilledMetadataAndNotesAfterRefresh() {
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
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { throw java.io.IOException("Offline") },
                loadRelated = { throw java.io.IOException("Offline") },
                loadNotes = { error("Offline downloaded pages must read Room notes") },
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
        val closeLabel = context.getString(R.string.close)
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
        val post = post(7)
        val cache = ArtworkConnectionsCache(scope)
        cache.pools.load(42L, { ArtworkPool("comic", listOf(7L)) })
        cache.searches.load("id:7", { listOf(post) })
        compose.setContent {
            ArtworkPoolReader(
                site = Site.E621,
                poolId = 42L,
                currentPost = 7L,
                safe = false,
                rules = Blacklist(""),
                media = MediaPreferences(),
                cache = cache,
                noteCache = NotesCache(),
                loadPool = { ArtworkPool("comic", listOf(7L)) },
                loadRelated = { listOf(post) },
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
        original = "",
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
