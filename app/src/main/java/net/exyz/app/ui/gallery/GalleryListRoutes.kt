package net.exyz.app.ui.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.PopularScale
import net.exyz.app.model.Post
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.PostBrowsingSequences
import net.exyz.app.state.SortMode
import net.exyz.app.ui.DisplayControls
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.ui.GalleryPageScaffold
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.cachedFilterNotice
import net.exyz.app.ui.displayControls
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.navigation.topLevelDestination
import net.exyz.app.ui.savedPostIds

/** Revalidate the visible origin at the time of the click, including callbacks from an outgoing entry. */
internal class PostListActions(
    val library: LibraryViewModel,
    val picker: BookmarkPickerState,
    val navigator: AppNavigator,
    private val sequences: PostBrowsingSequences,
    private val epoch: Long,
) {
    private val session = library.siteSession

    fun openGrid(target: Destination, search: AppRoute.Search?, results: GalleryResults, selected: Post) {
        open(target, search) { results.opening(selected, sequences, epoch) }
    }

    fun open(target: Destination, search: AppRoute.Search? = null, resolve: () -> PostOpening?) {
        synchronized(session) {
            if (session.epoch.get() != epoch) return
            val current = navigator.current
            if (search != null) {
                if ((current as? AppRoute.Search)?.entryId != search.entryId) return
            } else if (current.topLevelDestination != target) return
            val opening = resolve() ?: return
            session.postCache.put(opening.post)
            navigator.openPost(
                opening.post.id, opening.source, bookmarkFilter = opening.bookmarkFilter,
                sequenceId = opening.sequenceId, subscriptionScope = opening.subscriptionScope,
            )
        }
    }

    fun favorite(post: Post) {
        if (session.account.value.signedIn) session.toggleFavorite(post) else navigator.openLogin()
    }
}

@Composable
internal fun rememberFeedResults(
    model: FeedViewModel,
    state: GalleryUiState,
    display: GalleryDisplaySettings,
    grid: PostGridScrollStates,
    search: Boolean,
): FeedResults {
    val session = model.siteSession
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val epoch by session.sessionEpoch.collectAsStateWithLifecycle()
    return remember(model, state, display, grid, search, prefs, safeOnly, revoked, epoch) {
        FeedResults(model, state, display, search, grid)
    }
}

@Composable
internal fun GalleryListContent(
    target: Destination,
    results: GalleryResults,
    controls: DisplayControls,
    chrome: GalleryChrome,
    actions: PostListActions,
    search: AppRoute.Search? = null,
    restoring: Boolean = false,
) {
    val session = actions.library.siteSession
    val account by session.account.collectAsStateWithLifecycle()
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    cachedFilterNotice(prefs, session.preferences::refresh)?.invoke(Modifier)
    results.Filters()
    if (!prefs.filterReady) {
        ReaderPreferenceGate(prefs, session.preferences::refresh, login = actions.navigator::openLogin) {}
        return
    }
    val focus = chrome.takeIf {
        if (search != null) actions.navigator.current == search
        else target == Destination.Browse && actions.navigator.current == AppRoute.Browse
    }
    results.Content(
        display = controls.display,
        saved = actions.library.savedPostIds(),
        pendingFavorites = account.pendingFavoriteIds,
        showStats = prefs.fullPreferences?.showStats == true,
        open = { actions.openGrid(target, search, results, it) },
        bookmark = actions.library::toggleBookmark,
        chooseFolder = actions.picker::open,
        login = if (account.signedIn) null else actions.navigator::openLogin,
        reserveBottomBar = chrome.reserveBottomBar,
        bottomBarHeight = chrome.bottomBarHeight,
        showBottomBar = chrome.showBottomBar,
        restoringSearch = restoring,
        focus = focus,
    )
}

@Composable
internal fun BrowseRoute(
    model: FeedViewModel,
    grid: PostGridScrollStates,
    settings: SettingsRepository,
    chrome: GalleryChrome,
    actions: PostListActions,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val target = Destination.Browse
    val controls = settings.displayControls(target)
    val results = rememberFeedResults(model, state, controls.display, grid, search = false)
    chrome.TrackScroll(actions.navigator.current == AppRoute.Browse, grid, controls.display)
    GalleryPageScaffold(target, chrome, controls, hint = target.hint(state.sort, PopularScale.DAY), refresh = results.refresh) {
        GalleryListContent(target, results, controls, chrome, actions)
    }
}

@Composable
internal fun PopularRoute(
    model: PopularViewModel,
    grid: PostGridScrollStates,
    settings: SettingsRepository,
    chrome: GalleryChrome,
    actions: PostListActions,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val target = Destination.Popular
    val controls = settings.displayControls(target)
    val session = model.siteSession
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val results = remember(model, state, grid, prefs, safeOnly, revoked) { PopularResults(model, state, grid) }
    chrome.TrackScroll(actions.navigator.current == AppRoute.Popular, grid, controls.display)
    GalleryPageScaffold(
        target, chrome, controls, hint = target.hint(SortMode.NEWEST, state.period.scale),
        today = { model.load(PopularPeriod(scale = state.period.scale)) }, refresh = results.refresh,
    ) {
        GalleryListContent(target, results, controls, chrome, actions)
    }
}

@Composable
internal fun FavoritesRoute(
    model: FavoritesViewModel,
    grid: PostGridScrollStates,
    settings: SettingsRepository,
    chrome: GalleryChrome,
    actions: PostListActions,
    signedOut: @Composable () -> Unit,
) {
    val session = model.siteSession
    val account by session.account.collectAsStateWithLifecycle()
    val controls = settings.displayControls(Destination.Favorites)
    if (!account.signedIn) {
        GalleryPageScaffold(Destination.Favorites, chrome, controls) { signedOut() }
        return
    }
    val state by model.state.collectAsStateWithLifecycle()
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val results = remember(model, state, controls.display, grid, prefs, safeOnly, revoked) {
        FavoriteResults(model, state, controls.display, grid)
    }
    chrome.TrackScroll(actions.navigator.current == AppRoute.Favorites, grid, controls.display)
    GalleryPageScaffold(Destination.Favorites, chrome, controls, refresh = results.refresh) {
        GalleryListContent(Destination.Favorites, results, controls, chrome, actions)
    }
}
