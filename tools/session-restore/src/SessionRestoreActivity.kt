package net.exyz.app

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Parcel
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import net.exyz.app.data.*
import net.exyz.app.model.*
import net.exyz.app.state.*
import net.exyz.app.ui.AppRouteBackStackSaver
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient

private val site = Site.E621

/** Keep the Site and Activity scopes across recreate(), but never across process death. */
internal class RestoreGraph(private val app: Application) : AndroidViewModel(app) {
    val db = AppDatabase.create(app, "session-restore.db")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsRepository.create(app, scope)
    private val libraries = SiteLibraryRepositories(app, db, site)
    private val image = app.filesDir.resolve("session-post.png").also { file ->
        if (!file.exists()) file.outputStream().use {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }.toURI().toString()
    private lateinit var tag: String
    private var pending = false
    private var scenario = ""
    private var restored = false
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val kind = op.getValue("op").jsonPrimitive.content
            val tags = if (kind == "search") op["tags"]?.jsonPrimitive?.content.orEmpty() else ""
            val page = op["page"]?.jsonPrimitive?.intOrNull ?: 1
            val id = op["id"]?.jsonPrimitive?.longOrNull
            Log.i(tag, "request kind=$kind tags=$tags page=$page id=$id")
            if (kind == "post" && pending && id == 999L) {
                Log.i(tag, "holding post=999")
                runBlocking { delay(180_000) }
                error("Pending opening timed out")
            }
            fun post(number: Long): String {
                val artist = if (number == 105L) "beta" else "alpha"
                return """{"id":$number,"rating":"s","artists":["$artist"],"tags":["fixture"],"original":"$image","sample":"$image","preview":"$image","ext":"png","width":8,"height":8}"""
            }
            return when (kind) {
                "post" -> """{"ok":${post(requireNotNull(id))}}"""
                "search" -> {
                    val ids = when {
                        scenario in setOf("searchpage", "missingpage", "missinganchor", "movedanchor", "continuous", "continuoussubmit") && tags.startsWith("fixture") -> when (page) {
                            1 -> when {
                                restored && scenario == "movedanchor" -> (203L..242L).toList()
                                scenario == "continuoussubmit" -> (103L..123L).filterNot { it == 105L }
                                else -> (103L..143L).filterNot { it == 105L }
                            }
                            2 -> when {
                                restored && scenario in setOf("missingpage", "movedanchor") -> emptyList()
                                restored && scenario == "missinganchor" -> (223L..242L).toList()
                                else -> (203L..242L).toList()
                            }
                            else -> emptyList()
                        }
                        page > 1 -> emptyList()
                        tags.startsWith("fixture") -> (103L..142L).filterNot { it == 105L }
                        tags.startsWith("alpha") -> listOf(103L, 102L)
                        tags.startsWith("beta") -> listOf(105L)
                        else -> listOf(105L, 103L, 102L)
                    }
                    """{"ok":[${ids.joinToString { post(it) }}]}"""
                }
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> """{"ok":[]}"""
            }
        }
        override fun cancel(requestId: Long) = Unit
    })
    val host = SiteSessionHost(
        createSession = { selected: Site ->
            SiteSessionContainer(
                selected, CredentialStore(app, selected), libraries, GalleryGateway(selected, native),
                CommentGateway(selected, native), PreferencesGateway(selected, settings, native),
                OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), selected), NotesCache(),
                accountSession = GalleryAccountSession(),
            ).also { it.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "")) }
        },
        releaseSession = SiteSessionContainer::release,
    )
    val downloads by lazy { DownloadCoordinator(app, db, settings, OkHttpClient(), native, scope) }
    val updates by lazy { AppUpdateViewModel(settings, gateway = { _, _ -> error("unexpected update") }, coroutineScope = scope) }

    suspend fun prepare(probe: String, scenario: String, restored: Boolean) {
        tag = probe
        this.scenario = scenario
        this.restored = restored
        pending = !restored && scenario == "pending"
        if (restored) return
        if (scenario in setOf("searchpage", "missingpage", "missinganchor", "movedanchor", "continuous", "continuoussubmit")) {
            val paginated = scenario !in setOf("continuous", "continuoussubmit")
            val display = if (scenario == "continuoussubmit") GalleryDisplaySettings(
                paginated = false, layoutMode = GalleryLayoutMode.GRID, columns = 8, pageSize = 20,
                titleMode = ThumbnailTitleMode.HIDDEN, showScore = false, showArtist = false,
            ) else GalleryDisplaySettings(paginated = paginated)
            settings.edit { it.copy(galleryDisplay = display) }
        }
        if (scenario.endsWith("artist")) {
            libraries.artistSubscriptions.replaceSnapshot(listOf(
                ArtistSubscription(site, "alpha", 2, 100), ArtistSubscription(site, "beta", 1, 100),
            ))
        }
        if (scenario.endsWith("folder") || scenario == "temporary" || scenario == "deletedialog") {
            val target = libraries.bookmarks.createFolder("Ink") as BookmarkFolderResult.Created
            for (id in listOf(105L, 102L, 103L)) {
                val item = WirePostDto(id, preview = image, sample = image, original = image, ext = "png",
                    width = 8, height = 8, rating = "s", artists = listOf("alpha")).toDomain(site)
                check(libraries.bookmarks.bookmarkInFolder(item, target.folder.folderId.takeUnless { id == 105L }))
            }
        }
    }

    suspend fun expireOrigin(scenario: String) {
        when (scenario) {
            "deletedfolder" -> check(libraries.bookmarks.deleteFolder(libraries.bookmarks.readSnapshot().folders.single().folderId))
            "deletedartist" -> check(libraries.artistSubscriptions.unsubscribe("alpha"))
            else -> return
        }
        Log.i(tag, "expired before composition room=${room()}")
    }

    suspend fun seedRecent() {
        settings.setRecentSearches(site, queries = listOf("sentinel", "fixture"))
        Log.i(tag, "seeded recent=${settings.recentSearches(site)}")
    }

    suspend fun room(): String {
        val subscriptions = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(db.artistSubscriptionDao()), site).readSnapshot()
        val history = BrowsingHistoryRepository(RoomBrowsingHistoryStore(db.browsingHistoryDao()), site).readSnapshot()
        val bookmarks = BookmarkRepository.create(app, db, site).readSnapshot()
        val progress = libraries.readingProgress.readSnapshot()
        return "subscriptions=$subscriptions history=${history.map { it.post.id to it.viewedAt }} " +
            "folders=${bookmarks.folders.map { it.name }} bookmarks=${bookmarks.bookmarks.map { bookmark -> bookmark.post.id to bookmarks.folders.firstOrNull { it.folderId == bookmark.folderId }?.name }} progress=$progress " +
            "recent=${settings.recentSearches(site)}"
    }

    override fun onCleared() {
        host.clear()
        scope.cancel()
        db.close()
    }
}

class SessionRestoreActivity : ComponentActivity() {
    private val graph by viewModels<RestoreGraph>()
    private val tag by lazy { checkNotNull(intent.getStringExtra("probe")) }
    private val scenario by lazy { checkNotNull(intent.getStringExtra("scenario")) }
    private lateinit var navigator: AppNavigator
    private var samples = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restored = savedInstanceState != null
        runBlocking {
            graph.prepare(tag, scenario, restored)
            Log.i(tag, "create task=$taskId saved=$restored room=${graph.room()}")
            if (restored) graph.expireOrigin(scenario)
        }
        setContent {
            val loaded by graph.settings.settingsState.collectAsStateWithLifecycle()
            val display by graph.settings.settings.collectAsStateWithLifecycle()
            val ready = loaded as? SettingsLoadState.Ready
            val pageScenario = scenario in setOf("searchpage", "missingpage", "missinganchor", "movedanchor")
            if (ready == null || (pageScenario && (!ready.settings.galleryDisplay.paginated || !display.galleryDisplay.paginated))) return@setContent
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                val origin = when {
                    scenario.endsWith("artist") -> AppRoute.Subscriptions
                    scenario.endsWith("folder") || scenario == "temporary" || scenario == "deletedialog" -> AppRoute.Bookmarks
                    else -> AppRoute.Search("fixture")
                }
                NavBackStack<AppRoute>(AppRoute.Browse, origin)
            }
            CompositionLocalProvider(LocalViewModelStoreOwner provides graph.host.viewModelStoreOwnerFor(site)) {
                val visits: PostVisitJournal = viewModel()
                navigator = AppNavigator(stack, visits)
                ExyzTheme {
                    GalleryApp(site, graph.host.sessionFor(site), graph.settings, graph.db, graph.downloads, graph.updates, {}, stack, visits) {}
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val parcel = Parcel.obtain()
        val bytes = try { parcel.writeBundle(outState); parcel.dataSize() } finally { parcel.recycle() }
        Log.i(tag, "saved task=$taskId room=${runBlocking { graph.room() }}")
        Log.i(tag, "savedStateBytes=$bytes")
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_F1 -> graph.scope.launch { Log.i(tag, "snapshot=${++samples} task=$taskId room=${graph.room()}") }
            KeyEvent.KEYCODE_F2 -> recreate()
            // A grid tap always primes the Post cache. Use a cold navigation request to isolate a pending opening.
            KeyEvent.KEYCODE_F3 -> navigator.openPost(999)
            KeyEvent.KEYCODE_F4 -> graph.scope.launch { graph.seedRecent() }
            else -> return super.onKeyUp(keyCode, event)
        }
        return true
    }
}
