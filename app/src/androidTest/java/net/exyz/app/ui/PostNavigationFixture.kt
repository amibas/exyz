package net.exyz.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.*
import net.exyz.app.model.*
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.state.PostVisitJournal
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/** Real GalleryApp, Site session and Room; only the Site transport and media are controlled. */
internal class PostNavigationFixture : AutoCloseable {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "post-navigation-${System.nanoTime()}"
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = target.cacheDir.resolve(name).also { it.mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int) = target.getSharedPreferences(name, mode)
    }
    private val image = context.filesDir.resolve("post.png").also { file ->
        file.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    val site = Site.E621
    val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    private val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("unexpected update") }, coroutineScope = scope)
    val requests = ConcurrentLinkedQueue<String>()
    @Volatile var order = listOf(11L, 12L, 13L)
    @Volatile var publicFavorites: List<Long>? = null
    @Volatile var privateFavorites = false
    @Volatile var collaborators = emptySet<Long>()
    @Volatile var pagedSearch = false
    @Volatile var missingId: Long? = null
    @Volatile var delayedId: Long? = null
    @Volatile var brokenMedia = false
    @Volatile var delaySearchLimit: Int? = null
    val searchStarted = CountDownLatch(1)
    val releaseSearch = CountDownLatch(1)
    val searchReturned = CountDownLatch(1)
    val requestStarted = CountDownLatch(1)
    val releaseRequest = CountDownLatch(1)
    private fun wire(id: Long): String {
        val related = when (id) { 11L -> "[12,13]"; 12L -> "[11,13]"; 13L -> "[11,12]"; else -> "[]" }
        val media = if (brokenMedia) context.filesDir.resolve("missing.png").toURI() else image.toURI()
        val artists = if (id in collaborators) """["artist","second"]""" else """["artist"]"""
        return """{"id":$id,"rating":"s","original":"$media","sample":"$media","preview":"$media","ext":"png","width":8,"height":8,"artists":$artists,"tags":["tag_$id"],"description":"Description for $id","child_ids":$related,"pool_ids":[42]}"""
    }
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            requests.add(opJson)
            val op = Json.parseToJsonElement(opJson).jsonObject
            fun rows(ids: List<Long>) = ids.joinToString(",", transform = ::wire)
            return when (op.getValue("op").jsonPrimitive.content) {
                "search" -> {
                    val tags = op["tags"]?.jsonPrimitive?.content.orEmpty()
                    val held = tags.contains("fox") && ((pagedSearch && op["page"]?.jsonPrimitive?.content == "2") ||
                        (delaySearchLimit != null && op["limit"]?.jsonPrimitive?.content?.toIntOrNull() == delaySearchLimit))
                    if (held) {
                        searchStarted.countDown()
                        check(releaseSearch.await(10, TimeUnit.SECONDS))
                    }
                    val ids = when {
                        tags.startsWith("id:") -> tags.substringAfter("id:").substringBefore(' ').split(',').mapNotNull(String::toLongOrNull)
                        pagedSearch && tags.contains("fox") -> when (op["page"]?.jsonPrimitive?.content) {
                            "1" -> (11L..30L).toList()
                            "2" -> listOf(31L, 32L, 33L)
                            else -> emptyList()
                        }
                        else -> order
                    }
                    """{"ok":[${rows(ids)}]}""".also {
                        if (held) searchReturned.countDown()
                    }
                }
                "post" -> {
                    val id = op.getValue("id").jsonPrimitive.content.toLong()
                    if (id == delayedId) { requestStarted.countDown(); releaseRequest.await(10, TimeUnit.SECONDS) }
                    if (id == missingId) """{"err":{"code":"not_found"}}""" else """{"ok":${wire(id)}}"""
                }
                "popular" -> """{"ok":[${rows(order)}]}"""
                "favorites" -> """{"ok":{"posts":[${rows(order)}],"raw_count":${order.size}}}"""
                "public_favorites" -> {
                    val ids = publicFavorites ?: order
                    if (privateFavorites) """{"err":{"code":"denied","http_status":403}}"""
                    else """{"ok":{"posts":[${rows(ids)}],"raw_count":${ids.size}}}"""
                }
                "user_profile" -> """{"ok":{"id":7,"name":"profile"}}"""
                "verify" -> """{"ok":{"id":7,"name":"reader"}}"""
                "settings" -> """{"ok":{"id":7,"name":"reader","enable_safe_mode":true,"blacklisted_tags":""}}"""
                "pool" -> """{"ok":{"id":42,"name":"Chapter","category":"series","post_count":3,"post_ids":[11,12,13]}}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> """{"ok":[]}"""
            }
        }
        override fun cancel(requestId: Long) = Unit
    })
    val libraries = SiteLibraryRepositories(context, db, site, historyNow = AtomicLong(1_000L)::incrementAndGet)
    val session = SiteSessionContainer(
        site, CredentialStore(context, site), libraries, GalleryGateway(site, native), CommentGateway(site, native),
        PreferencesGateway(site, settings, native), OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site),
        NotesCache(), accountSession = GalleryAccountSession(), scope = scope,
    )
    private val downloads = DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope)
    val stack = NavBackStack<AppRoute>(AppRoute.Browse)
    val visits = PostVisitJournal()
    val navigator = AppNavigator(stack, visits)
    lateinit var activityNavigator: AppNavigator

    init { session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "")) }

    fun recordHistory(enabled: Boolean) = runBlocking {
        settings.edit { it.copy(recordBrowsingHistory = enabled) }
        withTimeout(5_000) { settings.settings.first { it.recordBrowsingHistory == enabled } }
    }

    fun pageMode(paginated: Boolean) = runBlocking {
        settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(paginated = paginated, titleMode = ThumbnailTitleMode.ID)) }
        withTimeout(5_000) { settings.settings.first { it.galleryDisplay.paginated == paginated && it.galleryDisplay.titleMode == ThumbnailTitleMode.ID } }
    }

    fun signIn() = runBlocking {
        withContext(Dispatchers.Main) { session.session.switchAccount(Credentials("reader", "key", "7")) }
        withTimeout(5_000) { session.session.preferences.state.first { it.ready } }
    }

    fun verifiedLogin() = runBlocking {
        session.session.signIn("reader", "key") { }
        withTimeout(5_000) { session.session.preferences.state.first { it.ready } }
    }

    fun setPageSize(size: Int) = runBlocking {
        settings.edit { it.copy(galleryDisplay = it.galleryDisplay.copy(pageSize = size)) }
        withTimeout(5_000) { settings.settings.first { it.galleryDisplay.pageSize == size } }
    }

    fun post(id: Long): Post = PostJson.fromJson(org.json.JSONObject(wire(id)), site)
    fun seedHistory(ids: List<Long> = listOf(11L, 12L, 13L)) = runBlocking {
        libraries.browsingHistory.replaceSnapshot(ids.mapIndexed { i, id ->
            BrowsingHistoryEntry(site, post(id), 1_000L - i)
        })
    }
    fun history() = runBlocking { libraries.browsingHistory.readSnapshot() }
    fun subscriptions() = runBlocking { libraries.artistSubscriptions.readSnapshot() }
    fun progress() = runBlocking { libraries.readingProgress.readSnapshot() }
    fun seedFolder(): String = runBlocking {
        val folder = libraries.bookmarks.createFolder("Reading") as BookmarkFolderResult.Created
        for (id in listOf(13L, 12L, 11L)) check(libraries.bookmarks.bookmarkInFolder(post(id), folder.folder.folderId))
        folder.folder.folderId
    }
    fun seedDownload() = runBlocking {
        val record = DownloadRecord(site = site.id, postId = 11, filename = "11.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = image.toURI().toString(), rating = "s", ext = "png", width = 8, height = 8,
            tags = listOf("tag_11"))
        check(AndroidDownloadStore(context, db, settings).save(listOf(record)))
    }
    fun filter(blocked: String, safe: Boolean = true) = session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = safe, blocked = blocked))
    fun move(id: Long) = runBlocking { libraries.bookmarks.moveBookmark(id, null) }
    fun deleteFolder(id: String) = runBlocking { libraries.bookmarks.deleteFolder(id) }
    fun subscribe() = runBlocking { libraries.artistSubscriptions.subscribe("artist") }
    fun start(route: AppRoute) { if (route != AppRoute.Browse) stack.add(route) }
    @Composable fun Show() { ExyzTheme { GalleryApp(site, session, settings, db, downloads, updates, {}, stack, visits) {} } }
    @Composable fun ShowRestorable(route: AppRoute) {
        val saved = rememberSaveable(saver = AppRouteBackStackSaver) { NavBackStack<AppRoute>(AppRoute.Browse, route) }
        ExyzTheme { GalleryApp(site, session, settings, db, downloads, updates, {}, saved) {} }
    }
    @Composable fun ShowActivity() {
        val saved = rememberSaveable(saver = AppRouteBackStackSaver) { NavBackStack<AppRoute>(AppRoute.Browse) }
        val visits: PostVisitJournal = viewModel()
        activityNavigator = AppNavigator(saved, visits)
        ExyzTheme { GalleryApp(site, session, settings, db, downloads, updates, {}, saved, visits) {} }
    }
    override fun close() {
        releaseRequest.countDown()
        releaseSearch.countDown()
        session.release()
        db.close()
        context.filesDir.deleteRecursively()
        target.deleteSharedPreferences(name)
    }
}
