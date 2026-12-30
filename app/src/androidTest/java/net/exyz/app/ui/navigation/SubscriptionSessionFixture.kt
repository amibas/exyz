package net.exyz.app.ui.navigation

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import net.exyz.app.*
import net.exyz.app.data.*
import net.exyz.app.model.*
import net.exyz.app.state.*
import net.exyz.app.ui.AppRouteBackStackSaver
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** A production host with real Room and controllable responses; no production state is replaced. */
internal class SubscriptionSessionFixture(
    private val gapDatabase: String? = null,
    private val primaryArtist: String = "alpha",
) : AutoCloseable {
    private val gapScenario = gapDatabase != null
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "subscription-session-${System.nanoTime()}"
    private val preferenceKeys = mutableSetOf<String>()
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = target.cacheDir.resolve(name).also { it.mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int): android.content.SharedPreferences {
            val isolated = "$name-$key"
            synchronized(preferenceKeys) { preferenceKeys.add(isolated) }
            return target.getSharedPreferences(isolated, mode)
        }
    }
    private val image = context.filesDir.resolve("post.png").also { file ->
        file.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private val db = gapDatabase?.let { AppDatabase.create(context, it) }
        ?: Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    private val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("unexpected update") }, coroutineScope = scope)
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var heldQuery: String? = null
    @Volatile var denyDetail = false
    @Volatile var failAlphaContinuation = false
    val searchStarted = CompletableDeferred<Unit>()
    val releaseSearch = CompletableDeferred<Unit>()
    val lateResponse = CompletableDeferred<Unit>()
    val continuationFailed = CompletableDeferred<Unit>()
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val kind = op.getValue("op").jsonPrimitive.content
            // Search has a query string. Detail's tag_counts sends an array instead.
            val tags = if (kind == "search") op.getValue("tags").jsonPrimitive.content else ""
            val generation = when (apiKey) {
                "account-a" -> "first"
                "account-b" -> "replacement"
                else -> if (username.isBlank()) "guest" else "signed"
            }
            requests += "$siteId:$username:$generation:$kind:$tags"
            fun post(id: Long): String {
                val artists = when (id) {
                    103L -> listOf(primaryArtist, "beta")
                    104L -> listOf(primaryArtist, "beta", "gamma")
                    102L -> if (gapScenario) listOf(primaryArtist) else listOf("beta")
                    else -> listOf(primaryArtist)
                }
                val general = when (id) {
                    103L, 702L, 901L -> listOf("fixture_tag", "fixture")
                    107L -> listOf("hidden")
                    102L -> if (gapScenario) listOf("hidden") else listOf("landscape")
                    else -> listOf("landscape")
                }
                val rating = if (id == 100L) "e" else "s"
                val children = if (id == 103L) "104" else ""
                val parent = if (id == 104L) 103L else null
                val media = image.toURI()
                return """{"id":$id,"rating":"$rating","artists":${Json.encodeToString(artists)},
                    "tags":${Json.encodeToString(artists + general)},"tag_groups":[["artist",${artists.size}],["general",${general.size}]],
                    "child_ids":[$children],"parent_id":$parent,"original":"$media","sample":"$media","preview":"$media","ext":"png","width":8,"height":8}"""
            }
            val viewerId = if (username == "Other") 8 else 7
            return when (kind) {
                "verify" -> """{"ok":{"id":$viewerId,"name":"$username"}}"""
                "settings" -> {
                    val blocked = if (denyDetail) "hidden\nid:103" else "hidden"
                    """{"ok":{"id":$viewerId,"name":"$username","enable_safe_mode":true,"blacklisted_tags":${Json.encodeToString(blocked)},"blacklist_users":true}}"""
                }
                "search" -> {
                    val held = tags.substringBefore(' ') == heldQuery && !tags.contains("-id:")
                    if (held) {
                        searchStarted.complete(Unit)
                        runBlocking { withTimeout(60_000) { releaseSearch.await() } }
                    }
                    val ids = when {
                        tags.startsWith("id:") -> tags.substringAfter("id:").substringBefore(' ').split(',').mapNotNull { it.toLongOrNull() }
                        tags.contains("-id:") -> emptyList()
                        gapScenario -> listOf(103L, 102L, 101L, 99L)
                        held -> listOf(901L)
                        siteId == Site.BLEP.id -> listOf(103L, 801L)
                        tags.startsWith("fixture") -> listOf(if (username.isEmpty()) 103L else 702L)
                        tags.startsWith("beta") -> listOf(103L, 102L)
                        tags.startsWith("alpha") -> listOf(107L, 103L, 101L) + (100L downTo 60L)
                        else -> listOf(107L, 103L, 102L, 101L) + (100L downTo 60L)
                    }
                    val page = op["page"]?.jsonPrimitive?.intOrNull ?: 1
                    val limit = op["limit"]?.jsonPrimitive?.intOrNull ?: 40
                    if (tags.startsWith("alpha") && page == 2 && failAlphaContinuation) {
                        trace("failed alpha continuation page=2")
                        continuationFailed.complete(Unit)
                        return """{"err":{"code":"network"}}"""
                    }
                    val results = if (tags.startsWith("id:")) ids else ids.drop((page - 1) * limit).take(limit)
                    val response = """{"ok":[${results.joinToString { post(it) }}]}"""
                    trace("response $siteId $generation tags=$tags page=$page rows=$results")
                    if (held) lateResponse.complete(Unit)
                    response
                }
                "post" -> """{"ok":${post(op.getValue("id").jsonPrimitive.long)}}"""
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "tag_counts" -> {
                    val counts = buildJsonObject {
                        for (tag in op.getValue("tags").jsonArray) put(tag.jsonPrimitive.content, 42)
                    }
                    """{"ok":$counts}"""
                }
                "avatar_previews" -> """{"ok":{}}"""
                else -> """{"ok":[]}"""
            }
        }
        override fun cancel(requestId: Long) = Unit // intentionally permits late responses
    })
    private val libraries = Site.entries.associateWith {
        SiteLibraryRepositories(context, db, it, historyNow = AtomicLong(1_000L)::incrementAndGet)
    }
    private val host = SiteSessionHost(
        createSession = { site: Site ->
            val container = SiteSessionContainer(
                site, CredentialStore(context, site), libraries.getValue(site), GalleryGateway(site, native),
                CommentGateway(site, native), PreferencesGateway(site, settings, native),
                OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site), NotesCache(),
                accountSession = GalleryAccountSession(), scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            )
            container.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "hidden"))
            container
        },
        releaseSession = SiteSessionContainer::release,
    )
    var site by mutableStateOf(Site.E621)
        private set
    val session get() = host.sessionFor(site)
    private val downloads by lazy { DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope) }

    init {
        runBlocking {
            var time = 0L
            val seed = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(db.artistSubscriptionDao()), Site.E621) { ++time }
            if (seed.load().isEmpty()) {
                check(seed.subscribe("beta"))
                check(seed.subscribe("alpha"))
                val baseline = if (gapScenario) 100L else 50L
                seed.updateLastSeen(mapOf("alpha" to baseline, "beta" to baseline))
            }
        }
    }

    fun records(site: Site = this.site) = runBlocking {
        val library = libraries.getValue(site)
        library.artistSubscriptions.readSnapshot() to library.browsingHistory.readSnapshot()
    }
    fun trace(message: String) {
        Log.i("SubscriptionSession", message)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("journey", message) })
    }
    fun observe(label: String) {
        val (subscriptions, history) = records()
        trace("$label site=$site subscriptions=$subscriptions visits=${history.map { it.post.id to it.viewedAt }}")
    }
    fun restoreBackup(file: String) = runBlocking {
        val coordinator = BackupRestoreCoordinator(LiveBackupStore(context, settings, libraries::getValue, downloads))
        val raw = InstrumentationRegistry.getInstrumentation().context.assets.open(file).bufferedReader().use { it.readText() }
        val backup = coordinator.preview(coordinator.inspect(raw))
        val plan = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE, applySettings = false))
        check(coordinator.restore(plan) {}.report.complete)
    }
    fun revealHidden() { session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "")) }
    fun switchAccount(name: String, key: String) { session.session.switchAccount(Credentials(name, key)) }
    fun switchSite(next: Site) { site = next }

    @Composable fun Show(initial: AppRoute = AppRoute.Subscriptions) {
        val active = site
        // Match MainActivity's SiteTransition boundary, including disposal of old NavDisplay entries.
        key(active.id) {
            val owner = host.viewModelStoreOwnerFor(active)
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                val stack = rememberSaveable(active.id, saver = AppRouteBackStackSaver) {
                    if (active == Site.E621) NavBackStack<AppRoute>(AppRoute.Browse, initial)
                    else NavBackStack<AppRoute>(AppRoute.Browse)
                }
                ExyzTheme { GalleryApp(active, host.sessionFor(active), settings, db, downloads, updates, {}, stack) { switchSite(it) } }
            }
        }
    }

    override fun close() {
        releaseSearch.complete(Unit)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { host.clear() }
        scope.cancel()
        db.close()
        context.filesDir.deleteRecursively()
        synchronized(preferenceKeys) { preferenceKeys.forEach(target::deleteSharedPreferences) }
    }
}
