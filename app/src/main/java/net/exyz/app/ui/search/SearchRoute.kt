package net.exyz.app.ui.search

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryPage
import net.exyz.app.state.FeedViewModel
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.ui.displayControls
import net.exyz.app.ui.gallery.GalleryListContent
import net.exyz.app.ui.gallery.PostListActions
import net.exyz.app.ui.gallery.rememberFeedResults
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination

// A covered Search can leave composition while its NavEntry and feed remain alive.
internal class ActiveSearch : ViewModel() {
    val entryId = MutableStateFlow<String?>(null)

    fun track(id: String, feed: FeedViewModel) {
        feed.viewModelScope.launch { entryId.collect { feed.setActive(it == id) } }
    }
}

@Composable
internal fun SearchRoute(
    route: AppRoute.Search,
    settings: SettingsRepository,
    activeSearch: ActiveSearch,
    chrome: GalleryChrome,
    actions: PostListActions,
) {
    val session = actions.library.siteSession
    val navigator = actions.navigator
    val viewport = rememberSaveable(saver = SearchViewport.Saver) { SearchViewport() }
    val model = viewModel {
        FeedViewModel(
            session, settings, page = GalleryPage.SEARCH,
            initialActive = navigator.isSearchEntryActive(route.entryId),
        ).also { vm ->
            viewport.start(vm, route)
            activeSearch.track(route.entryId, vm)
        }
    }
    val state by model.state.collectAsStateWithLifecycle()
    val preferences by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val controls = settings.displayControls(Destination.Search)
    val results = rememberFeedResults(model, state, controls.display, viewport.grid, search = true)
    var paneVisible by rememberSaveable { mutableStateOf(route.isBlank) }
    SideEffect { viewport.present(controls.display, state.page, results.posts, state.refreshed) }
    val active = navigator.current == route
    chrome.TrackScroll(active, viewport.grid, controls.display)
    if (active) {
        LaunchedEffect(viewport, controls.display.layoutMode) {
            snapshotFlow { viewport.grid.position(controls.display.layoutMode) }.collect { viewport.record() }
        }
    }
    DisposableEffect(model) { onDispose { model.dismissSuggestions() } }
    SearchScreen(
        model = model,
        searchState = state,
        adaptiveLayout = chrome.layout,
        safeOnly = preferences.effectiveSafe(safeOnly),
        openMenu = chrome.openMenu,
        showMenu = !chrome.layout.useNavigationRail,
        display = controls.display,
        useGlobal = controls.useGlobal,
        updateDisplay = controls::update,
        updateUseGlobal = controls::setUseGlobal,
        onSearchSubmit = { terms, filters -> viewport.submit(model, navigator, terms, filters) },
        sidePaneVisible = paneVisible,
        onSidePaneVisibleChange = { paneVisible = it },
        gesturesEnabled = chrome.drawer.isClosed && chrome.drawer.targetValue == DrawerValue.Closed,
        snackbarHost = { SnackbarHost(chrome.snacks) },
        results = {
            GalleryListContent(Destination.Search, results, controls, chrome, actions, route, viewport.restoredPage != null)
        },
        onSavedDrawerOpen = chrome.savedDrawerChanged,
    )
}
