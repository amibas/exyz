package net.exyz.app.ui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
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
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.about.TestPreferencesDataStore
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CommunityNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val site = Site.E621
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val id = op["id"]?.jsonPrimitive?.content
            return when (op.getValue("op").jsonPrimitive.content) {
                "verify" -> """{"ok":{"id":7,"name":"Reader"}}"""
                "settings" -> {
                    val blocked = if (apiKey == "filtered") "userid:17" else ""
                    """{"ok":{"id":7,"name":"Reader","show_post_statistics":true,"blacklisted_tags":"$blocked","blacklist_users":true}}"""
                }
                "pool" -> """{"ok":{"id":5,"name":"Series","category":"series","creator_id":17,"creator_name":"Creator"}}"""
                "post" -> when {
                    id == "1" -> """{"ok":{"id":1,"rating":"s","uploader_id":17,"uploader_name":"Uploader"}}"""
                    id == "101" && apiKey == "expired" -> """{"err":{"code":"auth","http_status":401}}"""
                    else -> """{"ok":{"id":$id,"rating":"s","vote":0}}"""
                }
                "comments" -> if (op["post_id"]?.jsonPrimitive?.content == "1") {
                    """{"ok":[{"id":8,"post_id":1,"creator_id":17,"creator_name":"Commenter","body":"Hello","created_at":"now","score":3,"is_hidden":false}]}"""
                } else """{"ok":[]}"""
                "user_profile" -> """{"ok":{"id":$id,"name":"Owner $id"}}"""
                "public_favorites" -> """{"err":{"code":"denied","http_status":403}}"""
                "search" -> if ("user_id:17" in opJson) {
                    """{"ok":[{"id":101,"rating":"s"},{"id":102,"rating":"s"}]}"""
                } else """{"ok":[]}"""
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "pools", "notes" -> """{"ok":[]}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> error("Unexpected operation ${op["op"]}")
            }
        }
        override fun cancel(requestId: Long) = Unit
    })
    private val container = SiteSessionContainer(
        site, CredentialStore(context, site), SiteLibraryRepositories(context, db, site),
        GalleryGateway(site, native), CommentGateway(site, native), PreferencesGateway(site, settings, native),
        OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
        accountSession = GalleryAccountSession(), scope = scope,
    )

    @After fun close() {
        compose.runOnIdle { container.release() }
        db.close()
    }

    private fun signIn(key: String) = runBlocking {
        // Verify through the session without writing fixture credentials to the device.
        withContext(Dispatchers.Main) { container.session.signIn("Reader", key) {} }
        withTimeout(5000) { container.session.preferences.state.first { it.ready } }
    }

    private fun show(route: AppRoute) {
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
        text(context.getString(R.string.filtered_post)).assertIsDisplayed()
        compose.onNodeWithText("#101").assertDoesNotExist()
        assertEquals(null, container.postCache.get(101))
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
