package net.exyz.app.ui.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Post
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.ui.GalleryPageScaffold
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.cachedFilterNotice
import net.exyz.app.ui.displayControls
import net.exyz.app.ui.gallery.PostGridScrollStates
import net.exyz.app.ui.gallery.PostListActions
import net.exyz.app.ui.gallery.PostLists
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.savedPostIds

@Composable
internal fun rememberHistoryPosts(libraryVm: LibraryViewModel, favoritesVm: FavoritesViewModel): List<Post> {
    val session = libraryVm.siteSession
    val prefState by session.preferences.state.collectAsStateWithLifecycle()
    val prefs = prefState.value
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val safe = prefState.effectiveSafe(safeOnly)
    val favoritesState by favoritesVm.state.collectAsStateWithLifecycle()
    val browsingHistory by libraryVm.browsingHistory.collectAsStateWithLifecycle()
    val historyFavoriteChanges by libraryVm.historyFavoriteOverrides.collectAsStateWithLifecycle()
    val knownFavorites = remember(favoritesState.posts) { favoritesState.posts.mapTo(HashSet()) { it.id } }
    val revokedIds by session.postCache.revokedIds.collectAsStateWithLifecycle()
    return remember(browsingHistory, safe, prefState, revokedIds, knownFavorites, historyFavoriteChanges) {
        if (!prefState.filterReady) emptyList()
        else visibleHistoryPosts(browsingHistory, safe, prefs.rules, prefs.blockAuthors, revokedIds).map { post ->
            if (historyFavoriteChanges[post.id] ?: (post.id in knownFavorites)) post.copy(favorited = true) else post
        }
    }
}

@Composable
internal fun HistoryRoute(
    favoritesVm: FavoritesViewModel,
    settingsStore: SettingsRepository,
    grid: PostGridScrollStates,
    chrome: GalleryChrome,
    actions: PostListActions,
    lists: PostLists,
) {
    val libraryVm = actions.library
    val session = libraryVm.siteSession
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val account by session.account.collectAsStateWithLifecycle()
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val browsingHistory by libraryVm.browsingHistory.collectAsStateWithLifecycle()
    val posts = rememberHistoryPosts(libraryVm, favoritesVm)
    val controls = settingsStore.displayControls(Destination.History)
    chrome.TrackScroll(actions.navigator.current == AppRoute.History, grid, controls.display)
    GalleryPageScaffold(Destination.History, chrome, controls) {
        cachedFilterNotice(prefs, session.preferences::refresh)?.invoke(Modifier)
        HistoryScreen(
            posts = posts,
            hasEntries = browsingHistory.isNotEmpty(),
            recordingEnabled = appSettings.recordBrowsingHistory,
            site = session.site,
            saved = libraryVm.savedPostIds(),
            states = grid,
            display = controls.display,
            showStats = prefs.fullPreferences?.showStats == true,
            pendingFavorites = account.pendingFavoriteIds,
            onToggleRecording = libraryVm::setRecordBrowsingHistory,
            onRemove = libraryVm::removeBrowsingHistory,
            onClear = libraryVm::clearBrowsingHistory,
            preferenceStatus = if (prefs.filterReady) null else ({
                ReaderPreferenceGate(prefs, session.preferences::refresh, login = actions.navigator::openLogin) {}
            }),
            onOpen = { selected -> actions.open(Destination.History) { lists.historyOpening(selected, posts) } },
            onBookmark = libraryVm::toggleBookmark,
            chooseBookmarkFolder = actions.picker::open,
            onFavorite = actions::favorite,
            reserveBottomBar = chrome.reserveBottomBar,
            bottomBarHeight = chrome.bottomBarHeight,
        )
    }
}
