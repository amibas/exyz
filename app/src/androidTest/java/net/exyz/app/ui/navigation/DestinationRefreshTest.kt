package net.exyz.app.ui.navigation

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.FilterPolicyOrigin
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

    private data class ListCall(
        val op: String,
        val tags: String,
        val safeOnly: Boolean,
        val username: String,
        val page: Int = 1,
    )

    private enum class DestinationCase(
        val safeId: Long,
        val explicitId: Long,
        val op: String,
        val safeTags: String = "",
        val unsafeTags: String = "",
        val marksReadOnOpen: Boolean = false,
    ) {
        DISCOVERY(safeId = 11, explicitId = 12, op = "search", safeTags = "rating:s", unsafeTags = ""),
        SEARCH(
            safeId = 11,
            explicitId = 12,
            op = "search",
            safeTags = "blue fox rating:s",
            unsafeTags = "blue fox",
        ),
        POPULAR(safeId = 31, explicitId = 32, op = "popular"),
        FAVORITES(safeId = 21, explicitId = 22, op = "favorites"),
        SUBSCRIPTIONS(
            safeId = 11,
            explicitId = 12,
            op = "search",
            safeTags = "artist_a rating:s",
            unsafeTags = "artist_a",
            marksReadOnOpen = true,
        );

        fun initialStack(): NavBackStack<AppRoute> = when (this) {
            DISCOVERY -> NavBackStack(AppRoute.Browse)
            SEARCH -> NavBackStack(AppRoute.Browse, AppRoute.Search("blue fox"))
            POPULAR -> NavBackStack(AppRoute.Browse, AppRoute.Popular)
            FAVORITES -> NavBackStack(AppRoute.Browse, AppRoute.Favorites)
            SUBSCRIPTIONS -> NavBackStack(AppRoute.Browse, AppRoute.Subscriptions)
        }

        fun expectedCall(safe: Boolean, username: String) =
            ListCall(op, if (safe) safeTags else unsafeTags, safe, username)
    }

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
        val listCalls = CopyOnWriteArrayList<ListCall>()
        val failNextPopular = AtomicBoolean(false)
        val failNextSearch = AtomicBoolean(false)
        val failNextList = AtomicBoolean(false)
        @Volatile var settingsMode: String = "ok"
        @Volatile var remoteSafe: Boolean = true
        @Volatile var remoteBlocked: String = ""
        @Volatile var allowSearch: CompletableDeferred<Unit>? = null
        @Volatile var allowSecondSettings: CompletableDeferred<Unit>? = null
        val secondSettingsStarted = AtomicBoolean(false)
        private fun post(id: Long, rating: String = "s") =
            """{"id":$id,"rating":"$rating","original":"${image.toURI()}","sample":"${image.toURI()}","preview":"${image.toURI()}","ext":"png","width":4,"height":4,"artists":["artist_a"],"tags":["comic"]}"""
        private val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                requests += opJson
                val op = Json.parseToJsonElement(opJson).jsonObject
                return when (op.getValue("op").jsonPrimitive.content) {
                    "settings" -> when {
                        username == "Second" -> {
                            secondSettingsStarted.set(true)
                            allowSecondSettings?.let { gate -> runBlocking { withTimeout(15_000) { gate.await() } } }
                            """{"ok":{"id":8,"name":"Second","enable_safe_mode":true,"blacklisted_tags":"","blacklist_users":false}}"""
                        }
                        settingsMode != "ok" -> """{"err":{"code":"$settingsMode"}}"""
                        else -> """{"ok":{"id":7,"name":"First","enable_safe_mode":$remoteSafe,"blacklisted_tags":"$remoteBlocked","blacklist_users":false}}"""
                    }
                    "search" -> {
                        val tags = op.getValue("tags").jsonPrimitive.content
                        val isListQuery = !tags.startsWith("id:") && "-id:" !in tags
                        val failed = failNextSearch.get() || (isListQuery && failNextList.get())
                        if (isListQuery) {
                            searchTags += tags
                            listCalls += ListCall("search", tags, "rating:s" in tags, username)
                            allowSearch?.let { gate -> runBlocking { withTimeout(15_000) { gate.await() } } }
                        }
                        if (failed) """{"err":{"code":"network"}}"""
                        else """{"ok":[${post(11, "s")},${post(12, "e")}]}"""
                    }
                    "popular" -> {
                        val failed = failNextPopular.get() || failNextList.get()
                        val safe = op["safe_only"]?.jsonPrimitive?.content == "true"
                        listCalls += ListCall("popular", "", safe, username)
                        if (failed) """{"err":{"code":"network"}}"""
                        else """{"ok":[${post(31, "s")},${post(32, "e")}]}"""
                    }
                    "favorites" -> {
                        val failed = failNextList.get()
                        val safe = op["safe_only"]?.jsonPrimitive?.content == "true"
                        listCalls += ListCall("favorites", "", safe, username, op.getValue("page").jsonPrimitive.content.toInt())
                        if (failed) """{"err":{"code":"network"}}"""
                        else """{"ok":{"posts":[${post(21, "s")},${post(22, "e")}],"raw_count":2}}"""
                    }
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

        suspend fun seedReadingRecords(): ReadingProgress {
            libraries.artistSubscriptions.subscribe("artist_a")
            libraries.artistSubscriptions.updateLastSeen(mapOf("artist_a" to 5L))
            libraries.poolBookmarks.toggle(PoolSummary(42, "Chapter", "", "series", true, 1, listOf(11)), null, null)
            val progress = ReadingProgress(site, 42, 11, 0, 1, false, 100L)
            libraries.readingProgress.save(progress)
            return progress
        }

        fun assertPersisted(
            progress: ReadingProgress,
            history: List<BrowsingHistoryEntry> = emptyList(),
            readPostIds: Set<Long> = emptySet(),
        ) = runBlocking {
            assertEquals(history, libraries.browsingHistory.readSnapshot())
            assertEquals(progress, libraries.readingProgress.readSnapshot().single())
            val subscription = libraries.artistSubscriptions.readSnapshot().single()
            assertEquals("artist_a", subscription.artistTag)
            assertEquals(5L, subscription.lastSeenPostId)
            assertEquals(readPostIds, subscription.readPostIds)
        }

        override fun close() {
            allowSearch?.complete(Unit)
            allowSecondSettings?.complete(Unit)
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
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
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
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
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
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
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
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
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
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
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
    fun leavingSelectedArtistMarksOnlyPresentedPostsReadWhileRefreshPreservesHistoryAndProgress() {
        Harness().use { h ->
            val progress = runBlocking { h.seedReadingRecords() }
            fun badge(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
            val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.Subscriptions)
            compose.setContent {
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
            }
            waitForText("#11")
            compose.onNodeWithText("#12").assertDoesNotExist()
            h.assertPersisted(progress)
            compose.runOnIdle {
                h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = ""))
            }
            waitForText("#12")
            h.assertPersisted(progress)

            val artist = compose.onNodeWithTag("subscriptions_filter_artist_a")
            artist.performClick()
            artist.assertIsSelected()
            compose.waitUntil(8_000) { badge("post_new_badge_12").isDisplayed() }
            badge("post_new_badge_11").assertIsDisplayed()
            badge("subscriptions_unread_artist_a").assertIsDisplayed()
            h.assertPersisted(progress)

            // GalleryApp handles departure before it changes the stack.
            val browse = targetContext.getString(R.string.browse)
            val browseAction = (hasText(browse) or hasContentDescription(browse)) and hasClickAction()
            compose.onAllNodes(browseAction).onFirst().assertIsDisplayed().performClick()
            compose.waitUntil(8_000) { compose.onNode(hasText(browse) and !hasClickAction()).isDisplayed() }
            val readIds = setOf(11L, 12L)
            compose.waitUntil(8_000) { h.libraries.artistSubscriptions.subscriptions.value.single().readPostIds == readIds }
            h.assertPersisted(progress, readPostIds = readIds)

            compose.onNodeWithContentDescription(targetContext.getString(R.string.open_menu)).performClick()
            val subscriptions = hasText(targetContext.getString(R.string.subscriptions)) and hasAnyAncestor(hasScrollAction())
            compose.onNode(subscriptions).performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(8_000) { compose.onNodeWithTag("subscriptions_filter_all").isDisplayed() }
            compose.onNodeWithTag("subscriptions_filter_all").assertIsSelected()
            waitForText("#12")
            for (id in listOf(11, 12)) {
                compose.onNodeWithText("#$id").assertIsDisplayed()
                badge("post_new_badge_$id").assertDoesNotExist()
            }
            badge("subscriptions_unread_artist_a").assertDoesNotExist()
            badge("subscriptions_unread_all").assertDoesNotExist()
            h.assertPersisted(progress, readPostIds = readIds)
        }
    }

    @Test fun discoveryShowsOneStatusWhileLoadingAndRefreshing() =
        verifyLoadingFeedback(DestinationCase.DISCOVERY)

    @Test fun searchShowsOneStatusWhileLoadingAndRefreshing() =
        verifyLoadingFeedback(DestinationCase.SEARCH)

    private fun verifyLoadingFeedback(case: DestinationCase) {
        Harness().use { h ->
            val stack = case.initialStack()
            val loading = targetContext.getString(R.string.loading_art)
            fun waitForLoading() {
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithContentDescription(loading).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription(loading).assertIsDisplayed()
            }
            h.allowSearch = CompletableDeferred()
            compose.setContent {
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
            }
            waitForLoading()
            h.allowSearch?.complete(Unit)
            waitForText("#11")
            compose.onNodeWithContentDescription(loading).assertDoesNotExist()

            h.allowSearch = CompletableDeferred()
            compose.runOnIdle {
                h.container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = false, blocked = ""))
            }
            waitForLoading()
            compose.onNodeWithText("#11").assertIsDisplayed()
            compose.onNodeWithText("#12").assertDoesNotExist()
            h.allowSearch?.complete(Unit)
            waitForText("#12")
            compose.onNodeWithContentDescription(loading).assertDoesNotExist()
            assertEquals(listOf(case.safeTags, case.unsafeTags), h.searchTags.toList())
        }
    }

    @Test fun discoveryConsistentAcrossPolicyAndActivityChanges() =
        verifyDestinationConsistency(DestinationCase.DISCOVERY)

    @Test fun searchConsistentAcrossPolicyAndActivityChanges() =
        verifyDestinationConsistency(DestinationCase.SEARCH)

    @Test fun popularConsistentAcrossPolicyAndActivityChanges() =
        verifyDestinationConsistency(DestinationCase.POPULAR)

    @Test fun favoritesConsistentAcrossPolicyAndActivityChanges() =
        verifyDestinationConsistency(DestinationCase.FAVORITES)

    @Test fun subscriptionsConsistentAcrossPolicyAndActivityChanges() =
        verifyDestinationConsistency(DestinationCase.SUBSCRIPTIONS)

    private fun verifyDestinationConsistency(case: DestinationCase) {
        Harness().use { h ->
            val initialProgress = runBlocking {
                h.settings.setConfirmedFilters(h.site, "id:7", """{"id":7,"safe":true,"blocked":"","blockAuthors":false}""")
                h.seedReadingRecords()
            }

            h.settingsMode = "network"
            runBlocking {
                withContext(Dispatchers.Main) { h.container.session.switchAccount(Credentials("First", "k1", "7")) }
                withTimeout(5_000) { h.container.session.preferences.state.first { it.isCachedFilter } }
            }
            h.listCalls.clear()

            val stack = case.initialStack()
            val nav = AppNavigator(stack)
            val safeLabel = "#${case.safeId}"
            val explicitLabel = "#${case.explicitId}"
            val detailLabel = targetContext.getString(R.string.view_original)
            val retryLabel = targetContext.getString(R.string.retry)
            val aboutLabel = targetContext.getString(R.string.about_summary)

            fun updateRemotePolicy(safe: Boolean = h.remoteSafe, blocked: String = h.remoteBlocked) {
                h.remoteSafe = safe
                h.remoteBlocked = blocked
                compose.runOnIdle { h.container.session.preferences.refresh() }
                compose.waitUntil(8_000) {
                    val state = h.container.session.preferences.state.value
                    !state.loading && state.ready && state.value.safe == safe && state.value.blocked == blocked
                }
            }

            compose.setContent {
                ExyzTheme { GalleryApp(h.container, h.settings, h.downloads, h.updates, {}, stack) {} }
            }

            // 1. Cached-filter initial load: 1 request for this destination only, Room unchanged.
            waitForText(safeLabel)
            compose.waitForIdle()
            compose.onNodeWithText(explicitLabel).assertDoesNotExist()
            assertEquals(listOf(case.expectedCall(safe = true, username = "First")), h.listCalls.toList())
            h.assertPersisted(initialProgress)

            // 2. Upgrade cached filter to full remote preferences with the same safe mode: 0 list requests.
            h.listCalls.clear()
            h.settingsMode = "ok"
            h.remoteSafe = true
            h.remoteBlocked = ""
            compose.runOnIdle { h.container.session.onNetworkRecovered() }
            compose.waitUntil(8_000) {
                val state = h.container.session.preferences.state.value
                state.ready && !state.loading && state.origin == FilterPolicyOrigin.REMOTE_CONFIRMED
            }
            compose.waitForIdle()
            compose.onNodeWithText(safeLabel).assertIsDisplayed()
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())
            h.assertPersisted(initialProgress)

            // 3. Blacklist hide and reveal with unchanged safe mode: 0 list requests, Room unchanged.
            updateRemotePolicy(safe = true, blocked = "comic")
            compose.waitUntil(8_000) { compose.onAllNodesWithText(safeLabel).fetchSemanticsNodes().isEmpty() }
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())
            h.assertPersisted(initialProgress)

            updateRemotePolicy(safe = true, blocked = "")
            waitForText(safeLabel)
            compose.waitForIdle()
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())
            h.assertPersisted(initialProgress)

            // 4. Deliberate open records history and marks the Post read only on Subscriptions.
            //    Relaxing safe mode under PostDetail refreshes once immediately and returning reloads 0 times.
            compose.onNodeWithText(safeLabel).performSemanticsAction(SemanticsActions.OnClick)
            waitForText(detailLabel)
            compose.waitUntil(8_000) { h.libraries.browsingHistory.history.value.singleOrNull()?.postId == case.safeId }
            val expectedReads = if (case.marksReadOnOpen) setOf(case.safeId) else emptySet()
            if (case.marksReadOnOpen) {
                compose.waitUntil(8_000) { h.libraries.artistSubscriptions.subscriptions.value.single().readPostIds == expectedReads }
            }
            val historyAfterOpen = runBlocking { h.libraries.browsingHistory.readSnapshot() }
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())

            updateRemotePolicy(safe = false)
            compose.waitUntil(8_000) { h.listCalls.size == 1 }
            compose.waitForIdle()
            assertEquals(listOf(case.expectedCall(safe = false, username = "First")), h.listCalls.toList())
            compose.onNodeWithContentDescription(targetContext.getString(R.string.back)).performClick()
            waitForText(explicitLabel)
            compose.waitForIdle()
            assertEquals(listOf(case.expectedCall(safe = false, username = "First")), h.listCalls.toList())
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)

            // 5. Tighten back to safe, then fail relax refresh (keep safe post + Retry) and recover on Retry.
            h.listCalls.clear()
            updateRemotePolicy(safe = true)
            compose.waitUntil(8_000) { h.listCalls.size == 1 }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(explicitLabel).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(safeLabel).assertIsDisplayed()
            assertEquals(listOf(case.expectedCall(safe = true, username = "First")), h.listCalls.toList())

            h.listCalls.clear()
            h.failNextList.set(true)
            updateRemotePolicy(safe = false)
            waitForText(retryLabel)
            compose.onNodeWithText(safeLabel).assertIsDisplayed()
            compose.onNodeWithText(explicitLabel).assertDoesNotExist()
            assertEquals(listOf(case.expectedCall(safe = false, username = "First")), h.listCalls.toList())

            h.failNextList.set(false)
            compose.onNodeWithText(retryLabel).performClick()
            waitForText(explicitLabel)
            compose.waitForIdle()
            assertEquals(
                listOf(
                    case.expectedCall(safe = false, username = "First"),
                    case.expectedCall(safe = false, username = "First"),
                ),
                h.listCalls.toList(),
            )
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)

            // 6. Inactive destination (About): multiple policy changes issue 0 requests, return coalesces to 1.
            compose.runOnIdle {
                h.listCalls.clear()
                nav.openAbout()
            }
            waitForText(aboutLabel)
            compose.runOnIdle { h.container.session.safeOnly.value = true }
            compose.waitForIdle()
            compose.runOnIdle { h.container.session.safeOnly.value = false }
            compose.waitForIdle()
            compose.runOnIdle { h.container.session.safeOnly.value = true }
            compose.waitForIdle()
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())

            compose.runOnIdle { nav.pop() }
            compose.waitUntil(8_000) { h.listCalls.size == 1 }
            waitForText(safeLabel)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(explicitLabel).fetchSemanticsNodes().isEmpty() }
            compose.waitForIdle()
            assertEquals(listOf(case.expectedCall(safe = true, username = "First")), h.listCalls.toList())
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)

            // 7. PoolDetail reading overlay keeps destination active: relax sends 1 request, return sends 0.
            compose.runOnIdle {
                h.listCalls.clear()
                nav.openPoolDetail(42)
            }
            waitForText("Chapter")
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())
            compose.runOnIdle { h.container.session.safeOnly.value = false }
            compose.waitUntil(8_000) { h.listCalls.size == 1 }
            compose.waitForIdle()
            assertEquals(listOf(case.expectedCall(safe = false, username = "First")), h.listCalls.toList())

            compose.runOnIdle { nav.pop() }
            waitForText(explicitLabel)
            compose.waitForIdle()
            assertEquals(listOf(case.expectedCall(safe = false, username = "First")), h.listCalls.toList())
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)

            // 8. Account switch under PoolDetail gates requests until Second's policy confirms, then loads once.
            compose.runOnIdle {
                h.listCalls.clear()
                nav.openPoolDetail(42)
            }
            waitForText("Chapter")
            val gate = CompletableDeferred<Unit>()
            h.allowSecondSettings = gate
            h.secondSettingsStarted.set(false)
            compose.runOnIdle { h.container.session.switchAccount(Credentials("Second", "k2", "8")) }
            compose.waitUntil(8_000) { h.secondSettingsStarted.get() }
            compose.waitForIdle()
            assertEquals(emptyList<ListCall>(), h.listCalls.toList())
            compose.onNodeWithText(safeLabel).assertDoesNotExist()
            compose.onNodeWithText(explicitLabel).assertDoesNotExist()

            gate.complete(Unit)
            compose.waitUntil(8_000) { h.listCalls.size == 1 }
            waitForText(safeLabel)
            compose.waitForIdle()
            compose.onNodeWithText(explicitLabel).assertDoesNotExist()
            assertEquals(listOf(case.expectedCall(safe = true, username = "Second")), h.listCalls.toList())
            h.assertPersisted(initialProgress, historyAfterOpen, expectedReads)
        }
    }
}
