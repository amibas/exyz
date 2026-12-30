package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolReadOutcome
import net.exyz.app.model.PoolReadingDecision
import net.exyz.app.model.toPoolSummary
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.SiteSession
import net.exyz.app.state.visibleList
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.ui.GalleryPageScaffold
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.cachedFilterNotice
import net.exyz.app.ui.displayControls
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.pools.BookmarksSwitcher
import net.exyz.app.ui.pools.PoolBookmarksScreen
import net.exyz.app.ui.pools.PoolQuickReadEffect
import net.exyz.app.ui.pools.resolveQuickRead
import net.exyz.app.ui.rememberPoolPolicy

internal class QuickReadState {
    var request by mutableStateOf<PoolBookmark?>(null)
    var recovery by mutableStateOf<Pair<Long, PoolReadingDecision>?>(null)
}

@Composable
internal fun rememberQuickReadState(session: SiteSession, epoch: Long): QuickReadState {
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    return remember(session, epoch, prefs.effectiveSafe(safeOnly), prefs.value.rules, prefs.value.blockAuthors) {
        QuickReadState()
    }
}

@Composable
internal fun BookmarksRoute(
    session: SiteSessionContainer,
    settings: SettingsRepository,
    downloads: DownloadCoordinator,
    downloadsReady: Boolean,
    bookmarkPostsState: BookmarkPostsState,
    quickRead: QuickReadState,
    poolsSelected: Boolean,
    selectPools: (Boolean) -> Unit,
    grid: PostGridScrollStates,
    chrome: GalleryChrome,
    actions: PostListActions,
    lists: PostLists,
) {
    val siteSession = session.session
    val preferences by siteSession.preferences.state.collectAsStateWithLifecycle()
    val controls = settings.displayControls(Destination.Bookmarks)
    chrome.TrackScroll(actions.navigator.current == AppRoute.Bookmarks, grid.takeUnless { poolsSelected }, controls.display)
    GalleryPageScaffold(Destination.Bookmarks, chrome, controls, bookmarksPools = poolsSelected) {
        cachedFilterNotice(preferences, siteSession.preferences::refresh)?.invoke(Modifier)
        BookmarksSwitcher(pools = poolsSelected) {
            quickRead.request = null
            selectPools(it)
        }
        if (poolsSelected) {
            ReaderPreferenceGate(preferences, siteSession.preferences::refresh, login = actions.navigator::openLogin) {
                BookmarkedPools(session, downloads, downloadsReady, actions.library, actions.navigator, chrome, quickRead)
            }
        } else {
            BookmarkedPosts(bookmarkPostsState, grid, controls.display, chrome, actions, lists)
        }
    }
}

@Composable
private fun BookmarkedPosts(
    state: BookmarkPostsState,
    grid: PostGridScrollStates,
    display: GalleryDisplaySettings,
    chrome: GalleryChrome,
    actions: PostListActions,
    lists: PostLists,
) {
    val libraryVm = actions.library
    val session = libraryVm.siteSession
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val account by session.account.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val saved by libraryVm.bookmarks.collectAsStateWithLifecycle()
    val folders by libraryVm.bookmarkFolders.collectAsStateWithLifecycle()
    val assignments by libraryVm.bookmarkFolderByPostId.collectAsStateWithLifecycle()
    val visible = remember(saved, prefs, safeOnly, revoked) { session.visibleList(saved) }
    val filter = state.filter
    BookmarkPostsContent(
        state = state,
        folders = folders,
        assignments = assignments,
        posts = visible,
        contentFiltered = visible.isEmpty() && saved.isNotEmpty(),
        grid = grid,
        display = display,
        showStats = prefs.fullPreferences?.showStats == true,
        pendingFavorites = account.pendingFavoriteIds,
        open = { post -> actions.open(Destination.Bookmarks) { lists.bookmarkOpening(post, filter) } },
        bookmark = libraryVm::toggleBookmark,
        favorite = actions::favorite,
        chooseFolder = actions.picker::open,
        createFolder = libraryVm::createBookmarkFolder,
        renameFolder = libraryVm::renameBookmarkFolder,
        deleteFolder = libraryVm::deleteBookmarkFolder,
        moveBookmarks = libraryVm::moveBookmarksToFolder,
        reserveBottomBar = chrome.reserveBottomBar,
        bottomBarHeight = chrome.bottomBarHeight,
        interactive = true,
    )
}

@Composable
private fun BookmarkedPools(
    session: SiteSessionContainer,
    downloads: DownloadCoordinator,
    downloadsReady: Boolean,
    library: LibraryViewModel,
    navigator: AppNavigator,
    chrome: GalleryChrome,
    quickRead: QuickReadState,
) {
    val siteSession = session.session
    val poolPolicy = siteSession.rememberPoolPolicy()
    val poolBookmarks by library.poolBookmarks.collectAsStateWithLifecycle()
    val progressItems by library.readingProgress.collectAsStateWithLifecycle(library.readingProgress.replayCache.lastOrNull())
    val readingProgress = remember(progressItems) { progressItems.orEmpty().associateBy { it.poolId } }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(R.string.pool_bookmarks_read_unavailable)
    PoolQuickReadEffect(
        request = quickRead.request,
        enabled = downloadsReady && navigator.current == AppRoute.Bookmarks,
        policy = poolPolicy,
        resolve = { bookmark ->
            val retry = quickRead.recovery?.takeIf { it.first == bookmark.poolId }?.second?.unresolvedTarget?.postId
            quickRead.recovery = null
            resolveQuickRead(bookmark, session, downloads, retry) { decision ->
                if (quickRead.request === bookmark && navigator.current == AppRoute.Bookmarks &&
                    (decision.unresolvedTarget != null || decision.outcome == PoolReadOutcome.LOADING)
                ) {
                    quickRead.recovery = bookmark.poolId to decision
                }
            }
        },
        onResolved = resolved@{ bookmark, route ->
            if (quickRead.request !== bookmark || navigator.current != AppRoute.Bookmarks) return@resolved
            if (route != null) navigator.openPoolReader(route.poolId, route.startPostId, route.offlineOnly)
            else if (quickRead.recovery == null) scope.launch { chrome.snacks.showSnackbar(unavailable) }
        },
        onFinished = { if (quickRead.request === it) quickRead.request = null },
    )
    PoolBookmarksScreen(
        bookmarks = poolBookmarks,
        progress = readingProgress,
        coverFilterKey = poolPolicy.coverFilterKey(),
        bottomPadding = PaddingValues(bottom = if (chrome.showBottomBar) chrome.bottomBarHeight + 16.dp else 16.dp),
        openingPool = quickRead.request?.poolId,
        onOpenPool = {
            quickRead.request = null
            siteSession.poolCache.put(it.toPoolSummary())
            navigator.openPoolDetail(it.poolId, fromBookmark = true)
        },
        onQuickRead = { quickRead.request = it },
        recovery = quickRead.recovery?.let { (id, decision) ->
            val alternative = decision.alternative?.takeUnless { it.postId in poolPolicy.deniedIds || it.postId in poolPolicy.revokedIds }
            if (siteSession.poolCoordinator.currentOrderVersion(id) == decision.orderVersion) {
                id to decision.copy(alternative = alternative)
            } else null
        },
        onOpenAlternative = { poolId, postId ->
            quickRead.recovery = null
            navigator.openPoolReader(poolId, postId)
        },
    )
}
