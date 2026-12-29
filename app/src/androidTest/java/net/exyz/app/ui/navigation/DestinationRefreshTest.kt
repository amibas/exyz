package net.exyz.app.ui.navigation

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class DestinationRefreshTest {
    @get:Rule val compose = createComposeRule()
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext

    private class Harness : AutoCloseable {
        private val target = InstrumentationRegistry.getInstrumentation().targetContext
        private val name = "dest-refresh-${System.nanoTime()}"
        private val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = target.cacheDir.resolve(name).also { it.mkdirs() }
            override fun getSharedPreferences(key: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        private val image = context.filesDir.resolve("p.png").also { file ->
            file.outputStream().use {
                Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        val site = Site.E621
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settings = SettingsRepository(TestPreferencesDataStore(), scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("unexpected update") }, coroutineScope = scope)
        val requests = CopyOnWriteArrayList<String>()
        val searchTags = CopyOnWriteArrayList<String>()
        val failNextPopular = AtomicBoolean(false)
        val failNextSearch = AtomicBoolean(false)
        private fun post(id: Long, rating: String = "s") =
            """{"id":$id,"rating":"$rating","original":"${image.toURI()}","sample":"${image.toURI()}","preview":"${image.toURI()}","ext":"png","width":4,"height":4,"artists":["artist_a"],"tags":["comic"]}"""
        private val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                requests += opJson
                val op = Json.parseToJsonElement(opJson).jsonObject
                return when (op.getValue("op").jsonPrimitive.content) {
                    "search" -> {
                        val tags = op.getValue("tags").jsonPrimitive.content
                        if (!tags.startsWith("id:") && "-id:" !in tags) searchTags += tags
                        if (failNextSearch.get()) """{"err":{"code":"network"}}"""
                        else """{"ok":[${post(11, "s")},${post(12, "e")}]}"""
                    }
                    "popular" -> {
                        if (failNextPopular.get()) """{"err":{"code":"network"}}"""
                        else """{"ok":[${post(31, "s")},${post(32, "e")}]}"""
                    }
                    "favorites" -> """{"ok":{"posts":[${post(21, "s")}],"raw_count":1}}"""
                    "post" -> """{"ok":${post(op.getValue("id").jsonPrimitive.content.toLong(), "s")}}"""
                    "pool" -> """{"ok":{"id":42,"name":"Chapter","category":"series","post_count":1,"post_ids":[11]}}"""
                    "pools" -> """{"ok":[{"id":42,"name":"Chapter","category":"series","post_count":1,"post_ids":[11]}]}"""
                    "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                    else -> """{"ok":[]}"""
                }
            }
            override fun cancel(requestId: Long) = Unit
        })
        val libraries = SiteLibraryRepositories(context, db, site)
        val container = SiteSessionContainer(
            site, CredentialStore(context, site), libraries, GalleryGateway(site, native), CommentGateway(site, native),
            PreferencesGateway(site, settings, native), OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site),
            NotesCache(), accountSession = GalleryAccountSession(), scope = scope,
        )
        val downloads = DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope) { false }

        init {
            runBlocking {
                settings.edit {
                    it.copy(galleryDisplay = GalleryDisplaySettings(titleMode = ThumbnailTitleMode.ID))
                        .updateContent(site) { content -> content.copy(safeOnly = false) }
                }
                withTimeout(5_000) {
                    settings.settings.first {
                        it.galleryDisplay.titleMode == ThumbnailTitleMode.ID && !it.contentFor(site).safeOnly
                    }
                }
            }
            container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        }

        fun popularCount() = requests.count { "\"op\":\"popular\"" in it }

        override fun close() {
            container.release()
            scope.cancel()
            db.close()
            context.filesDir.deleteRecursively()
            target.deleteSharedPreferences(name)
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun returningFromPostAndPoolDetailDoesNotReloadAndRelaxFailureShowsRetryWithEligiblePosts() {
        Harness().use { h ->
            val stack = NavBackStack<AppRoute>(AppRoute.Browse)
            compose.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#11")
            val initialSearches = h.searchTags.size
            compose.runOnIdle {
                h.searchTags.clear()
                AppNavigator(stack).openPost(11, PostDetailSource.BROWSE)
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithContentDescription(targetContext.getString(R.string.back)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(targetContext.getString(R.string.back)).performClick()
            waitForText("#11")
            compose.runOnIdle { assertEquals(emptyList<String>(), h.searchTags) }

            compose.runOnIdle {
                AppNavigator(stack).openPoolDetail(42)
            }
            waitForText("Chapter")
            compose.onNodeWithContentDescription(targetContext.getString(R.string.back)).performClick()
            waitForText("#11")
            compose.runOnIdle { assertEquals(emptyList<String>(), h.searchTags) }

            // Relax safe mode while refresh fails: keep #11 and show Retry banner.
            h.failNextSearch.set(true)
            compose.runOnIdle { h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = "")) }
            val retryLabel = targetContext.getString(R.string.retry)
            waitForText(retryLabel)
            compose.onNodeWithText("#11").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(1, h.searchTags.size)
                h.failNextSearch.set(false)
            }
            compose.onNodeWithText(retryLabel).performClick()
            waitForText("#12")
            assertTrue(initialSearches >= 1)
            assertEquals(2, h.searchTags.size)
        }
    }

    @Test
    fun readerReturnsThroughPreferenceGateWithoutRewritingProgressAndExplicitReopenStillCounts() {
        Harness().use { h ->
            val stack = NavBackStack<AppRoute>(AppRoute.Browse)
            val nav = AppNavigator(stack)
            val progress = h.libraries.readingProgress
            val prefs = h.container.session.preferences
            compose.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#11")
            compose.runOnIdle { nav.openPoolReader(42, 11) }
            compose.waitUntil(5_000) { progress.progress.value.singleOrNull()?.lastPostId == 11L }
            val opened = progress.progress.value.single()
            compose.runOnIdle { prefs.clear() }
            waitForText(targetContext.getString(R.string.network_error))
            compose.runOnIdle { prefs.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "")) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(targetContext.getString(R.string.post, 11)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnIdle { nav.pop() }
            waitForText("#11")
            assertEquals(opened, runBlocking { progress.readSnapshot().single() })
            compose.runOnIdle { nav.openPoolReader(42, 11) }
            compose.waitUntil(5_000) { progress.progress.value.single().updatedAt > opened.updatedAt }
            assertEquals(11L, progress.progress.value.single().lastPostId)
        }
    }

    @Test
    fun restoringPendingPostThenRevealingItDoesNotRecordHistoryUntilExplicitOpen() {
        Harness().use { h ->
            val prefs = h.container.session.preferences
            prefs.clear()
            val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.PostDetail(11))
            val nav = AppNavigator(stack)
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            compose.runOnIdle { prefs.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "")) }
            val detail = targetContext.getString(R.string.view_original)
            waitForText(detail)
            compose.runOnIdle { nav.pop() }
            waitForText("#11")
            assertTrue(runBlocking { h.libraries.browsingHistory.load() }.isEmpty())

            compose.onNodeWithText("#11").performSemanticsAction(SemanticsActions.OnClick)
            waitForText(detail)
            val history = h.libraries.browsingHistory.history
            compose.waitUntil(5_000) { history.value.singleOrNull()?.postId == 11L }
            val opened = history.value
            compose.runOnIdle { nav.openPoolDetail(42) }
            waitForText("Chapter")
            compose.runOnIdle { nav.pop() }
            waitForText(detail)
            compose.waitForIdle()
            assertEquals(opened, runBlocking { h.libraries.browsingHistory.load() })
        }
    }

    @Test
    fun nestedSearchDefersCoveredSearchUntilReturningToItsPostOrPool() {
        Harness().use { h ->
            val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.Search("blue fox"))
            val nav = AppNavigator(stack)
            fun safe(enabled: Boolean) = compose.runOnIdle {
                h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = enabled, blocked = ""))
            }
            val searches = h.searchTags
            safe(false)
            compose.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#12")
            assertEquals(listOf("blue fox"), searches)

            fun nestedSearch() {
                compose.runOnIdle {
                    searches.clear()
                    nav.openSearch("bear")
                }
                waitForText("#12")
                safe(true)
                compose.waitUntil(8_000) { "bear rating:s" in searches }
                compose.onNodeWithText("#12").assertDoesNotExist()
                safe(false)
                waitForText("#12")
                safe(true)
                compose.waitUntil(8_000) { searches.count { it == "bear rating:s" } == 2 }
                compose.runOnIdle {
                    assertEquals(listOf("bear", "bear rating:s", "bear", "bear rating:s"), searches)
                    searches.clear()
                    nav.pop()
                }
                // The reading overlay is active again while Search is still off screen.
                compose.waitUntil(8_000) { "blue fox rating:s" in searches }
                compose.runOnIdle { nav.pop() }
                waitForText("#11")
                compose.onNodeWithText("#12").assertDoesNotExist()
                assertEquals(listOf("blue fox rating:s"), searches)
                safe(false)
                waitForText("#12")
                assertEquals(listOf("blue fox rating:s", "blue fox"), searches)
            }

            compose.onNodeWithText("#11").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            nestedSearch()
            compose.runOnIdle { nav.openPoolDetail(42) }
            waitForText("Chapter")
            nestedSearch()
        }
    }

    @Test
    fun popularRetainsEligiblePostsAndShowsRetryWhenRefreshFailsAndCoalescesInactiveChanges() {
        Harness().use { h ->
            val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.Popular)
            compose.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#31")
            assertEquals(1, h.popularCount())

            // Fail refresh after relaxing safe mode: keep #31 and show Retry button.
            h.failNextPopular.set(true)
            compose.runOnIdle { h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = "")) }
            val retryLabel = targetContext.getString(R.string.retry)
            waitForText(retryLabel)
            compose.onNodeWithText("#31").assertIsDisplayed()
            compose.runOnIdle {
                h.failNextPopular.set(false)
            }
            compose.onNodeWithText(retryLabel).performClick()
            waitForText("#32")
            assertEquals(3, h.popularCount())

            // Move away, apply multiple intermediate changes (0 Popular requests), return (1 request).
            compose.runOnIdle { AppNavigator(stack).openDestination(Destination.Account) }
            compose.runOnIdle { h.requests.clear() }
            compose.runOnIdle { h.container.session.safeOnly.value = true }
            compose.runOnIdle { h.container.session.safeOnly.value = false }
            runBlocking {
                h.settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(pageSize = 60)) }
                withTimeout(5_000) { h.settings.settings.first { it.galleryDisplay.pageSize == 60 } }
            }
            compose.runOnIdle { assertEquals(h.requests.toString(), 0, h.popularCount()) }
            compose.runOnIdle { AppNavigator(stack).openDestination(Destination.Popular) }
            compose.waitUntil(8_000) { h.popularCount() >= 1 }
            compose.runOnIdle { assertEquals(h.requests.toString(), 1, h.popularCount()) }
            waitForText("#31")
        }
    }

    @Test
    fun leavingSelectedArtistUpdatesWatermarkWhileBackgroundReloadPreservesHistoryAndProgress() {
        Harness().use { h ->
            runBlocking {
                h.libraries.artistSubscriptions.subscribe("artist_a")
                h.libraries.artistSubscriptions.updateLastSeen(mapOf("artist_a" to 5L))
                h.libraries.poolBookmarks.toggle(PoolSummary(42, "Chapter", "", "series", true, 1, listOf(11)), null, null)
                h.libraries.readingProgress.save(ReadingProgress(h.site, 42, 11, 0, 1, false, 100L))
            }
            val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.Subscriptions)
            compose.setContent {
                ExyzTheme { GalleryApp(h.site, h.container, h.settings, h.db, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#11")
            // Background refresh on safe relax does not advance existing watermark or progress.
            compose.runOnIdle {
                h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = ""))
            }
            waitForText("#12")
            runBlocking {
                assertEquals(5L, h.libraries.artistSubscriptions.subscriptions.value.single().lastSeenPostId)
                assertEquals(100L, h.libraries.readingProgress.load(42)!!.updatedAt)
                assertTrue(h.libraries.browsingHistory.load().isEmpty())
            }
            // Select artist_a then leave Subscriptions: intentional mark-read advances watermark.
            compose.onNodeWithTag("subscriptions_filter_artist_a").performClick()
            waitForText("#12")
            compose.runOnIdle { AppNavigator(stack).openDestination(Destination.Browse) }
            compose.waitUntil(8_000) {
                runBlocking { h.libraries.artistSubscriptions.subscriptions.value.single().lastSeenPostId == 12L }
            }
        }
    }
}
