package net.exyz.app.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.state.PreferenceState
import net.exyz.app.state.SiteSession
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.navigation.AppRoute
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class PreferenceReadinessUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val cacheDirectory = TemporaryFolder(context.cacheDir)
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val site = Site.E621
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    @Volatile private var settingsMode: String = "ok"
    private val commentRequests = AtomicInteger()

    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            return when (op.getValue("op").jsonPrimitive.content) {
                "verify" -> """{"ok":{"id":7,"name":"Reader"}}"""
                "settings", "save_settings" -> when (settingsMode) {
                    "network", "auth", "denied" -> """{"err":{"code":"$settingsMode"}}"""
                    "limited" -> """{"err":{"code":"limited","http_status":429,"retry_after_ms":1500}}"""
                    "other" -> """{"ok":{"id":8,"name":"Other","enable_safe_mode":true,"blacklisted_tags":"other_tag"}}"""
                    else -> """{"ok":{"id":7,"name":"Reader","enable_safe_mode":false,"blacklisted_tags":"secret_blocked_tag","blacklist_users":true,"show_post_statistics":true,"hide_comments":false,"comment_threshold":12}}"""
                }
                "post" -> """{"ok":{"id":42,"rating":"s","score":99,"favorite_count":55,"description":"Detail description","artists":["artist_a"]}}"""
                "comments" -> {
                    commentRequests.incrementAndGet()
                    """{"ok":[
                        {"id":1,"post_id":42,"creator_id":17,"creator_name":"VisibleAuthor","body":"Visible","created_at":"now","score":12,"is_hidden":false},
                        {"id":2,"post_id":42,"creator_id":18,"creator_name":"LowAuthor","body":"Low","created_at":"now","score":3,"is_hidden":false}
                    ]}"""
                }
                "pools", "notes" -> """{"ok":[]}"""
                "search" -> """{"ok":[]}"""
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> error("Unexpected op ${op["op"]}")
            }
        }
        override fun cancel(requestId: Long) = Unit
    })

    private fun newContainer() = SiteSessionContainer(
        site, CredentialStore(context, site), SiteLibraryRepositories(context, db, site),
        GalleryGateway(site, native), CommentGateway(site, native), PreferencesGateway(site, settings, native),
        OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
        accountSession = GalleryAccountSession(), scope = scope,
    )

    private var activeContainer: SiteSessionContainer? = null

    @After fun close() {
        compose.runOnIdle { activeContainer?.release() }
        db.close()
    }

    private fun text(resId: Int) = compose.onNodeWithText(context.getString(resId)).also {
        val value = context.getString(resId)
        compose.waitUntil(5000) { compose.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun cachedFilterShowsNoticeWithoutLeakingDetailsAndHidesEditing(): Unit = runBlocking {
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"secret_blocked_tag","blockAuthors":true}""")
        settingsMode = "network"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "super-secret-api-key", "7"))
        }
        val state = withTimeout(5000) { container.session.preferences.state.first { it.filterReady } }
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, state.origin)
        assertFalse(state.ready)

        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(container.session.preferences, signedIn = true, site = site)
                }
            }
        }
        text(R.string.pref_cached_filter).assertIsDisplayed()
        compose.onNodeWithText("super-secret-api-key", substring = true).assertDoesNotExist()
        compose.onNodeWithText("secret_blocked_tag", substring = true).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.pref_filters)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.pref_posts)).assertDoesNotExist()
    }

    @Test fun cachedFilterPostDetailShowsNoticeAndHidesCommentsAndStats(): Unit = runBlocking {
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"secret_blocked_tag","blockAuthors":true}""")
        settingsMode = "network"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "super-secret-api-key", "7"))
        }
        val state = withTimeout(5000) { container.session.preferences.state.first { it.filterReady } }
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, state.origin)
        assertFalse(state.ready)

        showGallery(container, AppRoute.PostDetail(42))
        text(R.string.pref_cached_filter).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.comments_title)).assertDoesNotExist()
        compose.onNodeWithText("99", substring = true).assertDoesNotExist()
        compose.onNodeWithText("55", substring = true).assertDoesNotExist()
        compose.onNodeWithText("super-secret-api-key", substring = true).assertDoesNotExist()
        compose.onNodeWithText("secret_blocked_tag", substring = true).assertDoesNotExist()
        assertEquals(0, commentRequests.get())

        val preferences = container.session.preferences
        settingsMode = "ok"
        withContext(Dispatchers.Main) { preferences.refresh() }
        text(R.string.comments_title).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pref_cached_filter)).assertDoesNotExist()
        compose.waitUntil(5000) { commentRequests.get() == 1 }

        settingsMode = "network"
        withContext(Dispatchers.Main) { preferences.refresh() }
        val offline = withTimeout(5000) { preferences.state.first { it.error != null } }
        assertEquals(12, offline.fullPreferences?.threshold)
        text(R.string.comments_title).performClick()
        compose.waitUntil(5000) { compose.onAllNodes(hasText("VisibleAuthor")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("VisibleAuthor").assertIsDisplayed()
        compose.onNodeWithText("LowAuthor").assertDoesNotExist()
        assertEquals(1, commentRequests.get())
    }

    private fun showGallery(container: SiteSessionContainer, route: AppRoute) {
        val stack = NavBackStack<AppRoute>(AppRoute.Browse, route)
        val downloads = DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("Unexpected") }, coroutineScope = scope)
        compose.setContent {
            MaterialTheme {
                GalleryApp(site, container, settings, db, downloads, updates, backupActions = {}, backStack = stack, selectSite = {})
            }
        }
    }

    @Test fun bookmarksFollowFilterAvailabilityWhileFullPreferencesStayUnavailable(): Unit = runBlocking {
        settingsMode = "network"
        val container = newContainer().also { activeContainer = it }
        val bookmarks = container.libraries.bookmarks
        bookmarks.toggleBookmark(Post(
            site = site, id = 77, rating = "s", tags = listOf("comic"), artists = emptyList(),
            preview = "", sample = "", original = "", video = "", ext = "png", width = 8, height = 8,
            score = 0, favorites = 0, description = "", favorited = false,
        ))
        assertEquals(77L, bookmarks.load().single().id)
        val preferences = container.session.preferences
        withContext(Dispatchers.Main) { container.session.switchAccount(Credentials("Reader", "key", "7")) }
        withTimeout(5000) { preferences.state.first { it.error != null } }
        showGallery(container, AppRoute.Bookmarks)
        text(R.string.bookmarks_posts_tab).assertIsDisplayed()
        compose.onNodeWithText("77", substring = true).assertDoesNotExist()

        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":true,"blocked":"","blockAuthors":false}""")
        withContext(Dispatchers.Main) { preferences.refresh() }
        text(R.string.pref_cached_filter).assertIsDisplayed()
        compose.onNodeWithText("77", substring = true).assertIsDisplayed()

        settingsMode = "denied"
        withContext(Dispatchers.Main) { preferences.refresh() }
        withTimeout(5000) { preferences.state.first { it.error == R.string.denied } }
        compose.onNodeWithText("77", substring = true).assertDoesNotExist()
        assertEquals(77L, bookmarks.load().single().id)
    }

    @Test fun authRefusalShowsActionableSignInAndHidesSettings(): Unit = runBlocking {
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"secret_blocked_tag","blockAuthors":true}""")
        settingsMode = "auth"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "expired-key", "7"))
        }
        val state = withTimeout(5000) { container.session.preferences.state.first { it.error != null } }
        assertFalse(state.filterReady)
        assertFalse(state.ready)
        assertEquals(FilterPolicyOrigin.UNKNOWN, state.origin)

        var signInClicks = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(
                        container.session.preferences,
                        signedIn = true,
                        site = site,
                        onSignIn = { signInClicks++ },
                    )
                }
            }
        }
        text(R.string.auth_error).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pref_cached_filter)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.pref_filters)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.pref_posts)).assertDoesNotExist()
        text(R.string.sign_in).performClick()
        assertEquals(1, signInClicks)
    }

    @Test fun denialRevokesOnlyTheRefusedAccountsFilterAcrossDiskReopen(): Unit = runBlocking {
        val file = cacheDirectory.root.resolve("settings.preferences_pb")
        suspend fun reopen(account: String, mode: String): PreferenceState {
            settingsMode = mode
            val job = SupervisorJob()
            val worker = CoroutineScope(job + Dispatchers.IO)
            try {
                val store = PreferenceDataStoreFactory.create(scope = worker) { file }
                val gateway = PreferencesGateway(site, SettingsRepository(store, worker), native)
                val session = SiteSession(site, worker, GalleryGateway(site, native), gateway)
                session.switchAccount(Credentials(account, "key"))
                return withTimeout(5000) { session.preferences.state.first { !it.loading } }
            } finally {
                job.cancelAndJoin()
            }
        }
        assertTrue(reopen("Reader", "ok").ready)
        assertTrue(reopen("Other", "other").ready)
        assertTrue(reopen("Reader", "network").isCachedFilter)
        assertEquals(R.string.denied, reopen("Reader", "denied").error)
        assertEquals(FilterPolicyOrigin.UNKNOWN, reopen("Reader", "network").origin)
        assertEquals("other_tag", reopen("Other", "network").filterPolicy?.blocked)
        assertTrue(reopen("Reader", "ok").ready)
        assertTrue(reopen("Reader", "network").isCachedFilter)
    }

    @Test fun savingWithExpiredCredentialsClosesAccessAndShowsSignIn(): Unit = runBlocking {
        val container = newContainer().also { activeContainer = it }
        val session = container.session
        val auth = Credentials("Reader", "key", "7")
        val record = DownloadRecord(
            site = site.id, postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = "file:///12.png", rating = "s", tags = listOf("comic"),
        )
        withContext(Dispatchers.Main) { session.switchAccount(auth) }
        withTimeout(5000) { session.preferences.state.first { it.ready } }
        assertTrue(session.canReadOffline(record))
        var signIns = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(session.preferences, signedIn = true, site = site, onSignIn = { signIns++ })
                }
            }
        }
        text(R.string.pref_posts).performClick()
        text(R.string.pref_hide).performClick()
        settingsMode = "auth"
        text(R.string.pref_save).performClick()
        val refused = withTimeout(5000) { session.preferences.state.first { it.error != null } }
        assertEquals(R.string.auth_error, refused.error)
        assertFalse(refused.ready)
        assertFalse(refused.filterReady)
        assertFalse(session.canReadOffline(record))
        assertTrue(session.poolReadingPolicy().siteAccessDenied)
        text(R.string.auth_error).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pref_posts)).assertDoesNotExist()
        text(R.string.sign_in).performClick()
        assertEquals(1, signIns)

        settingsMode = "network"
        withContext(Dispatchers.Main) { session.switchAccount(auth) }
        val offline = withTimeout(5000) { session.preferences.state.first { it.error != null } }
        assertEquals(FilterPolicyOrigin.UNKNOWN, offline.origin)
        assertFalse(session.canReadOffline(record))
    }

    @Test fun readerPreferenceGateOffersSignInOnAuthError() {
        var retried = 0
        var signedIn = 0
        compose.setContent {
            MaterialTheme {
                ReaderPreferenceGate(
                    preferences = PreferenceState(error = R.string.auth_error),
                    retry = { retried++ },
                    login = { signedIn++ },
                    content = { error("Should not render content") },
                )
            }
        }
        text(R.string.auth_error).assertIsDisplayed()
        text(R.string.retry).performClick()
        text(R.string.sign_in).performClick()
        assertEquals(1, retried)
        assertEquals(1, signedIn)
    }

    @Test fun refreshFailureKeepsFullPreferenceSectionsVisibleWithoutCachedNotice(): Unit = runBlocking {
        settingsMode = "ok"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "key", "7"))
        }
        withTimeout(5000) { container.session.preferences.state.first { it.ready } }
        settingsMode = "network"
        withContext(Dispatchers.Main) { container.session.preferences.refresh() }
        val failed = withTimeout(5000) { container.session.preferences.state.first { it.error != null } }
        assertTrue(failed.ready)
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, failed.origin)

        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(container.session.preferences, signedIn = true, site = site)
                }
            }
        }
        text(R.string.network_error).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.pref_cached_filter)).assertDoesNotExist()
        text(R.string.pref_filters).assertIsDisplayed()
        text(R.string.pref_posts).assertIsDisplayed()
        text(R.string.retry).assertIsDisplayed()
    }

    @Test fun failedInitialLoadOffersRetryAndRecoversWithoutSwitchingAccounts(): Unit = runBlocking {
        settingsMode = "network"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "key", "7"))
        }
        withTimeout(5000) { container.session.preferences.state.first { it.error == R.string.network_error } }
        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(container.session.preferences, signedIn = true, site = site)
                }
            }
        }
        text(R.string.network_error).assertIsDisplayed()
        settingsMode = "ok"
        text(R.string.retry).performClick()
        val recovered = withTimeout(5000) { container.session.preferences.state.first { it.ready } }
        assertTrue(recovered.filterReady)
        assertEquals(FilterPolicyOrigin.REMOTE_CONFIRMED, recovered.origin)
        text(R.string.pref_filters).assertIsDisplayed()
        text(R.string.pref_posts).assertIsDisplayed()
    }

    @Test fun deniedRefusalOffersSignInAndRetryOnGateAndPreferenceSections(): Unit = runBlocking {
        settingsMode = "denied"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "key", "7"))
        }
        withTimeout(5000) { container.session.preferences.state.first { it.error == R.string.denied } }
        var signIns = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(
                        container.session.preferences,
                        signedIn = true,
                        site = site,
                        onSignIn = { signIns++ },
                    )
                }
            }
        }
        text(R.string.denied).assertIsDisplayed()
        text(R.string.retry).assertIsDisplayed()
        text(R.string.sign_in).performClick()
        assertEquals(1, signIns)
    }

    @Test fun rateLimitedCachedFilterDisablesRetryDuringCooldownThenRecovers(): Unit = runBlocking {
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"cat","blockAuthors":false}""")
        settingsMode = "network"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(Credentials("Reader", "key", "7"))
        }
        withTimeout(5000) { container.session.preferences.state.first { it.isCachedFilter } }
        settingsMode = "limited"
        withContext(Dispatchers.Main) { container.session.onNetworkRecovered() }
        withTimeout(5000) {
            container.session.preferences.state.first { it.error == R.string.limited && it.retryAfterMs > 0L }
        }
        compose.setContent {
            MaterialTheme {
                Column {
                    PreferenceSections(container.session.preferences, signedIn = true, site = site)
                }
            }
        }
        text(R.string.pref_cached_filter).assertIsDisplayed()
        val expectedWait = context.getString(R.string.vote_wait, 2)
        val expectedWait1 = context.getString(R.string.vote_wait, 1)
        compose.onNode(hasText(expectedWait) or hasText(expectedWait1)).assertIsDisplayed()
        text(R.string.retry).assertIsNotEnabled()
        withTimeout(5000) { container.session.preferences.state.first { it.retryAfterMs == 0L } }
        text(R.string.retry).assertIsEnabled()
        settingsMode = "ok"
        text(R.string.retry).performClick()
        withTimeout(5000) { container.session.preferences.state.first { it.ready } }
        compose.onNodeWithText(context.getString(R.string.pref_cached_filter)).assertDoesNotExist()
        text(R.string.pref_filters).assertIsDisplayed()
    }

    @Test fun androidNetworkRecoveryMonitorRegistersAndUnregistersCleanly() {
        val monitor = net.exyz.app.data.AndroidNetworkRecoveryMonitor(context)
        val stop = monitor.start {}
        stop()
        stop()
    }
}
