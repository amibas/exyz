package net.exyz.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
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
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/** Real navigation, adapters and Room. Only Site responses and media are synthetic. */
internal class PoolGalleryFixture : AutoCloseable {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "gallery-${System.nanoTime()}"
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = target.cacheDir.resolve(name).also { it.mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int) = target.getSharedPreferences(name, mode)
    }
    private val image = context.filesDir.resolve("page.png").also { file ->
        file.outputStream().use { output ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }
    private val site = Site.E621
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = SettingsRepository(TestPreferencesDataStore(), scope)
    private val updates = AppUpdateViewModel(settings, gateway = { _, _ -> error("unexpected update") }, coroutineScope = scope)
    private val ids = (1L..100L).toList()
    @Volatile private var order = ids
    fun moveSavedPage() { order = ids.toMutableList().apply { add(67, removeAt(64)) } }
    private val pool get() = """{"id":42,"name":"Online chapter","category":"series","post_count":100,"post_ids":$order}"""
    val requests = ConcurrentLinkedQueue<String>()
    var searchPage: ((tags: String, page: Int) -> IntRange)? = null

    fun usePaginatedSearch() = runBlocking {
        settings.edit { it.copy(galleryDisplay = GalleryDisplaySettings(
            layoutMode = GalleryLayoutMode.GRID, titleMode = ThumbnailTitleMode.ID, paginated = true, columns = 2,
        )) }
        withTimeout(5_000) { settings.settings.first { it.galleryDisplay.paginated } }
    }

    fun holdGuestPolicy() = session.session.preferences.clear()
    val orderReady = CompletableDeferred<Unit>()
    @Volatile var timeout = false
    @Volatile var timeoutId = "65"
    fun hideTargetBatch() {
        val blocked = (61..72).joinToString("\n") { "id:$it" }
        session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = blocked))
    }
    @Volatile var summaryOnly = false
    @Volatile var omitSaved = false
    @Volatile var confirmationTimeout = false
    @Volatile private var settingsFailure: String? = null
    private fun post(id: String, fields: String = "") =
        """{"id":$id,"rating":"s","original":"${image.toURI()}","sample":"${image.toURI()}","preview":"${image.toURI()}","ext":"png","width":8,"height":8$fields}"""
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            requests += opJson
            if (settingsFailure == null) check(username.isEmpty() && apiKey.isEmpty())
            val op = Json.parseToJsonElement(opJson).jsonObject
            return when (op.getValue("op").jsonPrimitive.content) {
                "settings" -> """{"err":{"code":"$settingsFailure"}}"""
                "favorites" -> """{"ok":{"posts":[],"raw_count":0}}"""
                "pool" -> {
                    runBlocking { withTimeout(10_000) { orderReady.await() } }
                    if (summaryOnly) """{"ok":{"id":42,"name":"Online chapter","post_count":100}}"""
                    else """{"ok":$pool}"""
                }
                "pools" -> """{"ok":[$pool]}"""
                "search" -> {
                    val tags = op["tags"]?.jsonPrimitive?.content.orEmpty()
                    searchPage?.let { page ->
                        val rows = page(tags, op.getValue("page").jsonPrimitive.content.toInt()).joinToString { id ->
                            post(id.toString(), ""","score":50,"tags":["fox","bear"]""")
                        }
                        return """{"ok":[$rows]}"""
                    }
                    if (tags.substringBefore(' ') == "comic" && op["page"]?.jsonPrimitive?.content == "1") {
                        val rows = (65..104).joinToString { id ->
                            val tag = if (id == 66) "source" else "comic_page"
                            """{"id":$id,"rating":"s","original":"${image.toURI()}","preview":"${image.toURI()}","ext":"png","width":8,"height":8,"tags":["comic","$tag"],"has_notes":${id == 65}}"""
                        }
                        return """{"ok":[$rows]}"""
                    }
                    if (!tags.startsWith("id:")) return """{"ok":[]}"""
                    val batch = tags.removePrefix("id:").split(',')
                    if (timeout && timeoutId in batch) throw java.net.SocketTimeoutException()
                    val posts = batch.filterNot { omitSaved && it == "65" }.joinToString { post(it) }
                    """{"ok":[$posts]}"""
                }
                "post" -> {
                    if (confirmationTimeout) throw java.net.SocketTimeoutException()
                    """{"ok":${post(op.getValue("id").jsonPrimitive.content)}}"""
                }
                "notes" -> """{"ok":[{"id":65,"post_id":65,"x":1,"y":1,"width":5,"height":5,"is_active":true,"body":"Live translation"}]}"""
                "avatar_previews", "tag_counts" -> """{"ok":{}}"""
                else -> """{"ok":[]}"""
            }
        }
        override fun cancel(requestId: Long) = Unit
    })
    private val libraries = SiteLibraryRepositories(context, db, site)
    private val session = SiteSessionContainer(
        site, CredentialStore(context, site), libraries, GalleryGateway(site, native), CommentGateway(site, native),
        PreferencesGateway(site, settings, native), OfflineNotesRepository(RoomOfflineNotesStore(db.offlineNoteDao()), site),
        NotesCache(), accountSession = GalleryAccountSession(), scope = scope,
    )
    @Volatile var storagePermissionRequired = false
    private val downloads by lazy {
        DownloadCoordinator(context, db, settings, OkHttpClient(), native, scope) { location ->
            location != DownloadLocation.PRIVATE && storagePermissionRequired
        }
    }

    init {
        session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = ""))
        runBlocking {
            libraries.poolBookmarks.toggle(PoolSummary(42, "Saved chapter", "", "series", true, 100, ids), null, null)
            libraries.readingProgress.save(ReadingProgress(site, 42, 65, 64, 100, false, 1))
        }
    }

    fun openOfflineAccount(withCache: Boolean = true) = runBlocking {
        if (withCache) settings.setConfirmedFilters(site, "id:7", """{"id":7,"safe":true,"blocked":"blocked","blockAuthors":false}""")
        settingsFailure = "network"
        withContext(Dispatchers.Main) { session.session.switchAccount(Credentials("reader", "key", "7")) }
        withTimeout(5_000) {
            session.session.preferences.state.first {
                if (withCache) it.isCachedFilter else !it.loading && !it.filterReady && it.error != null
            }
        }
    }

    fun seedRecords(vararg records: DownloadRecord) = runBlocking {
        check(AndroidDownloadStore(context, db, settings).save(records.toList()))
    }

    fun storedDownloads() = runBlocking { AndroidDownloadStore(context, db, settings).load() }

    fun localImage(name: String) = image.copyTo(context.filesDir.resolve(name))

    fun switchToUnconfirmedAccount() {
        settingsFailure = "network"
        session.session.switchAccount(Credentials("other", "key", "8"))
    }

    fun denyAccess() {
        settingsFailure = "denied"
        session.session.preferences.refresh()
    }

    fun seedDownloads(includeSaved: Boolean = true) = runBlocking {
        val records = (if (includeSaved) 65L..66L else 66L..66L).map { id ->
            DownloadRecord(
                site = site.id, postId = id, filename = "$id.png", mime = "image/png", sourceUrl = "",
                state = DownloadState.DONE, localUri = image.toURI().toString(), rating = "s", ext = "png",
                width = 8, height = 8, hasNotes = true,
                tags = listOf(if (id == 65L) "comic" else "blocked"),
            ).withSelections(false, listOf(PoolMembership(42, "Local chapter", id.toInt() - 1, 100)))
        }
        check(AndroidDownloadStore(context, db, settings).save(records))
        session.offlineNotesRepository.save(65, listOf(Note(65, 65, 1, 1, 5, 5, true, "Saved translation")))
    }

    fun disableSafeMode() = runBlocking {
        settings.edit { it.updateContent(site) { content -> content.copy(safeOnly = false) } }
        withTimeout(5000) { settings.settings.first { !it.contentFor(site).safeOnly } }
        setFilter(safe = false)
    }

    fun setLocalSafety(safe: Boolean) {
        session.session.safeOnly.value = safe
    }

    fun setFilter(blocked: String = "", blockAuthors: Boolean = false, safe: Boolean = true) {
        session.session.preferences.restoreGuest(SitePreferences(1, "guest", blocked = blocked, blockAuthors = blockAuthors, safe = safe))
    }

    fun seedSingle(rating: String? = "s", tags: List<String> = listOf("comic")) = runBlocking {
        val record = DownloadRecord(
            site = site.id, postId = 65, filename = "65.png", mime = "image/png", sourceUrl = "",
            state = DownloadState.DONE, localUri = image.toURI().toString(), rating = rating, ext = "png",
            width = 8, height = 8, hasNotes = true, tags = tags,
        )
        check(AndroidDownloadStore(context, db, settings).save(listOf(record)))
        session.offlineNotesRepository.save(65, listOf(Note(65, 65, 1, 1, 5, 5, true, "Saved translation")))
        val post = record.toLocalPost().copy(original = image.toURI().toString())
        val folder = libraries.bookmarks.createFolder("Reading") as BookmarkFolderResult.Created
        check(libraries.bookmarks.bookmarkInFolder(post, folder.folder.folderId))
        libraries.browsingHistory.record(post)
    }

    fun librarySnapshot() = runBlocking {
        check(image.length() > 0)
        listOf(
            libraries.bookmarks.readSnapshot(), libraries.browsingHistory.readSnapshot(),
            libraries.poolBookmarks.readSnapshot(), libraries.readingProgress.readSnapshot(),
            AndroidDownloadStore(context, db, settings).load(), session.offlineNotesRepository.load(65),
        )
    }

    fun progress() = checkNotNull(progress(42))

    fun progress(poolId: Long) = runBlocking {
        ReadingProgressRepository(RoomReadingProgressStore(db.readingProgressDao()), site).load(poolId)
    }

    @Composable fun Show(route: AppRoute) {
        val stack = rememberSaveable(saver = AppRouteBackStackSaver) { NavBackStack<AppRoute>(AppRoute.Browse, route) }
        ExyzTheme {
            GalleryApp(site, session, settings, db, downloads, updates, {}, stack) {}
        }
    }

    override fun close() {
        orderReady.complete(Unit)
        session.release()
        db.close()
        context.filesDir.deleteRecursively()
        target.deleteSharedPreferences(name)
    }
}
