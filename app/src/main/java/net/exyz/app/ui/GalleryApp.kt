package net.exyz.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.entryProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PoolsViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.PostBrowsingSequences
import net.exyz.app.state.PostVisitJournal
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.StartupUpdateNotice
import net.exyz.app.ui.account.AccountRoute
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.downloads.DownloadsRoute
import net.exyz.app.ui.gallery.BookmarkPickerOverlay
import net.exyz.app.ui.gallery.BookmarksRoute
import net.exyz.app.ui.gallery.BrowseRoute
import net.exyz.app.ui.gallery.FavoritesRoute
import net.exyz.app.ui.gallery.FollowSitePages
import net.exyz.app.ui.gallery.PopularRoute
import net.exyz.app.ui.gallery.PostListActions
import net.exyz.app.ui.gallery.PostLists
import net.exyz.app.ui.gallery.rememberBookmarkPickerState
import net.exyz.app.ui.gallery.rememberBookmarkPostsState
import net.exyz.app.ui.gallery.rememberGalleryGrids
import net.exyz.app.ui.gallery.rememberQuickReadState
import net.exyz.app.ui.history.HistoryRoute
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.pools.PoolBrowserRoute
import net.exyz.app.ui.pools.PoolDetailRoute
import net.exyz.app.ui.pools.PoolReaderRoute
import net.exyz.app.ui.pools.rememberSitePoolDownloadAction
import net.exyz.app.ui.post.PostDetailRoute
import net.exyz.app.ui.post.UserProfileRoute
import net.exyz.app.ui.search.ActiveSearch
import net.exyz.app.ui.search.SearchRoute
import net.exyz.app.ui.subscriptions.SubscriptionManagement
import net.exyz.app.ui.subscriptions.SubscriptionsRoute
import net.exyz.app.ui.subscriptions.rememberSubscriptionUiState

@Composable
internal fun GalleryApp(
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    updates: AppUpdateViewModel,
    backupActions: @Composable () -> Unit,
    backStack: NavBackStack<AppRoute> = rememberSaveable(session.site.id, saver = AppRouteBackStackSaver) {
        NavBackStack(AppRoute.Browse)
    },
    visits: PostVisitJournal = viewModel(),
    selectSite: (Site) -> Unit,
) {
    val site = session.site
    val siteSession = session.session
    val navigator = remember(backStack, visits) { AppNavigator(backStack, visits) }
    val decorators = rememberGalleryEntryDecorators()
    val currentRoute = navigator.current
    val readingDestination = navigator.activeReadingDestination()
    val activeSearch = viewModel { ActiveSearch() }
    SideEffect {
        visits.retain(currentRoute as? AppRoute.PostDetail)
        activeSearch.entryId.value = navigator.activeSearchEntryId()
    }

    // Acquire reusable lists above NavDisplay. Search and detail models belong to their entries.
    val browse = viewModel(key = "browse:${site.id}") {
        FeedViewModel(siteSession, settingsStore, page = GalleryPage.BROWSE,
            initialActive = readingDestination == Destination.Browse)
    }
    val popular = viewModel(key = "popular:${site.id}") {
        PopularViewModel(siteSession, initialActive = readingDestination == Destination.Popular)
    }
    val favorites = viewModel(key = "favorites:${site.id}") {
        FavoritesViewModel(siteSession, settingsStore, initialActive = readingDestination == Destination.Favorites)
    }
    var restoredArtist by rememberSaveable(site.id) { mutableStateOf<String?>(null) }
    val subscriptions = viewModel(key = "subscriptions:${site.id}") {
        SubscriptionsViewModel(
            siteSession, settingsStore, session.libraries.artistSubscriptions,
            initialActive = readingDestination == Destination.Subscriptions,
            initialSelectedArtist = restoredArtist,
        )
    }
    val library = viewModel(key = "library:${site.id}") { LibraryViewModel(siteSession, session.libraries, settingsStore) }
    val pools = viewModel(key = "pools:${site.id}") { PoolsViewModel(siteSession) }
    val sequences = viewModel { PostBrowsingSequences(siteSession) }
    val lists = remember(siteSession) { PostLists(browse, popular, favorites, subscriptions, library, sequences) }
    val epoch by siteSession.sessionEpoch.collectAsStateWithLifecycle()
    val picker = rememberBookmarkPickerState(library, epoch)
    val bookmarkState = rememberBookmarkPostsState(site)
    val actions = remember(navigator, picker, epoch) { PostListActions(library, picker, navigator, sequences, epoch) }
    var loginReturnId by rememberSaveable(site.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(backStack.toList(), epoch) { sequences.retain(backStack) }
    AccountChanges(siteSession, epoch, navigator, picker, bookmarkState) { loginReturnId = it }

    var downloadFilter by rememberSaveable(epoch) { mutableStateOf(DownloadFilter()) }
    val prefs by siteSession.preferences.state.collectAsStateWithLifecycle()
    if (prefs.storageBlocked) {
        Surface(Modifier.fillMaxSize()) { ReaderPreferenceGate(prefs, siteSession::recheckSession) {} }
        return
    }
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val displays = remember(settings.galleryDisplay, settings.galleryPageDisplays) {
        GalleryDisplayState(settings.galleryDisplay, settings.galleryPageDisplays)
    }
    val scope = rememberCoroutineScope()
    val snacks = remember { SnackbarHostState() }
    val grids = rememberGalleryGrids()
    val profiles = rememberProfileLists(siteSession, backStack)
    var showPools by rememberSaveable(site.id) { mutableStateOf(false) }
    val quickRead = rememberQuickReadState(siteSession, epoch)
    val subscriptionUi = rememberSubscriptionUiState(subscriptions, epoch)
    val poolDownloads = rememberSitePoolDownloadAction(session, downloads, epoch)
    var downloadsReady by remember(downloads) { mutableStateOf(false) }
    LaunchedEffect(downloads) {
        withContext(Dispatchers.IO) { downloads.initialize() }
        downloadsReady = true
    }
    LaunchedEffect(site, epoch) { subscriptions.clearArtistSuggestions() }
    ActivateFeeds(navigator, browse, popular, favorites, subscriptions)
    grids.FollowSitePages(displays, browse, popular, favorites, subscriptions) { restoredArtist = it }
    GalleryNotices(navigator, library, subscriptions, snacks)

    fun leaveArtist() {
        subscriptions.onLeave()
        restoredArtist = null
    }

    @Composable
    fun account(signIn: Boolean, section: SettingsSection? = null, page: GalleryPage? = null) {
        AccountRoute(session, settingsStore, downloads, updates, library, favorites, navigator,
            scope, signIn, section, page, backupActions)
    }

    @Composable
    fun accountPage(
        chrome: GalleryChrome,
        target: Destination = Destination.Account,
        section: SettingsSection? = null,
        page: GalleryPage? = null,
    ) {
        GalleryPageScaffold(
            target, chrome, settingsStore.displayControls(target),
            section = section, settingsPage = page, closeSection = { navigator.pop() },
        ) {
            account(target == Destination.Login, section, page)
        }
    }

    NavigationFrame(
        siteSession, navigator, backStack, decorators, library, downloads, settings, snacks, selectSite,
        onNavigate = { target ->
            quickRead.request = null
            subscriptionUi.dismissManagement()
            if (AppRoute.Subscriptions in backStack &&
                (target != Destination.Subscriptions || navigator.current != AppRoute.Subscriptions)) leaveArtist()
            navigator.openDestination(target)
        },
        onBack = {
            if (navigator.current == AppRoute.Subscriptions && navigator.canPop) leaveArtist()
            navigator.pop()
        },
    ) { chrome ->
        entryProvider {
            entry<AppRoute.Browse>(metadata = destinationMetadata(Destination.Browse)) {
                BrowseRoute(browse, grids.browse, settingsStore, chrome, actions)
            }
            entry<AppRoute.Search>(clazzContentKey = { it.entryId }, metadata = destinationMetadata(Destination.Search)) {
                SearchRoute(it, settingsStore, activeSearch, chrome, actions)
            }
            entry<AppRoute.Popular>(metadata = destinationMetadata(Destination.Popular)) {
                PopularRoute(popular, grids.popular, settingsStore, chrome, actions)
            }
            entry<AppRoute.Favorites>(metadata = destinationMetadata(Destination.Favorites)) {
                FavoritesRoute(favorites, grids.favorites, settingsStore, chrome, actions) { account(signIn = true) }
            }
            entry<AppRoute.Subscriptions>(metadata = destinationMetadata(Destination.Subscriptions)) {
                SubscriptionsRoute(subscriptions, subscriptionUi, settingsStore, grids.subscriptions, chrome, actions, lists)
            }
            entry<AppRoute.Bookmarks>(metadata = destinationMetadata(Destination.Bookmarks)) {
                key(epoch) {
                    BookmarksRoute(session, settingsStore, downloads, downloadsReady, bookmarkState, quickRead, showPools,
                        { showPools = it }, grids.bookmarks, chrome, actions, lists)
                }
            }
            entry<AppRoute.History>(metadata = destinationMetadata(Destination.History)) {
                HistoryRoute(favorites, settingsStore, grids.history, chrome, actions, lists)
            }
            entry<AppRoute.Pools>(metadata = destinationMetadata(Destination.Pools)) {
                GalleryPageScaffold(Destination.Pools, chrome, settingsStore.displayControls(Destination.Pools)) {
                    cachedFilterNotice(prefs, siteSession.preferences::refresh)?.invoke(Modifier)
                    PoolBrowserRoute(pools, library, session, navigator)
                }
            }
            entry<AppRoute.Downloads>(metadata = destinationMetadata(Destination.Downloads)) {
                key(site, epoch) {
                    val pageSnacks = if (!prefs.filterReady) remember { SnackbarHostState() } else snacks
                    GalleryPageScaffold(
                        Destination.Downloads, chrome, settingsStore.displayControls(Destination.Downloads),
                        refresh = if (prefs.filterReady) ({ scope.launch(Dispatchers.IO) { downloads.sync() } }) else null,
                        snacks = pageSnacks,
                    ) {
                        cachedFilterNotice(prefs, siteSession.preferences::refresh)?.invoke(Modifier)
                        DownloadsRoute(session, settingsStore, downloads, library, navigator, pageSnacks, downloadFilter) {
                            downloadFilter = it
                        }
                    }
                }
            }
            entry<AppRoute.Account>(metadata = destinationMetadata(Destination.Account)) {
                accountPage(chrome)
            }
            entry<AppRoute.Login>(metadata = destinationMetadata(Destination.Login)) {
                accountPage(chrome, Destination.Login)
            }
            entry<AppRoute.Settings> { route -> accountPage(chrome, section = route.section) }
            entry<AppRoute.GalleryDisplaySettings> { route ->
                accountPage(chrome, section = SettingsSection.Gallery, page = route.page)
            }
            entry<AppRoute.About> { AboutScreen(updates) { navigator.pop() } }
            entry<AppRoute.UserProfile> { route ->
                UserProfileRoute(route, session, settingsStore, library, navigator, picker, profiles)
            }
            entry<AppRoute.PostDetail>(clazzContentKey = { "post:${it.entryId}:${it.postId}" }) { route ->
                PostDetailRoute(
                    route, session, settingsStore, downloads, library, subscriptions, navigator, visits, lists, sequences,
                    route.profileEntryId?.let { profiles[it to route.profileTab] }, picker, snacks,
                    wideLayout = chrome.layout.useArtworkTwoPaneLayout,
                    loginReturn = route.entryId == loginReturnId,
                    finishLoginReturn = { loginReturnId = null },
                )
            }
            entry<AppRoute.PoolDetail> { route ->
                PoolDetailRoute(route, session, settingsStore, downloads, downloadsReady, library, navigator, picker, poolDownloads)
            }
            entry<AppRoute.PoolReader> { route ->
                PoolReaderRoute(route, session, settingsStore, downloads, downloadsReady, library, navigator)
            }
        }
    }
    BookmarkPickerOverlay(picker, library)
    SubscriptionManagement(subscriptions, subscriptionUi)
    StartupUpdateNotice(updates, currentRoute == AppRoute.About, snacks, scope)
}
