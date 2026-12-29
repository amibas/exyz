package net.exyz.app

import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.navigation3.runtime.NavBackStack
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import net.exyz.app.data.*
import net.exyz.app.model.*
import net.exyz.app.state.*
import net.exyz.app.ui.AppRouteBackStackSaver
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicInteger

private val reader = Credentials("Reader", "fixture-only")

class PoolRestoreActivity : ComponentActivity() {
    private val tag by lazy { checkNotNull(intent.getStringExtra("probe")) }
    private val site = Site.E621
    private val db by lazy { AppDatabase.create(this, "pool-restore.db") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings by lazy { SettingsRepository.create(this, scope) }
    private val policy by lazy { checkNotNull(intent.getStringExtra("policy")) }
    private lateinit var transport: PoolTransport
    private lateinit var session: SiteSessionContainer
    private var recovered: (() -> Unit)? = null
    private var samples = 0

    private suspend fun cache(): String {
        val raw = settings.confirmedFilters(site, "reader") ?: return "absent"
        return when (Json.parseToJsonElement(raw)) {
            Json.parseToJsonElement("""{"id":7,"safe":true,"blocked":"fox","blockAuthors":true}""") -> "initial"
            Json.parseToJsonElement("""{"id":7,"safe":true,"blocked":"chapter","blockAuthors":true}""") -> "changed"
            else -> error("Unexpected confirmed filter")
        }
    }

    // A new repository bypasses the reader's in-memory progress cache.
    private suspend fun readRoom() =
        ReadingProgressRepository(RoomReadingProgressStore(db.readingProgressDao()), site).load(42)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restored = savedInstanceState != null
        val (prior, priorCache) = runBlocking { readRoom() to cache() }
        Log.i(tag, "create task=$taskId saved=$restored cache=$priorCache priorRoom=$prior")

        val image = filesDir.resolve("post.png")
        if (!image.exists()) image.outputStream().use {
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        transport = PoolTransport(image.toURI().toString(), tag, taskId, policy, restored)
        val native = NativeClient(transport)
        val libraries = SiteLibraryRepositories(this, db, site)
        val container = SiteSessionContainer(
            site, CredentialStore(this, site), libraries, GalleryGateway(site, native),
            CommentGateway(site, native), PreferencesGateway(site, settings, native),
            OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
            accountSession = GalleryAccountSession(), scope = scope,
        )
        val monitor = object : NetworkRecoveryMonitor {
            override fun start(onRecovered: () -> Unit): () -> Unit {
                recovered = onRecovered
                return { recovered = null }
            }
        }
        session = SiteSessionHost(
            createSession = { container }, releaseSession = SiteSessionContainer::release,
            networkRecoveryMonitor = monitor, onNetworkRecovered = { it.session.onNetworkRecovered() },
        ).sessionFor(site)
        if (policy == "guest") {
            session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        } else {
            bootstrapSiteSession(site, session.session, scope, settings) { reader }
        }
        val downloads = DownloadCoordinator(this, db, settings, OkHttpClient(), native, scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("Unexpected update") }, coroutineScope = scope)
        scope.launch {
            libraries.readingProgress.progress.collect {
                if (it.isNotEmpty()) Log.i(tag, "task=$taskId Room=${readRoom()}")
            }
        }
        setContent {
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.PoolReader(42, 11))
            }
            ExyzTheme { GalleryApp(site, session, settings, db, downloads, updates, {}, stack) {} }
        }
    }

    // Key events reach the resumed task without replacing its launch Intent or saved route.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_F1 -> scope.launch {
                val prefs = session.session.preferences.state.value
                val stored = cache()
                if (policy != "guest") {
                    val blocked = if (stored == "changed") "chapter" else "fox"
                    val expected = if (stored == "absent") null else PostFilterPolicy(true, blocked, true)
                    check(prefs.filterPolicy == expected)
                    if (prefs.ready) check(prefs.fullPreferences?.threshold == if (stored == "changed") 23 else 12)
                    else check(prefs.fullPreferences == null)
                }
                Log.i(tag, "snapshot=${++samples} task=$taskId origin=${prefs.origin} filter=${prefs.filterReady} " +
                    "full=${prefs.ready} loading=${prefs.loading} cache=$stored calls=${transport.calls.get()} Room=${readRoom()}")
            }
            KeyEvent.KEYCODE_F2 -> checkNotNull(recovered).invoke()
            KeyEvent.KEYCODE_F3 -> {
                checkNotNull(recovered).invoke()
                session.session.preferences.refresh()
            }
            KeyEvent.KEYCODE_F4 -> transport.release.complete(Unit)
            else -> return super.onKeyUp(keyCode, event)
        }
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        Log.i(tag, "saved task=$taskId Room=${runBlocking { readRoom() }}")
    }
}

private class PoolTransport(
    private val image: String,
    private val tag: String,
    private val taskId: Int,
    private val policy: String,
    private val restored: Boolean,
) : NativeBridgeTransport {
    val calls = AtomicInteger()
    val release = CompletableDeferred<Unit>()
    @Volatile private var heldSettings: Long? = null
    @Volatile private var heldBatch: Long? = null
    private val batch = CompletableDeferred<Unit>()

    override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
        val signedIn = policy != "guest" && username == reader.username && apiKey == reader.key
        check(signedIn || (username.isEmpty() && apiKey.isEmpty()))
        val op = Json.parseToJsonElement(opJson).jsonObject
        return when (op.getValue("op").jsonPrimitive.content) {
            "settings" -> {
                check(signedIn)
                val call = calls.incrementAndGet()
                if (!restored) return """{"ok":{"id":7,"name":"Reader","enable_safe_mode":true,"blacklisted_tags":"fox","blacklist_users":true,"comment_threshold":12}}"""
                if (call != 2) return """{"err":{"code":"network"}}"""
                heldSettings = requestId
                Log.i(tag, "holding settings task=$taskId")
                runBlocking { withTimeout(60_000) { release.await() } }
                if (policy == "denied") """{"err":{"code":"denied"}}"""
                else """{"ok":{"id":7,"name":"Reader","enable_safe_mode":true,"blacklisted_tags":"chapter","blacklist_users":true,"comment_threshold":23}}"""
            }
            "pool" -> """{"ok":{"id":42,"name":"Process fixture","category":"series","post_count":100,"post_ids":${(1..100).toList()}}}"""
            "search" -> {
                val tags = op["tags"]?.jsonPrimitive?.content.orEmpty()
                if (!tags.startsWith("id:")) return """{"ok":[]}"""
                if (tags.startsWith("id:13,")) {
                    heldBatch = requestId
                    Log.i(tag, "holding $tags task=$taskId")
                    try {
                        runBlocking { withTimeout(180_000) { batch.await() } }
                    } finally {
                        Log.i(tag, "hold expired")
                    }
                }
                val posts = tags.removePrefix("id:").split(',').joinToString { id ->
                    val tagsJson = if (id == "12" && policy != "eligible") """["chapter"]""" else "[]"
                    """{"id":$id,"rating":"s","tags":$tagsJson,"original":"$image","sample":"$image","preview":"$image","ext":"png","width":20,"height":20}"""
                }
                """{"ok":[$posts]}"""
            }
            else -> """{"ok":[]}"""
        }
    }

    override fun cancel(requestId: Long) {
        if (requestId == heldSettings) release.cancel()
        if (requestId == heldBatch) batch.cancel()
    }
}
