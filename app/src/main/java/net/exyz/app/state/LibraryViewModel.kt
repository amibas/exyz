package net.exyz.app.state

import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import net.exyz.app.data.BrowsingHistoryRecorder
import net.exyz.app.data.BrowsingHistoryRepository
import net.exyz.app.data.BookmarkRepository
import net.exyz.app.data.PoolBookmarkRepository
import net.exyz.app.data.ReadingProgressRepository
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.model.BookmarkFilter
import net.exyz.app.model.filterByBookmarkFolder
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolPageRequest
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import java.io.IOException

/**
 * Site-scoped [ViewModel] owning Local Library state:
 * **Post Bookmarks** / **Bookmark Folders**, **Browsing History**, **Pool Bookmarks**,
 * and **Reading Progress**, with reactive [SiteSession.favoriteOverrides] overlay.
 */
internal class LibraryViewModel(
    val siteSession: SiteSession,
    private val bookmarkRepository: BookmarkRepository,
    private val browsingHistoryRepository: BrowsingHistoryRepository,
    private val poolBookmarkRepository: PoolBookmarkRepository,
    private val readingProgressRepository: ReadingProgressRepository,
    private val settingsRepository: SettingsRepository,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    constructor(
        siteSession: SiteSession,
        libraries: SiteLibraryRepositories,
        settingsRepository: SettingsRepository,
        coroutineScope: CoroutineScope? = null,
    ) : this(
        siteSession = siteSession,
        bookmarkRepository = libraries.bookmarks,
        browsingHistoryRepository = libraries.browsingHistory,
        poolBookmarkRepository = libraries.poolBookmarks,
        readingProgressRepository = libraries.readingProgress,
        settingsRepository = settingsRepository,
        coroutineScope = coroutineScope,
    )

    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val site = siteSession.site

    private val _historyWriteFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val historyWriteFailures = _historyWriteFailures.asSharedFlow()
    private val browsingHistoryRecorder = BrowsingHistoryRecorder(
        browsingHistoryRepository,
        site,
    ) { settingsRepository.settings.value.recordBrowsingHistory }

    val bookmarks: StateFlow<List<Post>> = combine(
        bookmarkRepository.bookmarks,
        siteSession.favoriteOverrides,
    ) { posts, overrides ->
        posts.withFavoriteOverrides(overrides)
    }.stateIn(vmScope, SharingStarted.Eagerly, bookmarkRepository.bookmarks.value)

    // The initial empty repository has not yet confirmed whether a restored folder still exists.
    val bookmarkFolders: StateFlow<List<BookmarkFolder>?> = bookmarkRepository.folders
        .onStart { bookmarkRepository.load() }
        .stateIn(vmScope, SharingStarted.Eagerly, null)
    val bookmarkFolderByPostId: StateFlow<Map<Long, String?>> = bookmarkRepository.folderByPostId

    val browsingHistory: StateFlow<List<BrowsingHistoryEntry>> = browsingHistoryRepository.history

    val historyFavoriteOverrides: StateFlow<Map<Long, Boolean>> = siteSession.favoriteOverrides

    val poolBookmarks: StateFlow<List<PoolBookmark>> = poolBookmarkRepository.bookmarks
    val bookmarkedPoolIds: StateFlow<Set<Long>> = poolBookmarkRepository.bookmarkedIds
    val readingProgress = readingProgressRepository.durableProgress.shareIn(vmScope, SharingStarted.Eagerly, replay = 1)

    val recordBrowsingHistory: StateFlow<Boolean> = settingsRepository.settings
        .map { it.recordBrowsingHistory }
        .stateIn(vmScope, SharingStarted.Eagerly, settingsRepository.settings.value.recordBrowsingHistory)

    init {
        vmScope.launch { browsingHistoryRepository.load() }
        vmScope.launch { poolBookmarkRepository.load() }
    }

    fun bookmarkNeighbors(id: Long, filter: BookmarkFilter?): Pair<Post?, Post?> {
        val posts = bookmarks.value.filterByBookmarkFolder(bookmarkFolderByPostId.value, filter, bookmarkFolders.value)
        return siteSession.listNeighbors(posts, id)
    }

    fun toggleBookmark(post: Post) {
        if (post.site != site) return
        siteSession.postCache.put(post)
        bookmarkRepository.toggleBookmark(post)
    }

    suspend fun createBookmarkFolder(name: String) = bookmarkRepository.createFolder(name)

    suspend fun renameBookmarkFolder(folderId: String, name: String) =
        bookmarkRepository.renameFolder(folderId, name)

    suspend fun deleteBookmarkFolder(folderId: String) = bookmarkRepository.deleteFolder(folderId)

    suspend fun moveBookmarksToFolder(postIds: Set<Long>, folderId: String?) =
        bookmarkRepository.moveBookmarks(postIds, folderId)

    suspend fun assignBookmarkToFolder(post: Post, folderId: String?): Boolean {
        if (post.site != site) return false
        siteSession.postCache.put(post)
        return bookmarkRepository.bookmarkInFolder(post, folderId)
    }

    fun recordBrowsingHistory(post: Post) {
        siteSession.postCache.put(post)
        vmScope.launch {
            try {
                browsingHistoryRecorder.postOpened(post)
            } catch (_: SQLiteException) {
                _historyWriteFailures.emit(Unit)
            } catch (_: IOException) {
                _historyWriteFailures.emit(Unit)
            }
        }
    }

    fun removeBrowsingHistory(postId: Long) {
        vmScope.launch { browsingHistoryRepository.remove(postId) }
    }

    fun clearBrowsingHistory() {
        vmScope.launch { browsingHistoryRepository.clear() }
    }

    fun setRecordBrowsingHistory(enabled: Boolean) {
        settingsRepository.setRecordBrowsingHistory(enabled)
    }

    fun togglePoolBookmark(pool: PoolSummary, coverUrl: String? = null, filterKey: String? = null) {
        vmScope.launch { poolBookmarkRepository.toggle(pool, coverUrl, filterKey) }
    }

    suspend fun recordPoolReadingProgress(request: PoolPageRequest, settlement: PoolPageSettlement) {
        val order = request.order
        val page = request.page
        if (page.postId != settlement.postId || page.slot != settlement.pageIndex || order.site != site) return
        fun current(): Boolean = request.epoch == siteSession.epoch.get() && siteSession.isFilterPolicyReady() &&
            (order.orderVersion == 0L || order.orderVersion == siteSession.poolCoordinator.currentOrderVersion(order.poolId)) &&
            page.postId !in siteSession.postCache.revokedIds.value && page.postId !in siteSession.poolCoordinator.deniedIds.value
        if (!current()) return
        readingProgressRepository.save(
            poolId = order.poolId,
            lastPostId = page.postId,
            lastPageIndex = page.slot,
            totalPosts = settlement.totalPosts,
            completed = request.confirmedEnd,
            canCommit = { request.stillReadable() && current() },
        )
    }
}
