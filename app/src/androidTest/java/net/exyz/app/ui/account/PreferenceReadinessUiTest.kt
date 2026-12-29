package net.exyz.app.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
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
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.model.FilterPolicyOrigin
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.state.PreferenceState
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

class PreferenceReadinessUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val site = Site.E621
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    @Volatile private var settingsMode: String = "ok"

    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            return when (op.getValue("op").jsonPrimitive.content) {
                "verify" -> """{"ok":{"id":7,"name":"Reader"}}"""
                "settings" -> when (settingsMode) {
                    "network" -> """{"err":{"code":"network"}}"""
                    "auth" -> """{"err":{"code":"auth"}}"""
                    else -> """{"ok":{"id":7,"name":"Reader","enable_safe_mode":false,"blacklisted_tags":"secret_blocked_tag","blacklist_users":true,"show_post_statistics":true,"hide_comments":false,"comment_threshold":0}}"""
                }
                "post" -> """{"ok":{"id":42,"rating":"s","score":99,"favorite_count":55,"description":"Detail description","artists":["artist_a"]}}"""
                "comments", "pools", "notes" -> """{"ok":[]}"""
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
            container.session.switchAccount(net.exyz.app.data.Credentials("Reader", "super-secret-api-key", "7"))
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
            container.session.switchAccount(net.exyz.app.data.Credentials("Reader", "super-secret-api-key", "7"))
        }
        val state = withTimeout(5000) { container.session.preferences.state.first { it.filterReady } }
        assertEquals(FilterPolicyOrigin.CONFIRMED_CACHE, state.origin)
        assertFalse(state.ready)

        val stack = NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.PostDetail(42))
        val downloads = DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("Unexpected") }, coroutineScope = scope)
        compose.setContent {
            MaterialTheme {
                GalleryApp(site, container, settings, db, downloads, updates, backupActions = {}, backStack = stack, selectSite = {})
            }
        }
        text(R.string.pref_cached_filter).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.comments_title)).assertDoesNotExist()
        compose.onNodeWithText("99", substring = true).assertDoesNotExist()
        compose.onNodeWithText("55", substring = true).assertDoesNotExist()
        compose.onNodeWithText("super-secret-api-key", substring = true).assertDoesNotExist()
        compose.onNodeWithText("secret_blocked_tag", substring = true).assertDoesNotExist()
    }

    @Test fun authRefusalShowsActionableSignInAndHidesSettings(): Unit = runBlocking {
        settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":false,"blocked":"secret_blocked_tag","blockAuthors":true}""")
        settingsMode = "auth"
        val container = newContainer().also { activeContainer = it }
        withContext(Dispatchers.Main) {
            container.session.switchAccount(net.exyz.app.data.Credentials("Reader", "expired-key", "7"))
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
            container.session.switchAccount(net.exyz.app.data.Credentials("Reader", "key", "7"))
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
    }
}
