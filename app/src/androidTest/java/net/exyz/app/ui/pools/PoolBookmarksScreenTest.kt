package net.exyz.app.ui.pools

import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.model.PoolReadingPolicy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.data.NotesCache
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.toPoolSummary
import net.exyz.app.state.PoolDetailController
import net.exyz.app.ui.navigation.GalleryTopBar
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.rememberPoolDownloadAction
import org.junit.Rule
import org.junit.Test

class PoolBookmarksScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)
    private val bookmark = PoolBookmark(Site.E621, 42, "chapter_one", "A saved description", "series", 3, null, 1, 1)
    private val progress = ReadingProgress(Site.E621, 42, 8, 1, 3, false, 1)
    private val posts = listOf(savedPoolPost(7), savedPoolPost(8), savedPoolPost(9))
    private val pool = PoolSummary(42, "chapter_one", "Online description", "series", true, 3, posts.map { it.id })

    @Test
    fun quickReadConfirmsOncePerAttemptAndCarriesTheConfirmedPageIntoTheReader() {
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads()
            gallery.omitSaved = true
            gallery.confirmationTimeout = true
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.Bookmarks) }
            fun tap(text: String) {
                val nodes = compose.onAllNodes(hasText(text) and isEnabled())
                compose.waitUntil(8000) { nodes.fetchSemanticsNodes().indices.any { nodes[it].isDisplayed() } }
                nodes[nodes.fetchSemanticsNodes().indices.first { nodes[it].isDisplayed() }].performClick()
            }
            fun confirmations() = gallery.requests.count { "\"op\":\"post\"" in it }
            tap(label(R.string.pools))
            tap(label(R.string.pool_bookmarks_continue))
            val message = context.getString(R.string.pool_detail_target_inconclusive, 65)
            compose.waitUntil(8000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            org.junit.Assert.assertEquals(1, confirmations())
            org.junit.Assert.assertEquals(1L, gallery.progress().updatedAt)
            tap(label(R.string.bookmarks_posts_tab))
            compose.onNodeWithText(message).assertDoesNotExist()
            tap(label(R.string.pools))
            compose.onNodeWithText(message).assertIsDisplayed()
            gallery.timeout = true
            tap(label(R.string.retry))
            val failed = context.getString(R.string.pool_detail_target_failed, 65)
            compose.waitUntil(8000) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
            org.junit.Assert.assertEquals(1L, gallery.progress().updatedAt)
            gallery.timeout = false
            gallery.confirmationTimeout = false
            tap(label(R.string.retry))
            compose.waitUntil(8000) { gallery.progress().updatedAt > 1L }
            compose.onNodeWithText(context.getString(R.string.artwork_page_number, 65, 100)).assertIsDisplayed()
            org.junit.Assert.assertEquals(2, confirmations())
        }
    }

    @Test
    fun bookmarkCardAndQuickReadReachTheSameDistantPageInGallery() {
        PoolGalleryFixture().use { gallery ->
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.Bookmarks) }
            fun tap(text: String) {
                val nodes = compose.onAllNodes(hasText(text) and isEnabled())
                fun displayed() = nodes.fetchSemanticsNodes().indices.firstOrNull { nodes[it].isDisplayed() }
                compose.waitUntil(8_000) { displayed() != null }
                nodes[checkNotNull(displayed())].performClick()
            }
            tap(label(R.string.pools))
            tap("Saved chapter")
            tap(context.getString(R.string.pool_detail_continue_reading, 65, 100))
            val page = context.getString(R.string.artwork_page_number, 65, 100)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(page).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(label(R.string.back)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(page).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription(label(R.string.back)).performClick()
            tap(label(R.string.pool_bookmarks_continue))
            compose.waitUntil(8_000) { compose.onAllNodesWithText(page).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(page).assertIsDisplayed()
            org.junit.Assert.assertEquals(1, gallery.requests.count { "id:61,62,63,64,65,66,67,68,69,70,71,72" in it })
        }
    }
    @Test
    fun poolsTabHidesPostGridSettingsAndShowsItsOwnEmptyState() {
        var pools by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    GalleryTopBar(
                        destination = Destination.Bookmarks, hint = R.string.hint_local, openDrawer = {}, showMenu = false,
                        section = null, settingsPage = null, closeSection = {}, today = null, refresh = null,
                        manageSubscriptions = null, display = GalleryDisplaySettings(), useGlobal = true,
                        updateDisplay = {}, updateUseGlobal = {}, bookmarksPools = pools,
                    )
                    BookmarksSwitcher(pools) { pools = it }
                    if (pools) {
                        PoolBookmarksScreen(emptyList(), emptyMap(), null, PaddingValues(), null, {}, {})
                    } else {
                        Text("Saved post")
                    }
                }
            }
        }
        val settings = label(R.string.gallery_quick_settings_desc)
        compose.onNodeWithText("Saved post").assertIsDisplayed()
        compose.onNodeWithContentDescription(settings).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pools)).performClick()
        compose.onNodeWithText(label(R.string.pool_bookmarks_empty)).assertIsDisplayed()
        compose.onNodeWithText("Saved post").assertDoesNotExist()
        compose.onNodeWithContentDescription(settings).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.bookmarks_posts_tab)).performClick()
        compose.onNodeWithContentDescription(settings).assertIsDisplayed()
    }

    @Test
    fun rendersOfflineSnapshotAndOffersRestartForCompletedPool() {
        var completed by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                PoolBookmarksScreen(
                    listOf(bookmark), mapOf(42L to progress.copy(completed = completed)), null,
                    PaddingValues(0.dp), null, {}, {},
                )
            }
        }
        compose.onNodeWithText("chapter one").assertIsDisplayed()
        compose.onNodeWithText("A saved description").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pools_series)).assertIsDisplayed()
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.pools_post_count, 3, 3)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pools_cover_placeholder)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pool_bookmarks_progress, 2, 3)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pool_bookmarks_continue)).assertIsDisplayed()
        compose.runOnIdle { completed = true }
        compose.onNodeWithText(label(R.string.pool_bookmarks_completed)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pool_detail_start_reading)).assertIsDisplayed()
    }

    @Test
    fun quickReadWaitsForFiltersAndCancellationClearsTheOpeningState() {
        var request by mutableStateOf<PoolBookmark?>(bookmark)
        var ready by mutableStateOf(false)
        var cancel by mutableStateOf(true)
        var opened by mutableStateOf<Long?>(null)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        compose.setContent {
            val rules = Blacklist(if (ready) "id:8" else "")
            PoolQuickReadEffect(
                request = request, enabled = ready, policy = PoolReadingPolicy(false, rules),
                resolve = {
                    attempts.incrementAndGet()
                    if (cancel) throw kotlinx.coroutines.CancellationException("Session changed")
                    resolvePoolBookmarkStart(pool, emptyList(), progress, PoolReadingPolicy(false, rules)) { PoolBatchFetchResult.from(it, posts, Site.E621) }
                },
                onResolved = { _, route -> opened = route?.startPostId },
                onFinished = { if (request === it) request = null },
            )
        }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(0, attempts.get())
            ready = true
        }
        compose.waitUntil(5_000) { request == null }
        compose.runOnIdle {
            org.junit.Assert.assertNull(opened)
            cancel = false
            request = bookmark
        }
        compose.waitUntil(5_000) { opened == 9L }
    }

    @Test
    fun cancelledOnlineDetailFallsBackToTheSavedSnapshot() {
        val offline = bookmark.toPoolSummary()
        compose.setContent {
            val (online, loading) = rememberBookmarkedPoolDetail(offline, Site.E621, "reader") {
                throw kotlinx.coroutines.CancellationException("Session changed")
            }
            Text(if (loading) "Loading" else (online ?: offline).description)
        }
        compose.onNodeWithText(offline.description).assertIsDisplayed()
    }

    @Test
    fun cardOpensDetailAndQuickActionsOpenTheResolvedReaderPage() {
        var showDetail by mutableStateOf(false)
        var readerPage by mutableStateOf<Long?>(null)
        var finished by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val reading = progress.copy(completed = finished)
                val rules = Blacklist("")
                val loadPosts: suspend (String) -> List<net.exyz.app.model.Post> = { posts }
                val controller = androidx.compose.runtime.remember(scope) { PoolDetailController(scope, postBatch(loadPosts)) }
                val cache = androidx.compose.runtime.remember(scope) { ArtworkConnectionsCache(scope) }
                val noteCache = androidx.compose.runtime.remember { NotesCache() }
                val page = readerPage
                when {
                    showDetail -> PoolDetailScreen(
                        pool = bookmark.toPoolSummary(), site = Site.E621, controller = controller,
                        downloadAction = rememberPoolDownloadAction({ pool.toArtworkPool() }, loadPosts, PoolReadingPolicy(false, rules)),
                        localPosts = emptyList(), back = { showDetail = false }, openPost = {},
                    )
                    page != null -> ArtworkPoolReader(
                        site = Site.E621, poolId = pool.id, currentPost = page, policy = PoolReadingPolicy(false, rules),
                        media = MediaPreferences(), cache = cache, noteCache = noteCache,
                        loadPool = { pool.toArtworkPool() }, loadBatch = { PoolBatchFetchResult.from(it, posts, Site.E621) }, loadNotes = { emptyList() },
                        showNotes = false, onToggleShowNotes = {}, close = { readerPage = null },
                    )
                    else -> PoolBookmarksScreen(
                        bookmarks = listOf(bookmark), progress = mapOf(42L to reading), coverFilterKey = null,
                        bottomPadding = PaddingValues(), openingPool = null,
                        onOpenPool = { showDetail = true },
                        onQuickRead = {
                            scope.launch {
                                readerPage = resolvePoolBookmarkStart(pool, emptyList(), reading, PoolReadingPolicy(false, rules)) { PoolBatchFetchResult.from(it, posts, Site.E621) }?.startPostId
                            }
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("chapter one").performClick()
        compose.onNodeWithText(label(R.string.pool_bookmarks_pages_unavailable)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.back)).performClick()

        compose.onNodeWithText(label(R.string.pool_bookmarks_continue)).performClick()
        waitForPage(2)
        compose.onNodeWithText(label(R.string.pool_bookmarks_pages_unavailable)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.back)).performClick()
        compose.runOnIdle { finished = true }
        compose.onNodeWithText(label(R.string.pool_detail_start_reading)).performClick()
        waitForPage(1)
    }

    private fun waitForPage(page: Int) {
        val text = context.getString(R.string.artwork_page_number, page, 3)
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}

internal fun savedPoolPost(id: Long) = net.exyz.app.model.Post(
    id = id, preview = "", sample = "", original = "https://example.test/$id.png", video = "", ext = "jpg", width = 1, height = 1,
    score = 0, favorites = 0, rating = "s", artists = emptyList(), tags = emptyList(), description = "",
    favorited = false, site = Site.E621,
)
