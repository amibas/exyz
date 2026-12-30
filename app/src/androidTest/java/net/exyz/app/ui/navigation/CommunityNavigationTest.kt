package net.exyz.app.ui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import net.exyz.app.data.AndroidDownloadStore
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageRef
import net.exyz.app.model.PoolPageRequest
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.about.TestPreferencesDataStore
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

class CommunityNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val site = Site.E621
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    private val allowSecondAccount = CompletableDeferred<Unit>()
    private val secondSearches = ConcurrentLinkedQueue<String>()
    private val historyClock = AtomicLong(1_000)
    private val coveredSearchStarted = CompletableDeferred<Unit>()
    private val releaseCoveredSearch = CompletableDeferred<Unit>()
    private val coveredSearchReturned = CompletableDeferred<Unit>()
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val id = op["id"]?.jsonPrimitive?.content
            return when (op.getValue("op").jsonPrimitive.content) {
                "verify" -> if (username == "Second") """{"ok":{"id":8,"name":"Second"}}"""
                    else """{"ok":{"id":7,"name":"Reader"}}"""
                "settings" -> {
                    if (username == "Second") {
                        runBlocking { withTimeout(15_000) { allowSecondAccount.await() } }
                        return """{"ok":{"id":8,"name":"Second"}}"""
                    }
                    val blocked = if (apiKey == "filtered") "userid:17" else ""
                    """{"ok":{"id":7,"name":"Reader","show_post_statistics":true,"blacklisted_tags":"$blocked","blacklist_users":true}}"""
                }
                "pool" -> """{"ok":{"id":5,"name":"Series","category":"series","creator_id":17,"creator_name":"Creator"}}"""
                "post" -> when {
                    id == "1" -> """{"ok":{"id":1,"rating":"s","uploader_id":17,"uploader_name":"Uploader"}}"""
                    id == "101" && apiKey == "expired" -> """{"err":{"code":"auth","http_status":401}}"""
                    id == "101" && username == "Second" -> """{"err":{"code":"denied","http_status":403}}"""
                    else -> """{"ok":{"id":$id,"rating":"s","vote":0}}"""
                }
                "comments" -> if (op["post_id"]?.jsonPrimitive?.content == "1") {
                    """{"ok":[{"id":8,"post_id":1,"creator_id":17,"creator_name":"Commenter","body":"Hello","created_at":"now","score":3,"is_hidden":false}]}"""
                } else """{"ok":[]}"""
                "user_profile" -> """{"ok":{"id":$id,"name":"Owner $id"}}"""
                "public_favorites" -> when {
                    op["owner_id"]?.jsonPrimitive?.content != "18" -> """{"err":{"code":"denied","http_status":403}}"""
                    username == "Second" -> """{"ok":{"posts":[{"id":304,"rating":"s"}],"raw_count":1}}"""
                    else -> """{"ok":{"posts":[{"id":101,"rating":"s"},{"id":303,"rating":"s"}],"raw_count":2}}"""
                }
                "search" -> {
                    val tags = op.getValue("tags").jsonPrimitive.content
                    if ((username == "Second" || apiKey == "replacement") && !tags.startsWith("id:") && "-id:" !in tags) {
                        secondSearches += tags
                    }
                    when {
                        "delayed" in tags && apiKey == "expired" -> {
                            coveredSearchStarted.complete(Unit)
                            runBlocking { withTimeout(20_000) { releaseCoveredSearch.await() } }
                            coveredSearchReturned.complete(Unit)
                            """{"ok":[{"id":901,"rating":"s"}]}"""
                        }
                        "delayed" in tags -> """{"ok":[{"id":205,"rating":"s"}]}"""
                        "user_id:17" in tags && username == "Second" -> """{"ok":[{"id":301,"rating":"s"},{"id":302,"rating":"s"}]}"""
                        "user_id:17" in tags -> """{"ok":[{"id":101,"rating":"s"},{"id":102,"rating":"s"}]}"""
                        "bear" in tags -> """{"ok":[{"id":204,"rating":"s"}]}"""
                        "fox" in tags -> """{"ok":[{"id":203,"rating":"s"}]}"""
                        else -> """{"ok":[]}"""
                    }
                }
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "pools", "notes", "suggestions" -> """{"ok":[]}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> error("Unexpected operation ${op["op"]}")
            }
        }
        override fun cancel(requestId: Long) = Unit
    })
    private val container = SiteSessionContainer(
        site, CredentialStore(context, site), SiteLibraryRepositories(context, db, site, historyNow = historyClock::incrementAndGet),
        GalleryGateway(site, native), CommentGateway(site, native), PreferencesGateway(site, settings, native),
        OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
        accountSession = GalleryAccountSession(), scope = scope,
    )

    @After fun close() {
        allowSecondAccount.complete(Unit)
        releaseCoveredSearch.complete(Unit)
        compose.runOnIdle { container.release() }
        db.close()
    }

    private fun signIn(key: String, username: String = "Reader") = runBlocking {
        // Verify through the session without writing fixture credentials to the device.
        withContext(Dispatchers.Main) { container.session.signIn(username, key) {} }
        withTimeout(5000) { container.session.preferences.state.first { it.ready } }
    }

    private fun show(route: AppRoute): NavBackStack<AppRoute> {
        settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(layoutMode = GalleryLayoutMode.LIST)) }
        signIn("expired")
        val stack = NavBackStack<AppRoute>(AppRoute.Browse, route)
        val downloads = DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("Unexpected release request") }, coroutineScope = scope)
        compose.setContent {
            MaterialTheme {
                GalleryApp(site, container, settings, db, downloads, updates, backupActions = {}, backStack = stack, selectSite = {})
            }
        }
        return stack
    }

    @Test fun delayedSettlementAfterLogoutCannotChangeTheSiteLibrary() = runBlocking {
        signIn("active")
        val libraries = container.libraries
        val session = container.session
        val model = LibraryViewModel(session, libraries, settings, scope)
        val media = AndroidDownloadStore(context, db, settings)
        val snapshot = LiveBackupStore(context, settings, { libraries }, DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope))
        val post = container.galleryGateway.post(1, session.credentials.get())
        libraries.bookmarks.createFolder("Offline")
        check(libraries.bookmarks.bookmarkInFolder(post, libraries.bookmarks.folders.value.single().folderId))
        libraries.browsingHistory.record(post)
        libraries.poolBookmarks.toggle(PoolSummary(5, "Series", "", "series", true, 2, listOf(1, 2)), null, null)
        libraries.readingProgress.save(ReadingProgress(site, 5, 1, 0, 2, false, 7))
        check(libraries.artistSubscriptions.subscribe("artist_one"))
        libraries.artistSubscriptions.updateLastSeen(mapOf("artist_one" to 1L))
        check(media.save(listOf(DownloadRecord(site.id, 1, "one.png", "image/png", "", state = DownloadState.FAILED))))
        val before = snapshot.readLibrary(site, includeHistory = true)
        val downloads = media.load()
        assertEquals(1L, downloads.single().postId)
        val stale = PoolPageRequest(PoolOrderSnapshot(site, 5, 0, listOf(1, 2)), session.epoch.get(), PoolPageRef(2, 1), { true }) { true }
        withContext(Dispatchers.Main) { session.switchAccount(Credentials.ANONYMOUS) }
        withTimeout(5_000) { session.preferences.state.first { it.ready } }
        model.recordPoolReadingProgress(stale, PoolPageSettlement(2, 1, 2, true))
        assertEquals(before, snapshot.readLibrary(site, includeHistory = true))
        assertEquals(downloads, media.load())
    }

    @Test fun switchingAccountUnderPostKeepsSubmittedFiltersUntilExplicitSearch() {
        runBlocking { settings.setRecentSearches(site, "second", listOf("second recent")) }
        val stack = show(AppRoute.Search("user_id:17"))
        val nav = AppNavigator(stack)
        text(context.getString(R.string.advanced_search)).performClick()
        text(context.getString(R.string.advanced_min_score)).performScrollTo().performTextReplacement("5")
        text(context.getString(R.string.advanced_apply)).performClick()
        text("#102").performSemanticsAction(SemanticsActions.OnClick)
        text(context.getString(R.string.hint_post)).assertIsDisplayed()
        compose.waitUntil(8_000) { runBlocking { container.libraries.browsingHistory.readSnapshot().isNotEmpty() } }
        val history = runBlocking { container.libraries.browsingHistory.readSnapshot() }
        assertEquals(listOf(102L to 1_001L), history.map { it.postId to it.viewedAt })

        compose.runOnIdle { container.session.switchAccount(Credentials("Second", "other")) }
        compose.onNode(hasSetTextAction()).assertTextContains("user_id:17")
        compose.onNodeWithText(context.getString(R.string.hint_post)).assertDoesNotExist()
        compose.onNodeWithText("#101").assertDoesNotExist()
        compose.onNodeWithText("#102").assertDoesNotExist()
        text(context.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("bear")
        compose.onNode(hasSetTextAction()).performTextReplacement("blue fox")
        compose.runOnIdle {
            assertEquals("user_id:17", nav.activeSearchQuery())
            assertEquals(emptyList<String>(), secondSearches.toList())
            allowSecondAccount.complete(Unit)
        }
        compose.waitUntil(8_000) { secondSearches.isNotEmpty() }
        assertEquals(listOf("user_id:17 score:>=5"), secondSearches.toList())
        assertEquals(listOf("second recent"), runBlocking { settings.recentSearches(site, "second") })
        compose.onNode(hasSetTextAction()).assertTextContains("blue fox")
        compose.onNodeWithContentDescription(context.getString(R.string.search)).performClick()
        text("#203").assertIsDisplayed()
        compose.onNodeWithText("#101").assertDoesNotExist()
        compose.onNodeWithText("#102").assertDoesNotExist()
        assertEquals(listOf("user_id:17 score:>=5", "blue fox score:>=5"), secondSearches.toList())
        compose.waitUntil(8_000) { runBlocking { settings.recentSearches(site, "second").firstOrNull() == "blue fox" } }
        assertEquals(listOf("blue fox", "second recent"), runBlocking { settings.recentSearches(site, "second") })
        compose.runOnIdle { nav.pop() }
        text("#302").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("blue fox")
        text(context.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
        compose.onNodeWithText("#101").assertDoesNotExist()
        compose.onNodeWithText("#102").assertDoesNotExist()
        assertEquals(listOf("user_id:17 score:>=5", "blue fox score:>=5"), secondSearches.toList())
        assertEquals(history, runBlocking { container.libraries.browsingHistory.readSnapshot() })
        assertEquals(listOf("blue fox", "second recent"), runBlocking { settings.recentSearches(site, "second") })
        text(context.getString(R.string.advanced_search_count, 1)).performClick()
        text(context.getString(R.string.advanced_min_score)).performScrollTo().assertTextContains("5")
    }

    @Test fun sameNameSwitchRefreshesCoveredSearchesOnlyOnBackAndKeepsEachDraft() {
        val nav = AppNavigator(show(AppRoute.Search("user_id:17")))
        text(context.getString(R.string.advanced_search)).performClick()
        text(context.getString(R.string.advanced_min_score)).performScrollTo().performTextReplacement("5")
        text(context.getString(R.string.advanced_apply)).performClick()
        text("#102").assertIsDisplayed()
        fun submit(draft: String) {
            compose.onNode(hasSetTextAction()).performTextReplacement(draft)
            compose.onNodeWithContentDescription(context.getString(R.string.search)).performClick()
        }
        submit("delayed")
        compose.waitUntil(8_000) { coveredSearchStarted.isCompleted }
        submit("bear")
        text("#204").performSemanticsAction(SemanticsActions.OnClick)
        text(context.getString(R.string.hint_post)).assertIsDisplayed()
        compose.runOnIdle { container.session.switchAccount(Credentials("Reader", "replacement")) }
        text("bear").assertIsDisplayed()
        text("#204").assertIsDisplayed()
        compose.waitUntil(8_000) { secondSearches.isNotEmpty() }
        releaseCoveredSearch.complete(Unit)
        compose.waitUntil(8_000) { coveredSearchReturned.isCompleted }
        fun queries() = secondSearches.map { it.substringBefore(" rating:") }
        assertEquals(listOf("bear score:>=5"), queries())
        compose.runOnIdle { nav.pop() }
        text("#205").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("bear")
        compose.onNodeWithText("#901").assertDoesNotExist()
        assertEquals(listOf("bear score:>=5", "delayed score:>=5"), queries())
        compose.runOnIdle { nav.pop() }
        text("#102").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("delayed")
        text(context.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
        assertEquals(listOf("bear score:>=5", "delayed score:>=5", "user_id:17 score:>=5"), queries())
    }

    @Test fun sameViewerRenewalClosesAdvancedSearchButKeepsTheDraftAndSubmittedQuery() {
        show(AppRoute.Search("user_id:17"))
        text("#102").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("blue fox")
        text(context.getString(R.string.advanced_search)).performClick()
        text(context.getString(R.string.advanced_min_score)).performScrollTo().performTextReplacement("5")
        signIn("replacement")
        compose.waitUntil(8_000) { secondSearches.isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.advanced_apply)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextContains("blue fox")
        assertEquals("user_id:17", secondSearches.single().substringBefore(" rating:"))
        compose.onNodeWithContentDescription(context.getString(R.string.search)).performClick()
        text("#203").assertIsDisplayed()
        assertEquals(listOf("user_id:17", "blue fox"), secondSearches.map { it.substringBefore(" rating:") })
    }

    @Test fun policyConfirmationDefersCoveredSubmissionAndPreservesDraftUntilSearch() {
        val stack = show(AppRoute.Search("user_id:17"))
        val nav = AppNavigator(stack)
        text("#102").assertIsDisplayed()
        compose.runOnIdle { container.session.switchAccount(Credentials("Second", "other")) }
        compose.onNode(hasSetTextAction()).performTextReplacement("dog")
        compose.onNode(hasSetTextAction()).performTextReplacement("blue fox")
        compose.runOnIdle { nav.openSearch("bear") }
        text("bear").assertIsDisplayed()
        assertEquals(emptyList<String>(), secondSearches.toList())
        allowSecondAccount.complete(Unit)
        text("#204").assertIsDisplayed()
        assertEquals("bear", secondSearches.single().substringBefore(" rating:"))
        compose.runOnIdle { nav.pop() }
        text("blue fox").assertIsDisplayed()
        compose.waitUntil(8_000) { secondSearches.size >= 2 }
        assertEquals(listOf("bear", "user_id:17"), secondSearches.map { it.substringBefore(" rating:") })
        compose.onNodeWithContentDescription(context.getString(R.string.search)).performClick()
        text("#203").assertIsDisplayed()
        assertEquals(listOf("bear", "user_id:17", "blue fox"), secondSearches.map { it.substringBefore(" rating:") })
        compose.runOnIdle { nav.pop() }
        text("blue fox").assertIsDisplayed()
        assertEquals(listOf("bear", "user_id:17", "blue fox"), secondSearches.map { it.substringBefore(" rating:") })
        compose.onNodeWithContentDescription(context.getString(R.string.search)).performClick()
        text("#203").assertIsDisplayed()
        assertEquals(listOf("bear", "user_id:17", "blue fox", "blue fox"), secondSearches.map { it.substringBefore(" rating:") })
    }

    private fun text(value: String) = compose.onNodeWithText(value).also {
        compose.waitUntil(5000) { compose.onAllNodes(hasText(value)).fetchSemanticsNodes().size == 1 }
    }

    private fun openFromUploaderAndRenew(key: String) {
        show(AppRoute.PostDetail(1))
        text(context.getString(R.string.user_profile_uploader, "Uploader")).performScrollTo().performClick()
        text("Owner 17").assertIsDisplayed()
        text(context.getString(R.string.user_profile_public_favorites)).performClick()
        text(context.getString(R.string.user_profile_favorites_unavailable)).assertIsDisplayed()
        text(context.getString(R.string.user_profile_uploads)).performClick()
        text("#101").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        text(context.getString(R.string.sign_in)).performClick()
        text(context.getString(R.string.username)).assertIsDisplayed()
        signIn(key)
    }

    @Test fun renewalFromPostKeepsBothNeighborsAndReturnsToTheSameProfileTab() {
        openFromUploaderAndRenew("renewed")
        val next = context.getString(R.string.next_artwork)
        compose.waitUntil(5000) { compose.onAllNodes(hasText(next) and isEnabled()).fetchSemanticsNodes().size == 1 }
        text(next).performScrollTo().performClick()
        text("#102").assertIsDisplayed()
        text(context.getString(R.string.previous_artwork)).performScrollTo().performClick()
        text("#101").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        text(context.getString(R.string.user_profile_uploads)).assertIsSelected()
        text("#102").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        text(context.getString(R.string.user_profile_uploader, "Uploader")).performScrollTo().assertIsDisplayed()
    }

    @Test fun renewedBlacklistHidesUploadsEvenWhenDetailOmitsUploader() {
        openFromUploaderAndRenew("filtered")
        text(context.getString(R.string.user_profile_uploads)).assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.hint_post)).assertDoesNotExist()
        compose.onNodeWithText("#101").assertDoesNotExist()
        assertEquals(null, container.postCache.get(101))
    }

    @Test fun deniedLoginWithDifferentViewerReturnsToOriginalPublicFavoritesWithFreshResults() {
        show(AppRoute.UserProfile(18))
        text(context.getString(R.string.user_profile_public_favorites)).performClick()
        text("#303").assertIsDisplayed()
        text("#101").performSemanticsAction(SemanticsActions.OnClick)
        text(context.getString(R.string.sign_in)).performClick()
        text(context.getString(R.string.username)).assertIsDisplayed()
        allowSecondAccount.complete(Unit)
        signIn("other", "Second")
        text("#304").assertIsDisplayed()
        text(context.getString(R.string.user_profile_public_favorites)).assertIsSelected()
        compose.onNodeWithText("#101").assertDoesNotExist()
        compose.onNodeWithText("#303").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.hint_post)).assertDoesNotExist()
    }

    @Test fun poolCreatorOpensProductionProfile() {
        show(AppRoute.PoolDetail(5))
        text(context.getString(R.string.user_profile_creator, "Creator")).performClick()
        text("Owner 17").assertIsDisplayed()
    }

    @Test fun commentAuthorOpensProductionProfile() {
        show(AppRoute.PostDetail(1))
        text(context.getString(R.string.comments_title)).performScrollTo().performClick()
        text("Commenter").performClick()
        text("Owner 17").assertIsDisplayed()
    }
}
