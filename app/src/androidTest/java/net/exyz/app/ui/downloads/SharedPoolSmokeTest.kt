package net.exyz.app.ui.downloads

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.data.*
import net.exyz.app.model.*
import net.exyz.app.state.DownloadFilter
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.pools.PoolBookmarksScreen
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.resolvePoolBookmarkStart
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.navigation3.runtime.NavBackStack
import net.exyz.app.ui.AppRouteBackStackSaver

internal object SmokeFixture {
    var context: Context? = null
    var database: AppDatabase? = null
    var settings: SettingsRepository? = null
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val requests = ConcurrentLinkedQueue<String>()
    val native = NativeClient(transport = object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            requests += opJson
            throw java.io.IOException("offline")
        }
        override fun cancel(requestId: Long) = Unit
    })
}

@Composable
private fun SharedPoolSmokeHost() {
        val context = SmokeFixture.context ?: return
        val database = requireNotNull(SmokeFixture.database)
        val settings = requireNotNull(SmokeFixture.settings)
        val downloads = remember { DownloadCoordinator(context, database, settings, OkHttpClient(), SmokeFixture.native, SmokeFixture.scope) }
        val progress = remember { ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621) }
        val bookmarks = remember { PoolBookmarkRepository(RoomPoolBookmarkStore(database.poolBookmarkDao()), Site.E621) }
            val scope = rememberCoroutineScope()
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) { NavBackStack<AppRoute>(AppRoute.Downloads) }
            val gateway = remember { GalleryGateway(Site.E621, SmokeFixture.native) }
            val resolver = remember { OfflineNotesResolver(OfflineNotesRepository(RoomOfflineNotesStore(database.offlineNoteDao()), Site.E621), Site.E621) }
            val navigator = remember { AppNavigator(stack) }
            var ready by remember { mutableStateOf(false) }
            val progressList by progress.progress.collectAsStateWithLifecycle()
            val bookmarkList by bookmarks.bookmarks.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { downloads.initialize(); progress.load(); bookmarks.load(); ready = true }
            ExyzTheme {
                if (ready) when (val route = navigator.current) {
                    AppRoute.Downloads -> {
                        var filter by remember { mutableStateOf(DownloadFilter()) }
                        androidx.compose.foundation.layout.Column {
                            Button(onClick = { filter = DownloadFilter(query = "shared") }) { Text("Search shared") }
                            Button(onClick = { navigator.openDestination(net.exyz.app.ui.navigation.Destination.Bookmarks) }) { Text("Pool bookmarks") }
                            DownloadsScreen(
                                Site.E621, downloads, filter, PoolReadingPolicy(true, Blacklist("blocked"), offlineOnly = true), remember { SnackbarHostState() },
                                onOpenDetails = {},
                                onOpenPool = { pool, post -> navigator.openPoolReader(pool, post, offlineOnly = true) },
                                readingProgress = progressList.associateBy { it.poolId },
                            )
                        }
                    }
                    AppRoute.Bookmarks -> PoolBookmarksScreen(
                        bookmarkList, progressList.associateBy { it.poolId }, null, PaddingValues(), null,
                        onOpenPool = {}, onQuickRead = { bookmark ->
                            scope.launch {
                                val records = downloadedPoolRecords(downloads.records.value.values, Site.E621, bookmark.poolId)
                                val start = resolvePoolBookmarkStart(null, records, progress.load(bookmark.poolId), PoolReadingPolicy(true, Blacklist("blocked"))) { error("offline") }
                                if (start != null) navigator.openPoolReader(start.poolId, start.startPostId, start.offlineOnly)
                            }
                        },
                    )
                    is AppRoute.PoolReader -> ArtworkPoolReader(
                        site = Site.E621, poolId = route.poolId, currentPost = route.startPostId,
                        policy = PoolReadingPolicy(true, Blacklist("blocked"), offlineOnly = route.offlineOnly), media = MediaPreferences(),
                        cache = remember { ArtworkConnectionsCache(scope) }, noteCache = remember { NotesCache() },
                        loadPool = { gateway.poolSummary(it, Credentials.ANONYMOUS).toArtworkPool() },
                        loadBatch = { error("Offline reader requested Posts") },
                        loadNotes = { gateway.notes(it.id, Credentials.ANONYMOUS) },
                        loadOfflineNotes = resolver::loadOffline,
                        onRefreshNotes = { downloads.refreshOfflineNotesSingle(Site.E621, it) },
                        showNotes = true, onToggleShowNotes = {}, close = { navigator.pop() },
                        loadProgress = progress::load,
                        onPageSettled = { settled ->
                            progress.save(route.poolId, settled.postId, settled.pageIndex, settled.totalPosts, confirmedEnd, stillReadable)
                        },
                        downloadRecords = downloads.records, resolveDisplayUri = downloads::displayUri,
                    )
                    else -> Unit
                }
            }
}

class SharedPoolSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "shared-smoke-${System.nanoTime()}"
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private val media = mutableListOf<File>()
    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    @After fun cleanUp() {
        callbacks?.let { (target.applicationContext as Application).unregisterActivityLifecycleCallbacks(it) }
        compose.activityRule.scenario.close()
        if (::database.isInitialized) database.close()
        if (::context.isInitialized) {
            context.deleteDatabase(name)
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            context.filesDir.deleteRecursively()
        }
        media.forEach(File::delete)
        SmokeFixture.context = null
        SmokeFixture.database = null
        SmokeFixture.settings = null
    }

    private fun attachHost(content: @Composable () -> Unit) {
        fun attach(activity: ComponentActivity) = activity.setContent(content = content)
        callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is ComponentActivity) attach(activity)
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }.also { (target.applicationContext as Application).registerActivityLifecycleCallbacks(it) }
        compose.activityRule.scenario.onActivity { attach(it) }
    }

    @Test fun browseContinuesAtTheDistantSavedPageAndReturnsToDetail() {
        PoolGalleryFixture().use { gallery ->
            gallery.orderReady.complete(Unit)
            attachHost { gallery.Show(AppRoute.Pools) }
            fun waitFor(text: String) {
                compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            }
            waitFor("Online chapter")
            compose.onNodeWithText("Online chapter").performClick()
            val resume = target.getString(R.string.pool_detail_continue_reading, 65, 100)
            compose.waitUntil(8000) { compose.onAllNodes(hasText(resume) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(resume).performClick()
            waitFor(target.getString(R.string.artwork_page_number, 65, 100))
            compose.waitUntil(8_000) { gallery.progress().updatedAt > 1L }
            assertEquals(64, gallery.progress().lastPageIndex)
            assertFalse(gallery.progress().completed)
            gallery.moveSavedPage()
            val before = gallery.progress()
            compose.activityRule.scenario.recreate()
            waitFor(target.getString(R.string.artwork_page_number, 65, 100))
            compose.waitUntil(8000) {
                compose.onAllNodesWithContentDescription(target.getString(R.string.post, 65)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEquals(before, gallery.progress())
            assertFalse(gallery.requests.any { "\"op\":\"pool\"" in it })
            compose.onNodeWithContentDescription(target.getString(R.string.back)).performClick()
            waitFor(resume)
            assertEquals(1, gallery.requests.count { "id:61,62,63,64,65,66,67,68,69,70,71,72" in it })
        }
    }

    @Test fun sharedPoolActionsProgressNotesAndBookmarkSurviveHostRecreation() = runBlocking {
        context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = target.cacheDir.resolve(name).also { it.mkdirs() }
            override fun getSharedPreferences(key: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        database = AppDatabase.create(context, name)
        val settings = SettingsRepository.create(target, SmokeFixture.scope)
        fun page(id: Long, vararg pools: PoolMembership): DownloadRecord {
            val file = File.createTempFile("shared-smoke-$id", ".png", target.cacheDir)
            media += file
            file.writeBytes(Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", Base64.DEFAULT))
            return DownloadRecord(
            site = Site.E621.id, postId = id, filename = "$id.png", mime = "image/png", sourceUrl = "",
                state = DownloadState.DONE, localUri = file.toURI().toString(), rating = "s", ext = "png",
                tags = listOf(when (id) { 12L -> "shared"; 13L -> "blocked"; else -> "first" }), artists = listOf("Page $id"),
                width = 400, height = 400, hasNotes = true,
            ).withSelections(false, pools.toList())
        }
        val a = PoolMembership(42, "Forest", 0, 3)
        val b = PoolMembership(43, "River", 0, 2)
        val records = listOf(
            page(11, a), page(12, a.copy(poolPosition = 1), b), page(13, b.copy(poolPosition = 1)),
            page(14, a.copy(poolPosition = 2)).copy(width = null, height = null, hasNotes = null),
        )
        assertTrue(AndroidDownloadStore(context, database, settings).save(records))
        val notes = OfflineNotesRepository(RoomOfflineNotesStore(database.offlineNoteDao()), Site.E621)
        notes.save(11, listOf(Note(11, 11, 20, 20, 80, 80, true, "First translation")))
        notes.save(12, listOf(Note(12, 12, 20, 20, 80, 80, true, "Shared translation")))
        val pool = PoolSummary(43, "River", "", "", true, 2, listOf(12, 13))
        PoolBookmarkRepository(RoomPoolBookmarkStore(database.poolBookmarkDao()), Site.E621).toggle(pool, null, null)
        SmokeFixture.requests.clear()
        SmokeFixture.context = context
        SmokeFixture.database = database
        SmokeFixture.settings = settings
        attachHost { SharedPoolSmokeHost() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Forest").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Forest").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 11)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(target.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 12)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(target.getString(R.string.note_item, 12)).performClick()
        compose.onNodeWithText("Shared translation").assertIsDisplayed()
        withTimeout(10_000) {
            while (ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621).load(42)?.lastPostId != 12L) {
                delay(10)
            }
        }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(target.getString(R.string.artwork_page_number, 2, 3)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 12)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(target.getString(R.string.note_item, 12)).performClick()
        compose.onNodeWithText("Shared translation").assertIsDisplayed()
        compose.onNodeWithContentDescription(target.getString(R.string.artwork_next_page)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(target.getString(R.string.artwork_page_number, 3, 3)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(target.getString(R.string.download_refresh_notes)).assertDoesNotExist()
        compose.onNodeWithText(target.getString(R.string.retry_notes)).assertDoesNotExist()
        withTimeout(10_000) {
            val saved = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621)
            while (saved.load().single { it.poolId == 42L }.lastPostId != 14L) delay(10)
        }
        val openImage = target.getString(R.string.open_image)
        compose.onNode(SemanticsMatcher("Open downloaded image") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == openImage
        }).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithContentDescription(target.getString(R.string.close_image_viewer)).assertIsDisplayed()
        compose.onNodeWithText(target.getString(R.string.download_refresh_notes)).assertDoesNotExist()
        compose.onNodeWithText(target.getString(R.string.retry_notes)).assertDoesNotExist()
        compose.onNodeWithContentDescription(target.getString(R.string.close_image_viewer)).performClick()
        compose.onNodeWithContentDescription(target.getString(R.string.artwork_previous_page)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 12)).fetchSemanticsNodes().isNotEmpty() }
        withTimeout(10_000) {
            val saved = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621)
            while (saved.load().single { it.poolId == 42L }.lastPostId != 12L) delay(10)
        }
        compose.onNodeWithContentDescription(target.getString(R.string.back)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("River").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Search shared").performClick()
        compose.onNodeWithText("River").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 12)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(target.getString(R.string.artwork_next_page)).assertIsNotEnabled()
        withTimeout(10_000) {
            while (ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621).load(43)?.lastPostId != 12L) {
                delay(10)
            }
        }
        compose.onNodeWithContentDescription(target.getString(R.string.back)).performClick()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Forest").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription(target.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete)).performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete_pool_retained, "12.png"), substring = true).assertIsDisplayed()
        compose.onNodeWithText(target.getString(R.string.cancel)).performClick()
        compose.onAllNodesWithContentDescription(target.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(target.getString(R.string.download_view_details)).performClick()
        compose.onAllNodesWithContentDescription(target.getString(R.string.more_actions))[1].performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete)).performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete_message, "12.png")).assertIsDisplayed()
        compose.onNodeWithText(target.getString(R.string.download_delete)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Page 12").fetchSemanticsNodes().isEmpty() }
        val retained = AndroidDownloadStore(context, database, settings).load().single { it.postId == 12L }
        assertEquals(listOf(43L), retained.memberships.map { it.poolId })
        assertNotNull(loadStoredOfflineNotes(database, Site.E621, 12))
        compose.onNodeWithContentDescription(target.getString(R.string.back)).performClick()
        compose.onAllNodesWithContentDescription(target.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete)).performClick()
        compose.onNodeWithText(target.getString(R.string.download_delete)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Forest").fetchSemanticsNodes().isEmpty() }
        assertNotNull(loadStoredOfflineNotes(database, Site.E621, 12))
        compose.onNodeWithText("Pool bookmarks").performClick()
        compose.onNodeWithText(target.getString(R.string.pool_bookmarks_progress, 1, 2)).assertIsDisplayed()
        compose.onNodeWithText(target.getString(R.string.pool_bookmarks_continue)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(target.getString(R.string.note_item, 12)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(target.getString(R.string.note_item, 12)).performClick()
        compose.onNodeWithText("Shared translation").assertIsDisplayed()
        val saved = ReadingProgressRepository(RoomReadingProgressStore(database.readingProgressDao()), Site.E621)
        assertEquals(12L, saved.load(42)?.lastPostId)
        assertEquals(1, saved.load(42)?.lastPageIndex)
        assertEquals(0, saved.load(43)?.lastPageIndex)
        assertTrue(SmokeFixture.requests.toString(), SmokeFixture.requests.isEmpty())
    }
}
