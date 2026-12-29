package net.exyz.app

import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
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

class PoolRestoreActivity : ComponentActivity() {
    private val tag by lazy { checkNotNull(intent.getStringExtra("probe")) }
    private val site = Site.E621
    private val db by lazy { AppDatabase.create(this, "pool-restore.db") }

    // A new repository bypasses the reader's in-memory progress cache.
    private suspend fun readRoom() =
        ReadingProgressRepository(RoomReadingProgressStore(db.readingProgressDao()), site).load(42)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prior = runBlocking { readRoom() }
        Log.i(tag, "create task=$taskId saved=${savedInstanceState != null} priorRoom=$prior")

        val image = filesDir.resolve("post.png")
        if (!image.exists()) image.outputStream().use {
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val native = NativeClient(PoolTransport(image.toURI().toString(), tag))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val libraries = SiteLibraryRepositories(this, db, site)
        val settings = SettingsRepository.create(this, scope)
        val session = SiteSessionContainer(
            site, CredentialStore(this, site), libraries, GalleryGateway(site, native),
            CommentGateway(site, native), PreferencesGateway(site, settings, native),
            OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
            accountSession = GalleryAccountSession(), scope = scope,
        )
        session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        val downloads = DownloadCoordinator(this, db, settings, OkHttpClient(), native, scope)
        val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("Unexpected update") }, coroutineScope = scope)
        scope.launch {
            libraries.readingProgress.progress.collect {
                if (it.isNotEmpty()) Log.i(tag, "Room=${readRoom()}")
            }
        }
        setContent {
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                NavBackStack<AppRoute>(AppRoute.Browse, AppRoute.PoolReader(42, 11))
            }
            ExyzTheme { GalleryApp(site, session, settings, db, downloads, updates, {}, stack) {} }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        Log.i(tag, "saved task=$taskId Room=${runBlocking { readRoom() }}")
    }
}

private class PoolTransport(private val image: String, private val tag: String) : NativeBridgeTransport {
    override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
        check(username.isEmpty() && apiKey.isEmpty())
        val op = Json.parseToJsonElement(opJson).jsonObject
        return when (op.getValue("op").jsonPrimitive.content) {
            "pool" -> """{"ok":{"id":42,"name":"Process fixture","category":"series","post_count":100,"post_ids":${(1..100).toList()}}}"""
            "search" -> {
                val tags = op["tags"]?.jsonPrimitive?.content.orEmpty()
                if (!tags.startsWith("id:")) return """{"ok":[]}"""
                if (tags.startsWith("id:13,")) {
                    Log.i(tag, "holding $tags")
                    try {
                        runBlocking { withTimeout(180_000) { awaitCancellation() } }
                    } finally {
                        Log.i(tag, "hold expired")
                    }
                }
                val posts = tags.removePrefix("id:").split(',').joinToString { id ->
                    """{"id":$id,"rating":"s","original":"$image","sample":"$image","preview":"$image","ext":"png","width":20,"height":20}"""
                }
                """{"ok":[$posts]}"""
            }
            else -> """{"ok":[]}"""
        }
    }

    override fun cancel(requestId: Long) = Unit
}
