package net.exyz.app.ui.subscriptions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.data.SettingsRepository
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.state.visibleList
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
internal fun SubscriptionsRoute(
    model: SubscriptionsViewModel,
    ui: SubscriptionUiState,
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
    val controls = settingsStore.displayControls(Destination.Subscriptions)
    val selected = actions.navigator.current == AppRoute.Subscriptions
    val feed by model.state.collectAsStateWithLifecycle()
    val subscriptions by model.subscriptions.collectAsStateWithLifecycle()
    val observed by model.observedPosts.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val epoch by session.sessionEpoch.collectAsStateWithLifecycle()
    val unread = remember(subscriptions, observed, prefs, safeOnly, revoked, epoch) { model.unreadState() }
    chrome.TrackScroll(selected, grid, controls.display)
    GalleryPageScaffold(
        Destination.Subscriptions, chrome, controls,
        refresh = { model.refresh(keepContent = true) },
        manageSubscriptions = ui::openManagement,
        markSubscriptionsRead = if (unread.totalNewPosts > 0) model::markAllRead else null,
    ) {
        cachedFilterNotice(prefs, session.preferences::refresh)?.invoke(Modifier)
        ReaderPreferenceGate(prefs, session.preferences::refresh, login = actions.navigator::openLogin) {
            val posts = remember(feed.posts, prefs, safeOnly, revoked) { session.visibleList(feed.posts) }
            if (selected) SideEffect { model.presented(feed.selectedArtist, posts) }
            SubscriptionsScreen(
                subscriptions = subscriptions.map { it.artistTag },
                state = feed,
                posts = posts,
                rawPosts = feed.posts,
                saved = libraryVm.savedPostIds(),
                states = grid,
                display = controls.display,
                showStats = prefs.fullPreferences?.showStats == true,
                pendingFavorites = account.pendingFavoriteIds,
                onSelectArtist = model::selectArtist,
                onRefresh = { model.refresh(keepContent = true) },
                onLoadMore = { model.loadMore() },
                onRetry = model::retry,
                onOpen = { post -> actions.open(Destination.Subscriptions) { lists.subscriptionOpening(post) } },
                onBookmark = libraryVm::toggleBookmark,
                chooseBookmarkFolder = actions.picker::open,
                onFavorite = actions::favorite,
                toolbarBottomPadding = if (chrome.showBottomBar) chrome.bottomBarHeight + 16.dp else 24.dp,
                reserveBottomBar = chrome.reserveBottomBar,
                bottomBarHeight = chrome.bottomBarHeight,
                onManageSubscriptions = ui::openManagement,
                unread = unread,
            )
        }
    }
}
