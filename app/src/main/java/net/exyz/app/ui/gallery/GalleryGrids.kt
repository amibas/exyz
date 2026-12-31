package net.exyz.app.ui.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.SubscriptionsViewModel

// These positions belong to the Site even when the grid's destination is absent from the stack.
internal class GalleryGrids(
    val browse: PostGridScrollStates,
    val popular: PostGridScrollStates,
    val favorites: PostGridScrollStates,
    val bookmarks: PostGridScrollStates,
    val subscriptions: PostGridScrollStates,
    val history: PostGridScrollStates,
)

@Composable
internal fun rememberGalleryGrids(): GalleryGrids {
    val browse = rememberPostGridScrollStates()
    val popular = rememberPostGridScrollStates()
    val favorites = rememberPostGridScrollStates()
    val bookmarks = rememberPostGridScrollStates()
    val subscriptions = rememberPostGridScrollStates()
    val history = rememberPostGridScrollStates()
    return remember(browse, popular, favorites, bookmarks, subscriptions, history) {
        GalleryGrids(browse, popular, favorites, bookmarks, subscriptions, history)
    }
}

@Composable
internal fun GalleryGrids.FollowSitePages(
    displays: GalleryDisplayState,
    browseVm: FeedViewModel,
    popularVm: PopularViewModel,
    favoritesVm: FavoritesViewModel,
    subscriptionsVm: SubscriptionsViewModel,
    onSelectedArtist: (String?) -> Unit,
) {
    val feed by browseVm.state.collectAsStateWithLifecycle()
    val board by popularVm.state.collectAsStateWithLifecycle()
    val favoritesState by favoritesVm.state.collectAsStateWithLifecycle()
    val subscriptionFeed by subscriptionsVm.state.collectAsStateWithLifecycle()
    val display = displays.forPage(GalleryPage.SUBSCRIPTIONS)
    LaunchedEffect(board.period) { popular.reset() }
    browse.FollowPage(feed.page, displays.forPage(GalleryPage.BROWSE), feed.refreshed)
    LaunchedEffect(favoritesState.loading, favoritesState.page) {
        val favoritesDisplay = displays.forPage(GalleryPage.FAVORITES)
        if (favoritesState.loading) favorites.reset()
        else if (favoritesDisplay.paginated && favoritesState.page > 0) {
            favorites.animateScrollToTop(favoritesDisplay.layoutMode)
        }
    }
    LaunchedEffect(subscriptionFeed.selectedArtist) { onSelectedArtist(subscriptionFeed.selectedArtist) }
    LaunchedEffect(subscriptionFeed.selectedArtist, subscriptionFeed.loading) {
        if (subscriptionFeed.loading) subscriptions.reset()
        else if (subscriptionFeed.page > 0) subscriptions.animateScrollToTop(display.layoutMode)
    }
}
