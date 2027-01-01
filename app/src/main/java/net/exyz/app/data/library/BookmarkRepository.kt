package net.exyz.app.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkFolderNameError
import net.exyz.app.model.BookmarkFolderNameValidation
import net.exyz.app.model.BookmarkFolderResult
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.Site
import net.exyz.app.model.bookmarkFolderNameKey
import net.exyz.app.model.bookmarkFolderOrder
import net.exyz.app.model.validateBookmarkFolderName
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal interface BookmarkCodec {
    fun encode(post: Post): String
    fun decode(payload: String, site: Site, forRestore: Boolean = false): Post?
}

internal object PostJsonBookmarkCodec : BookmarkCodec {
    override fun encode(post: Post): String = PostJson.toJson(post.copy(favorited = false)).toString()

    override fun decode(payload: String, site: Site, forRestore: Boolean): Post? =
        if (forRestore) PostJson.fromRestoreRow(JSONObject(payload), site).copy(favorited = false)
        else runCatching { PostJson.fromJson(JSONObject(payload), site).copy(favorited = false) }.getOrNull()
}

/** Persistence boundary for Site-scoped Post Bookmarks and Bookmark Folders. */
internal interface BookmarkStore {
    suspend fun loadBookmarks(site: String): List<BookmarkEntity>
    suspend fun replaceBookmarks(site: String, items: List<BookmarkEntity>)
    suspend fun prepend(item: BookmarkEntity)
    suspend fun deleteBookmark(site: String, postId: Long)
    suspend fun updatePayload(site: String, postId: Long, payload: String)
    suspend fun loadFolders(site: String): List<BookmarkFolderEntity>
    suspend fun insertFolder(item: BookmarkFolderEntity)
    suspend fun renameFolder(site: String, folderId: String, name: String): Boolean
    suspend fun deleteFolder(site: String, folderId: String): Boolean
    suspend fun moveBookmarks(site: String, postIds: Set<Long>, folderId: String?): Int
    suspend fun replaceLibrary(
        site: String,
        folders: List<BookmarkFolderEntity>,
        bookmarks: List<BookmarkEntity>,
    )
}

internal class RoomBookmarkStore(
    private val bookmarks: BookmarkDao,
    private val folders: BookmarkFolderDao,
) : BookmarkStore {
    override suspend fun loadBookmarks(site: String): List<BookmarkEntity> = bookmarks.loadAll(site)

    override suspend fun replaceBookmarks(site: String, items: List<BookmarkEntity>) =
        bookmarks.replaceAll(site, items)

    override suspend fun prepend(item: BookmarkEntity) = bookmarks.prepend(item)

    override suspend fun deleteBookmark(site: String, postId: Long) = bookmarks.delete(site, postId)

    override suspend fun updatePayload(site: String, postId: Long, payload: String) =
        bookmarks.updatePayload(site, postId, payload)

    override suspend fun loadFolders(site: String): List<BookmarkFolderEntity> = folders.loadAll(site)

    override suspend fun insertFolder(item: BookmarkFolderEntity) = folders.insert(item)

    override suspend fun renameFolder(site: String, folderId: String, name: String): Boolean =
        folders.rename(site, folderId, name) > 0

    override suspend fun deleteFolder(site: String, folderId: String): Boolean =
        folders.deleteFolderUncategorizing(site, folderId)

    override suspend fun moveBookmarks(site: String, postIds: Set<Long>, folderId: String?): Int =
        bookmarks.moveFolders(site, postIds, folderId)

    override suspend fun replaceLibrary(
        site: String,
        folders: List<BookmarkFolderEntity>,
        bookmarks: List<BookmarkEntity>,
    ) = this.folders.replaceLibrary(site, folders, bookmarks)
}

internal class BookmarkRepository(
    private val store: BookmarkStore,
    private val site: Site,
    private val codec: BookmarkCodec = PostJsonBookmarkCodec,
    private val legacyMigration: (suspend (Boolean) -> Unit)? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val newFolderId: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    private val _bookmarks = MutableStateFlow<List<Post>>(emptyList())
    val bookmarks: StateFlow<List<Post>> = _bookmarks.asStateFlow()
    private val _folders = MutableStateFlow<List<BookmarkFolder>>(emptyList())
    val folders: StateFlow<List<BookmarkFolder>> = _folders.asStateFlow()
    private val _folderByPostId = MutableStateFlow<Map<Long, String?>>(emptyMap())
    val folderByPostId: StateFlow<Map<Long, String?>> = _folderByPostId.asStateFlow()

    /** Loads Post Bookmarks for this Site in display order (newest first). */
    suspend fun load(): List<Post> = withContext(Dispatchers.IO) {
        mutex.withLock {
            reloadLocked()
            _bookmarks.value
        }
    }

    suspend fun findBookmark(postId: Long): Post? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            _bookmarks.value.firstOrNull { it.id == postId }
        }
    }

    fun toggleBookmark(post: Post) {
        require(post.site == site)
        // Keep the write queued even if the originating screen closes.
        writes.launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    ensureLoadedLocked()
                    val assignments = _folderByPostId.value
                    if (post.id in assignments) {
                        store.deleteBookmark(site.id, post.id)
                        _bookmarks.value = _bookmarks.value.filterNot { it.id == post.id }
                        _folderByPostId.value = assignments - post.id
                    } else {
                        store.prepend(post.toEntity())
                        _bookmarks.value = listOf(post.withoutFavorite()) + _bookmarks.value
                        _folderByPostId.value = assignments + (post.id to null)
                    }
                }
            }
        }
    }

    suspend fun refreshBookmark(post: Post) {
        require(post.site == site)
        mutex.withLock {
            withContext(Dispatchers.IO) {
                ensureLoadedLocked()
                if (post.id !in _folderByPostId.value) return@withContext
                val updated = post.withoutFavorite()
                store.updatePayload(site.id, updated.id, codec.encode(updated))
                _bookmarks.value = _bookmarks.value.map { if (it.id == updated.id) updated else it }
            }
        }
    }

    suspend fun createFolder(rawName: String): BookmarkFolderResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val folders = freshFoldersLocked()
            when (val validation = validateBookmarkFolderName(rawName, folders)) {
                BookmarkFolderNameValidation.Blank ->
                    BookmarkFolderResult.InvalidName(BookmarkFolderNameError.BLANK)
                BookmarkFolderNameValidation.Duplicate ->
                    BookmarkFolderResult.InvalidName(BookmarkFolderNameError.DUPLICATE)
                is BookmarkFolderNameValidation.Valid -> {
                    val folder = BookmarkFolder(site, newFolderId(), validation.name, now())
                    store.insertFolder(folder.toEntity())
                    publishFolders(folders + folder)
                    BookmarkFolderResult.Created(folder)
                }
            }
        }
    }

    suspend fun renameFolder(folderId: String, rawName: String): BookmarkFolderResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val folders = freshFoldersLocked()
            val target = folders.firstOrNull { it.folderId == folderId }
                ?: return@withLock BookmarkFolderResult.NotFound
            when (val validation = validateBookmarkFolderName(rawName, folders, excludeFolderId = folderId)) {
                BookmarkFolderNameValidation.Blank ->
                    BookmarkFolderResult.InvalidName(BookmarkFolderNameError.BLANK)
                BookmarkFolderNameValidation.Duplicate ->
                    BookmarkFolderResult.InvalidName(BookmarkFolderNameError.DUPLICATE)
                is BookmarkFolderNameValidation.Valid -> {
                    val renamed = target.copy(name = validation.name)
                    if (!store.renameFolder(site.id, folderId, renamed.name)) {
                        return@withLock BookmarkFolderResult.NotFound
                    }
                    publishFolders(folders.map { if (it.folderId == folderId) renamed else it })
                    BookmarkFolderResult.Renamed(renamed)
                }
            }
        }
    }

    suspend fun deleteFolder(folderId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val deleted = store.deleteFolder(site.id, folderId)
            if (!deleted) return@withLock false
            publishFolders(freshFoldersLocked())
            val next = LinkedHashMap(_folderByPostId.value)
            var changed = false
            for ((postId, assigned) in next) {
                if (assigned == folderId) {
                    next[postId] = null
                    changed = true
                }
            }
            if (changed) _folderByPostId.value = next
            true
        }
    }

    suspend fun moveBookmark(postId: Long, folderId: String?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { moveBookmarksLocked(setOf(postId), folderId) == 1 }
    }

    /** Moves every selected Post Bookmark to [folderId] (or Uncategorized when null) in one write. */
    suspend fun moveBookmarks(postIds: Set<Long>, folderId: String?): Int = withContext(Dispatchers.IO) {
        mutex.withLock { moveBookmarksLocked(postIds, folderId) }
    }

    /**
     * Bookmarks [post] directly into [folderId], or moves an existing Post Bookmark there.
     * Returns false when the post belongs to another Site or the target folder does not exist.
     */
    suspend fun bookmarkInFolder(post: Post, folderId: String?): Boolean = withContext(Dispatchers.IO) {
        if (post.site != site) return@withContext false
        mutex.withLock {
            ensureLoadedLocked()
            val folders = freshFoldersLocked()
            if (folderId != null && folders.none { it.folderId == folderId }) return@withLock false
            if (store.moveBookmarks(site.id, setOf(post.id), folderId) == 0) {
                store.prepend(post.toEntity(folderId))
                _bookmarks.value = listOf(post.withoutFavorite()) + _bookmarks.value
            }
            _folderByPostId.value = _folderByPostId.value + (post.id to folderId)
            true
        }
    }

    suspend fun readSnapshot(forRestore: Boolean = false): BookmarkLibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock { snapshotLocked(forRestore) }
    }

    private suspend fun snapshotLocked(forRestore: Boolean): BookmarkLibrarySnapshot {
        val bookmarks = reloadLocked(forRestore)
        return BookmarkLibrarySnapshot(site, _folders.value, bookmarks)
    }

    suspend fun replaceSnapshot(snapshot: BookmarkLibrarySnapshot, expected: BookmarkLibrarySnapshot? = null) = withContext(Dispatchers.IO) {
        require(snapshot.site == site) { "snapshot belongs to another Site" }
        require(snapshot.folders.all { it.site == site })
        require(snapshot.bookmarks.all { it.post.site == site })
        val folderIds = snapshot.folders.mapTo(HashSet()) { it.folderId }
        require(folderIds.size == snapshot.folders.size)
        require(snapshot.folders.all { it.name.isNotBlank() })
        require(snapshot.folders.map { bookmarkFolderNameKey(it.name) }.toSet().size == snapshot.folders.size)
        require(snapshot.bookmarks.map { it.post.id }.toSet().size == snapshot.bookmarks.size)
        require(snapshot.bookmarks.all { it.folderId == null || it.folderId in folderIds })
        mutex.withLock {
            if (expected == null) migrateLegacyLocked()
            else if (snapshotLocked(forRestore = true) != expected) throw RestoreConflict()
            val folders = snapshot.folders.map { folder ->
                val name = folder.name.trim()
                if (name == folder.name) folder else folder.copy(name = name)
            }
            val bookmarks = snapshot.bookmarks.mapIndexed { index, bookmark ->
                bookmark.post.toEntity(bookmark.folderId).copy(position = index)
            }
            store.replaceLibrary(site.id, folders.map { it.toEntity() }, bookmarks)
            publishFolders(folders)
            publishBookmarks(snapshot.bookmarks)
            loaded = true
        }
    }

    private suspend fun moveBookmarksLocked(postIds: Set<Long>, folderId: String?): Int {
        if (postIds.isEmpty()) return 0
        ensureLoadedLocked()
        val folders = freshFoldersLocked()
        if (folderId != null && folders.none { it.folderId == folderId }) return 0
        val assignments = _folderByPostId.value
        val moved = store.moveBookmarks(site.id, postIds, folderId)
        if (moved > 0) {
            val next = LinkedHashMap(assignments)
            postIds.forEach { id -> if (id in next) next[id] = folderId }
            _folderByPostId.value = next
        }
        return moved
    }

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun migrateLegacyLocked(forRestore: Boolean = false) {
        legacyMigration?.invoke(forRestore)
    }

    private suspend fun reloadLocked(forRestore: Boolean = false): List<PostBookmark> {
        migrateLegacyLocked(forRestore)
        val folders = freshFoldersLocked(forRestore)
        val folderIds = folders.mapTo(HashSet()) { it.folderId }
        val bookmarkRows = store.loadBookmarks(site.id)
            .filter { it.site == site.id }
            .sortedBy { it.position }
        val bookmarks = ArrayList<PostBookmark>(bookmarkRows.size)
        for (row in bookmarkRows) {
            val post = codec.decode(row.payload, site, forRestore)
            if (post == null || post.site != site || post.id != row.postId) {
                check(!forRestore)
                continue
            }
            val folderId = row.folderId?.takeIf { it in folderIds }
            if (forRestore) check(folderId == row.folderId)
            bookmarks += PostBookmark(post, folderId)
        }
        publishBookmarks(bookmarks)
        loaded = true
        return bookmarks
    }

    private suspend fun freshFoldersLocked(forRestore: Boolean = false): List<BookmarkFolder> {
        val folders = store.loadFolders(site.id)
            .filter { it.site == site.id }
            .map { it.toModel(site) }
            .distinctBy { it.folderId }
            .sortedWith(bookmarkFolderOrder)
        if (forRestore) {
            check(folders.none { it.folderId.isBlank() || it.name.isBlank() })
            check(folders.mapTo(HashSet()) { bookmarkFolderNameKey(it.name) }.size == folders.size)
        }
        publishFolders(folders)
        return folders
    }

    private fun publishFolders(folders: List<BookmarkFolder>) {
        _folders.value = folders.sortedWith(bookmarkFolderOrder)
    }

    private fun publishBookmarks(bookmarks: List<PostBookmark>) {
        _bookmarks.value = bookmarks.map { it.post.withoutFavorite() }
        _folderByPostId.value = bookmarks.associate { it.post.id to it.folderId }
    }

    private fun Post.withoutFavorite(): Post = if (favorited) copy(favorited = false) else this

    private fun Post.toEntity(folderId: String? = null) =
        BookmarkEntity(site.id, id, 0, codec.encode(withoutFavorite()), folderId)

    private fun BookmarkFolder.toEntity() = BookmarkFolderEntity(site.id, folderId, name, createdAt)

    private fun BookmarkFolderEntity.toModel(site: Site) = BookmarkFolder(site, folderId, name, createdAt)

    companion object {
        private val locks = Site.entries.associateWith { Mutex() }
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun create(context: Context, database: AppDatabase, site: Site): BookmarkRepository {
            val application = context.applicationContext
            val store = RoomBookmarkStore(database.bookmarkDao(), database.bookmarkFolderDao())
            return BookmarkRepository(
                store = store,
                site = site,
                legacyMigration = if (site == Site.E621) {
                    { forRestore -> importLegacyBookmarks(application, store, forRestore) }
                } else {
                    null
                },
            )
        }

        private suspend fun importLegacyBookmarks(context: Context, store: BookmarkStore, forRestore: Boolean) {
            val prefs = context.getSharedPreferences("e621_local", Context.MODE_PRIVATE)
            val raw = prefs.getString("bookmarks", null) ?: return
            val posts = if (forRestore) {
                val entries = JSONArray(raw)
                List(entries.length()) { PostJson.fromRestoreRow(entries.getJSONObject(it), Site.E621) }
            } else PostJson.decodeList(raw, Site.E621)
            if (posts.isNotEmpty() && store.loadBookmarks(Site.E621.id).isEmpty()) {
                store.replaceBookmarks(
                    Site.E621.id,
                    posts.mapIndexed { index, post ->
                        BookmarkEntity(
                            site = Site.E621.id,
                            postId = post.id,
                            position = index,
                            payload = PostJsonBookmarkCodec.encode(post),
                        )
                    },
                )
            }
            // Persist the removal before Room can become empty and trigger legacy reimport on restart.
            prefs.edit(commit = true) { remove("bookmarks") }
        }
    }
}
