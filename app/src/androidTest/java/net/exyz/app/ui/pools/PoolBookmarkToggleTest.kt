package net.exyz.app.ui.pools

import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.model.PoolReadingPolicy
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.NotesCache
import net.exyz.app.data.PoolBookmarkRepository
import net.exyz.app.data.ReadingProgressRepository
import net.exyz.app.data.RoomPoolBookmarkStore
import net.exyz.app.data.RoomReadingProgressStore
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import net.exyz.app.state.PoolBrowserController
import net.exyz.app.state.PoolDetailController
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.rememberPoolDownloadAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PoolBookmarkToggleTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val store = RoomPoolBookmarkStore(database.poolBookmarkDao())
    private val bookmarks = PoolBookmarkRepository(store, Site.E621)
    private val progress = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621)
    private val posts = listOf(savedPoolPost(7), savedPoolPost(8), savedPoolPost(9))
    private val pool = PoolSummary(42, "saved_story", "A description", "series", true, 3, posts.map { it.id })

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun allPoolSurfacesToggleTheSameSavedPoolWithoutClearingProgress() {
        val savedProgress = runBlocking { progress.save(pool.id, 8, 1, 3, { false }) }
        var surface by mutableStateOf(Surface.Browser)
        var browserOpen = false
        var detailOpenPost = false
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val ids by bookmarks.bookmarkedIds.collectAsState()
                val rules = remember { Blacklist("") }
                val browser = remember(scope) {
                    PoolBrowserController(scope, loadPools = { _, _, _ -> listOf(pool) })
                }
                val detail = remember(scope) { PoolDetailController(scope, loadBatch = postBatch { posts }) }
                val cache = remember(scope) { ArtworkConnectionsCache(scope) }
                val noteCache = remember { NotesCache() }
                val toggle: (PoolSummary, String?, String?) -> Unit = { summary, cover, filter ->
                    scope.launch { bookmarks.toggle(summary, cover, filter) }
                }
                when (surface) {
                    Surface.Browser -> PoolBrowserScreen(
                        controller = browser, bookmarkedIds = ids,
                        onToggleBookmark = { summary, cover, filter -> toggle(summary, cover, filter) },
                        onOpenPool = { browserOpen = true },
                    )
                    Surface.Detail -> PoolDetailScreen(
                        pool = pool, site = Site.E621, controller = detail,
                        downloadAction = rememberPoolDownloadAction({ pool.toArtworkPool() }, { posts }, PoolReadingPolicy(false, rules)),
                        poolBookmarked = pool.id in ids, onTogglePoolBookmark = { toggle(pool, null, null) },
                        back = {}, openPost = { detailOpenPost = true },
                    )
                    Surface.Reader -> ArtworkPoolReader(
                        site = Site.E621, poolId = pool.id, currentPost = 8, policy = PoolReadingPolicy(false, rules),
                        media = MediaPreferences(), cache = cache, noteCache = noteCache, loadPool = { pool.toArtworkPool() },
                        loadBatch = { PoolBatchFetchResult.from(it, posts, Site.E621) }, loadNotes = { emptyList() }, showNotes = false, onToggleShowNotes = {},
                        close = {}, poolBookmarked = pool.id in ids, onTogglePoolBookmark = { toggle(it, null, null) },
                    )
                }
            }
        }

        val save = context.getString(R.string.pool_bookmarks_save)
        val remove = context.getString(R.string.pool_bookmarks_remove)
        waitForAction(save)
        compose.onNodeWithContentDescription(save).performClick()
        waitForAction(remove)
        compose.runOnIdle {
            assertFalse(browserOpen)
            surface = Surface.Detail
        }
        assertEquals("A description", runBlocking { PoolBookmarkRepository(store, Site.E621).load().single().description })

        compose.onNodeWithContentDescription(remove).performClick()
        waitForAction(save)
        compose.runOnIdle {
            assertFalse(detailOpenPost)
            surface = Surface.Reader
        }
        assertFalse(runBlocking { PoolBookmarkRepository(store, Site.E621).isBookmarked(pool.id) })

        waitForAction(save)
        compose.onNodeWithContentDescription(save).performClick()
        waitForAction(remove)
        assertTrue(runBlocking { PoolBookmarkRepository(store, Site.E621).isBookmarked(pool.id) })
        compose.onNodeWithContentDescription(remove).performClick()
        waitForAction(save)
        assertEquals(savedProgress, runBlocking { progress.load(pool.id) })
        assertFalse(runBlocking { PoolBookmarkRepository(store, Site.E621).isBookmarked(pool.id) })
    }

    private fun waitForAction(description: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }
    }

    private enum class Surface { Browser, Detail, Reader }
}
