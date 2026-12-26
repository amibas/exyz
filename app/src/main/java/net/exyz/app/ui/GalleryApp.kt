package net.exyz.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.SubscriptionUnreadState
import net.exyz.app.model.computeSubscriptionUnread
import net.exyz.app.model.filterByBookmarkFolder
import net.exyz.app.model.poolCoverFilterKey
import net.exyz.app.model.toPoolSummary
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.state.PoolDetailController
import net.exyz.app.state.SortMode
import net.exyz.app.state.adjacentPosts
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.ui.downloads.DownloadNoteActions
import net.exyz.app.ui.downloads.DownloadsScreen
import net.exyz.app.ui.gallery.BookmarkFolderPicker
import net.exyz.app.ui.gallery.BookmarkPostsContent
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PopularCalendar
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.galleryPage
import net.exyz.app.ui.gallery.rememberBookmarkPostsState
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.gallery.titleRes
import net.exyz.app.ui.history.HistoryScreen
import net.exyz.app.ui.history.visibleHistoryPosts
import net.exyz.app.ui.media.LocalMediaCacheScope
import net.exyz.app.ui.media.MediaCacheScope
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.BackdropBlurBox
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.ImmersiveUiState
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.LocalImmersiveUiState
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.navigation.appBottomBarHeight
import net.exyz.app.ui.navigation.backdropBlurSupported
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.navigation.isTopLevel
import net.exyz.app.ui.navigation.mainDestinations
import net.exyz.app.ui.navigation.visiblePostId
import net.exyz.app.ui.pools.BookmarksSwitcher
import net.exyz.app.ui.pools.PoolBookmarksScreen
import net.exyz.app.ui.pools.PoolBrowserScreen
import net.exyz.app.ui.pools.PoolDetailScreen
import net.exyz.app.ui.pools.PoolQuickReadEffect
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.rememberBookmarkedPoolDetail
import net.exyz.app.ui.pools.rememberOfflinePoolPages
import net.exyz.app.ui.pools.resolveQuickRead
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.PostDetailScreen
import net.exyz.app.ui.post.rememberPoolDownloadAction
import net.exyz.app.ui.search.DownloadSearch
import net.exyz.app.ui.search.FavoriteSearch
import net.exyz.app.ui.search.SearchScreen
import net.exyz.app.ui.subscriptions.ManageSubscriptionsSheet
import net.exyz.app.ui.subscriptions.SubscriptionsScreen
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape

private const val DestinationMetadataKey = "exyz.destination"
private const val MaxCachedSearchStates = 16

private fun destinationMetadata(destination: Destination): Map<String, Any> =
    mapOf(DestinationMetadataKey to destination)

private val NavJson = Json { encodeDefaults = true }

private val AppRouteBackStackSaver: Saver<NavBackStack<AppRoute>, List<String>> = Saver(
    save = { stack ->
        stack.map { route -> NavJson.encodeToString(AppRoute.serializer(), route) }
    },
    restore = { encoded ->
        val decoded = encoded.mapNotNull { raw ->
            runCatching { NavJson.decodeFromString(AppRoute.serializer(), raw) }.getOrNull()
        }
        NavBackStack<AppRoute>().apply {
            addAll(decoded.ifEmpty { listOf(AppRoute.Browse) })
        }
    },
)

@Composable
internal fun GalleryApp(
    model: GalleryViewModel,
    updates: AppUpdateViewModel,
    backupActions: @Composable () -> Unit,
    selectSite: (Site) -> Unit,
) {
    val site = model.site
    val backStack = rememberSaveable(site.id, saver = AppRouteBackStackSaver) {
        NavBackStack(AppRoute.Browse)
    }
    val navigator = remember(backStack) { AppNavigator(backStack) }
    val currentRoute = navigator.current
    val activeDestination = navigator.activeDestination()
    val siteViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "GalleryApp requires a per-Site ViewModelStoreOwner"
    }
    val entryDecorators = listOf(
        rememberSaveableStateHolderNavEntryDecorator<AppRoute>(),
        rememberViewModelStoreNavEntryDecorator<AppRoute>(siteViewModelStoreOwner),
    )

    val startupNotice by updates.startupNotice.collectAsStateWithLifecycle()
    val feed by model.discovery.state.collectAsStateWithLifecycle()
    val matches by model.searchResults.state.collectAsStateWithLifecycle()
    val safeOnly by model.safeOnly.collectAsStateWithLifecycle()
    val tagDisplay by model.tagDisplay.collectAsStateWithLifecycle()
    val mediaPreferences by model.mediaPreferences.collectAsStateWithLifecycle()
    val cornerRadiusScale by model.cornerRadiusScale.collectAsStateWithLifecycle()
    val board by model.popular.state.collectAsStateWithLifecycle()
    val displays by model.galleryDisplays.collectAsStateWithLifecycle()
    val saved by model.bookmarks.collectAsStateWithLifecycle()
    val bookmarkFolders by model.bookmarkFolders.collectAsStateWithLifecycle()
    val bookmarkAssignments by model.bookmarkFolderByPostId.collectAsStateWithLifecycle()
    val bookmarkPostsState = rememberBookmarkPostsState(site)
    var bookmarkPickerPost by remember(site) { mutableStateOf<Post?>(null) }
    val browsingHistory by model.browsingHistory.collectAsStateWithLifecycle()
    val historyFavoriteChanges by model.historyFavoriteChanges.collectAsStateWithLifecycle()
    val progressItems by model.readingProgress.collectAsStateWithLifecycle()
    val readingProgress = remember(progressItems) { progressItems.associateBy { it.poolId } }
    val poolBookmarks by model.poolBookmarks.collectAsStateWithLifecycle()
    val bookmarkedPoolIds by model.bookmarkedPoolIds.collectAsStateWithLifecycle()
    val subscribedArtists by model.subscribedArtistTags.collectAsStateWithLifecycle()
    val subscriptions by model.subscriptions.collectAsStateWithLifecycle()
    val subscriptionFeed by model.subscriptionsFeed.state.collectAsStateWithLifecycle()
    val observedSubscriptionPosts by model.observedSubscriptionPosts.collectAsStateWithLifecycle()
    val sessionSeenSubscriptionPosts by model.sessionSeenSubscriptionPosts.collectAsStateWithLifecycle()
    val artistSuggestions by model.artistSuggestions.collectAsStateWithLifecycle()
    val artistSuggestionsLoading by model.artistSuggestionsLoading.collectAsStateWithLifecycle()
    val account by model.account.collectAsStateWithLifecycle()
    val downloadRecords by model.downloads.records.collectAsStateWithLifecycle()
    var downloadFilter by rememberSaveable(account.username) { mutableStateOf(DownloadFilter()) }
    val favoriteFilter by model.favoriteFilter.collectAsStateWithLifecycle()
    val prefState by model.preferences.state.collectAsStateWithLifecycle()
    val prefs = prefState.value
    val rules = remember(prefs.blocked) { Blacklist(prefs.blocked) }
    val waiting = !prefState.ready
    val safe = safeOnly || prefs.safe || waiting
    val knownFavorites = remember(account.favorites) { account.favorites.mapTo(HashSet()) { it.id } }
    val historyPosts = remember(browsingHistory, safe, rules, waiting, knownFavorites, historyFavoriteChanges) {
        if (waiting) emptyList() else visibleHistoryPosts(browsingHistory, safe, rules).map { post ->
            if (historyFavoriteChanges[post.id] ?: (post.id in knownFavorites)) post.copy(favorited = true) else post
        }
    }
    val coverFilterKey = remember(safe, rules, waiting) { if (waiting) null else poolCoverFilterKey(safe, rules) }
    val subscriptionUnread = remember(subscriptions, observedSubscriptionPosts, sessionSeenSubscriptionPosts, safe, rules, prefState.ready) {
        if (!prefState.ready) {
            SubscriptionUnreadState()
        } else {
            val visibleObserved = observedSubscriptionPosts.values.filter { (!safe || it.rating == "s") && !rules.hides(it) }
            computeSubscriptionUnread(subscriptions, visibleObserved, sessionSeenSubscriptionPosts)
        }
    }
    val browseDisplay = displays.forPage(GalleryPage.BROWSE)
    val searchDisplay = displays.forPage(GalleryPage.SEARCH)
    val favoritesDisplay = displays.forPage(GalleryPage.FAVORITES)
    val subscriptionsDisplay = displays.forPage(GalleryPage.SUBSCRIPTIONS)
    var bookmarksPools by rememberSaveable(site.id) { mutableStateOf(false) }
    var quickReadBookmark by remember(site, account.username) { mutableStateOf<PoolBookmark?>(null) }
    val activePage = activeDestination.galleryPage
    val activeDisplay = activePage?.let(displays::forPage) ?: displays.global
    var searchSidePaneVisible by rememberSaveable { mutableStateOf(true) }
    val searchStateCache = remember(site.id, account.username, safe) {
        object : LinkedHashMap<String, GalleryUiState>(MaxCachedSearchStates, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GalleryUiState>?) =
                size > MaxCachedSearchStates
        }
    }
    fun cacheSearchState(state: GalleryUiState) {
        val key = normalizeSearchQuery(state.query)
        searchStateCache[key] = state
    }

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snacks = remember { SnackbarHostState() }
    val windowSize = LocalWindowInfo.current.containerDpSize
    val adaptiveLayout = remember(windowSize) { AdaptiveLayout(windowSize) }
    val useRail = adaptiveLayout.useNavigationRail

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { model.downloads.initialize() }
    }
    if (site.capabilities.avatars) {
        LaunchedEffect(site, drawer.isOpen, account.username, safe, waiting) {
            if (drawer.isOpen && account.signedIn && !waiting) model.loadDrawerAvatar()
        }
    }

    var manageSubscriptions by rememberSaveable(site.id, account.username) { mutableStateOf(false) }
    LaunchedEffect(site.id, account.username) {
        model.clearArtistSuggestions()
    }
    var historyDetailOrder by remember(site.id, account.username) { mutableStateOf<List<Long>?>(null) }
    var loadingDetails by remember { mutableStateOf(false) }
    val poolDetailController = remember(scope, site, account.username) {
        PoolDetailController(scope, loadBatch = { query -> model.poolPosts(query) })
    }
    DisposableEffect(poolDetailController) { onDispose { poolDetailController.close() } }
    LaunchedEffect(currentRoute, site) {
        if (currentRoute !is AppRoute.PoolDetail) poolDetailController.close()
    }
    val poolConnectionsCache = remember(scope, site, safe, account.username) { ArtworkConnectionsCache(scope) }
    val poolDownloadAction = rememberPoolDownloadAction(
        loadPool = model::artworkPool,
        loadRelated = model::poolPosts,
        safe = safe,
        rules = rules,
    )

    val feedGrid = rememberPostGridScrollStates()
    val searchGrid = rememberPostGridScrollStates()
    val popularGrid = rememberPostGridScrollStates()
    val bookmarksGrid = rememberPostGridScrollStates()
    val historyGrid = rememberPostGridScrollStates()
    val favoritesGrid = rememberPostGridScrollStates()
    val subscriptionsGrid = rememberPostGridScrollStates()

    var previousDestination by remember(site.id) { mutableStateOf(activeDestination) }
    LaunchedEffect(activeDestination) {
        if (previousDestination == Destination.Search && activeDestination != Destination.Search) {
            model.dismissSuggestions()
        }
        if (previousDestination == Destination.Subscriptions && activeDestination != Destination.Subscriptions) {
            model.onLeaveSubscriptions()
        }
        if (activeDestination == Destination.Subscriptions) {
            model.ensureSubscriptionsLoaded()
        }
        previousDestination = activeDestination
    }

    val popular = activeDestination == Destination.Popular
    val remote = activeDestination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, prefState.ready) {
        if (popular && board.needsLoad && prefState.ready) model.loadPopular(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.reset() }

    val activeSearchRoute = currentRoute as? AppRoute.Search
    LaunchedEffect(activeSearchRoute, site.id, account.username, safe) {
        val route = activeSearchRoute ?: return@LaunchedEffect
        val routeQuery = normalizeSearchQuery(route.query)
        val currentQuery = normalizeSearchQuery(matches.query)
        if (routeQuery != currentQuery) {
            if (routeQuery.isEmpty() && matches.filters.isNotEmpty()) return@LaunchedEffect
            val cached = searchStateCache[routeQuery]
            if (cached != null) {
                model.restoreSearch(cached)
            } else if (routeQuery.isNotEmpty()) {
                model.submitSearch(routeQuery)
            }
        }
    }

    var lastAccountUsername by rememberSaveable(site.id) { mutableStateOf<String?>(null) }
    var lastAccountSignedIn by rememberSaveable(site.id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(site.id, account.username, account.signedIn) {
        val prevUser = lastAccountUsername
        val prevSignedIn = lastAccountSignedIn
        lastAccountUsername = account.username
        lastAccountSignedIn = account.signedIn
        if (prevSignedIn == null) return@LaunchedEffect
        val switched = prevSignedIn != account.signedIn || prevUser != account.username
        if (switched) {
            searchStateCache.clear()
            quickReadBookmark = null
            manageSubscriptions = false
            navigator.onAccountChanged(signedIn = account.signedIn, switched = true)
        } else if (account.signedIn && navigator.current == AppRoute.Login) {
            navigator.onSignedIn()
        }
    }

    fun sourceFor(target: Destination) = when (target) {
        Destination.Browse -> feed.posts
        Destination.Search -> matches.posts
        Destination.Popular -> board.posts
        Destination.Bookmarks -> saved
        Destination.History -> historyPosts
        Destination.Favorites -> account.favorites
        Destination.Subscriptions -> subscriptionFeed.posts
        Destination.Pools, Destination.Downloads, Destination.Account, Destination.Login -> emptyList()
    }

    fun visiblePostsFor(target: Destination): List<Post> {
        val raw = sourceFor(target)
        return when {
            target == Destination.History -> raw
            !prefState.ready -> emptyList()
            else -> raw.filter { (!safe || it.rating == "s") && !rules.hides(it) }
        }
    }

    val detailsFailed = stringResource(R.string.download_details_failed)

    fun navigate(target: Destination) {
        if (target == Destination.Search) {
            searchSidePaneVisible = true
        }
        quickReadBookmark = null
        manageSubscriptions = false
        navigator.openDestination(target)
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }

    fun submitSearch(rawQuery: String) {
        val query = normalizeSearchQuery(rawQuery)
        if (matches.hasSearch) cacheSearchState(matches)
        navigator.openSearch(query)
        searchSidePaneVisible = query.isEmpty()
        model.submitSearch(query)
    }

    fun openDetail(pool: PoolSummary, fromBookmark: Boolean = false) {
        quickReadBookmark = null
        model.poolCache.put(pool)
        navigator.openPoolDetail(pool.id, fromBookmark = fromBookmark)
    }

    fun openReader(poolId: Long, startPostId: Long) {
        navigator.openPoolReader(poolId, startPostId)
    }

    fun openDownloadDetails(record: DownloadRecord) {
        if (loadingDetails || record.site != site.id || waiting) return
        val cached = model.postCache.get(record.postId)
            ?.takeIf { it.site == site && (!safe || it.rating == "s") && !rules.hides(it) }
        if (cached != null) {
            navigator.openPost(cached.id, PostDetailSource.DOWNLOADS)
            return
        }
        loadingDetails = true
        scope.launch {
            val details = model.artworkDetails(record.postId)
            loadingDetails = false
            if (details != null) {
                model.postCache.put(details)
                navigator.openPost(details.id, PostDetailSource.DOWNLOADS)
            } else {
                snacks.showSnackbar(detailsFailed)
            }
        }
    }

    PoolQuickReadEffect(
        request = quickReadBookmark,
        enabled = !waiting && currentRoute == AppRoute.Bookmarks && bookmarksPools,
        safe = safe,
        rules = rules,
        resolve = { resolveQuickRead(it, model, poolConnectionsCache, safe, rules) },
        onResolved = { bookmark, startPost ->
            if (startPost != null) openReader(bookmark.poolId, startPost)
            else scope.launch { snacks.showSnackbar(resources.getString(R.string.pool_bookmarks_read_unavailable)) }
        },
        onFinished = { if (quickReadBookmark === it) quickReadBookmark = null },
    )

    val appSettings by model.settingsStore.settings.collectAsStateWithLifecycle()
    val bottomBarHeight = appBottomBarHeight(appSettings.bottomBarShowLabels)
    val bottomBarBlur = appSettings.bottomBarBlur && backdropBlurSupported
    val updateMessage = startupNotice?.let { stringResource(R.string.update_available, it.tag) }
    val downloadLabel = stringResource(R.string.update_download)
    val isAbout = currentRoute == AppRoute.About
    LaunchedEffect(startupNotice, isAbout, updateMessage, downloadLabel) {
        val release = startupNotice ?: return@LaunchedEffect
        if (!isAbout && updateMessage != null) {
            val action = snacks.showSnackbar(
                updateMessage,
                downloadLabel,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (action == SnackbarResult.ActionPerformed) context.openWeb(release.pageUrl)
        }
        updates.dismissStartupNotice()
    }
    val showAccount = currentRoute == AppRoute.Login ||
        currentRoute == AppRoute.Account ||
        currentRoute is AppRoute.Settings ||
        currentRoute is AppRoute.GalleryDisplaySettings ||
        (remote && !account.signedIn)
    LaunchedEffect(account.error, showAccount, remote, currentRoute) {
        if (!showAccount && (!remote || currentRoute is AppRoute.PostDetail)) {
            account.error?.let {
                snacks.showSnackbar(resources.getString(it))
                model.clearAccountError()
            }
        }
    }
    LaunchedEffect(feed.loading, feed.page) {
        if (feed.loading) feedGrid.reset()
        else if (browseDisplay.paginated && feed.page > 0) {
            feedGrid.animateScrollToTop(browseDisplay.layoutMode)
        }
    }
    LaunchedEffect(matches.loading, matches.query, matches.filters, matches.page) {
        if (matches.loading) searchGrid.reset()
        else if (searchDisplay.paginated && matches.page > 0) {
            searchGrid.animateScrollToTop(searchDisplay.layoutMode)
        }
    }
    LaunchedEffect(account.favoritesLoading, account.favoritesPage) {
        if (account.favoritesLoading) favoritesGrid.reset()
        else if (favoritesDisplay.paginated && account.favoritesPage > 0) {
            favoritesGrid.animateScrollToTop(favoritesDisplay.layoutMode)
        }
    }
    LaunchedEffect(subscriptionFeed.selectedArtist, subscriptionFeed.loading) {
        if (subscriptionFeed.loading) subscriptionsGrid.reset()
        else if (subscriptionFeed.page > 0) {
            subscriptionsGrid.animateScrollToTop(subscriptionsDisplay.layoutMode)
        }
    }

    val isTopLevel = currentRoute.isTopLevel
    var searchDrawerOpen by remember { mutableStateOf(false) }
    val openMenu: () -> Unit = { scope.launch { drawer.open() } }
    val barVisible = !useRail && appSettings.showBottomBar && isTopLevel &&
        activeDestination != Destination.Account &&
        activeDestination != Destination.Downloads &&
        activeDestination != Destination.Login &&
        !searchDrawerOpen
    var bottomBarHidden by remember { mutableStateOf(false) }
    val activeGridState = when (activeDestination) {
        Destination.Browse -> feedGrid
        Destination.Search -> searchGrid
        Destination.Popular -> popularGrid
        Destination.Bookmarks -> bookmarksGrid.takeUnless { bookmarksPools }
        Destination.History -> historyGrid
        Destination.Favorites -> favoritesGrid
        Destination.Subscriptions -> subscriptionsGrid
        Destination.Pools, Destination.Downloads, Destination.Account, Destination.Login -> null
    }
    LaunchedEffect(activeGridState, activeDisplay.layoutMode) {
        val grid = activeGridState ?: return@LaunchedEffect
        var (previousIndex, previousOffset) = grid.position(activeDisplay.layoutMode)
        snapshotFlow { grid.position(activeDisplay.layoutMode) }
            .collect { (index, offset) ->
                if (index != previousIndex) {
                    bottomBarHidden = index > previousIndex
                } else if (offset != previousOffset) {
                    bottomBarHidden = offset > previousOffset
                }
                previousIndex = index
                previousOffset = offset
            }
    }
    LaunchedEffect(currentRoute, activeDisplay.layoutMode, activeDisplay.autoHideHeader, bookmarksPools) {
        bottomBarHidden = false
    }
    val showBottomBar = barVisible && !bottomBarHidden

    val shell: @Composable (Destination, SettingsSection?, GalleryPage?) -> Unit = { target, section, settingsPage ->
        val targetDisplay = target.galleryPage?.let(displays::forPage) ?: displays.global
        val targetUseGlobal = target.galleryPage?.let(displays::usesGlobal) ?: true
        val targetUpdateDisplay: (GalleryDisplaySettings) -> Unit = { updated ->
            val page = target.galleryPage
            if (page != null) {
                if (targetUseGlobal) model.setGlobalGalleryDisplay(updated)
                else model.setGalleryPageDisplay(page, updated)
            }
        }
        val targetUpdateUseGlobal: (Boolean) -> Unit = { enabled ->
            val page = target.galleryPage
            if (page != null) model.setGalleryPageUsesGlobal(page, enabled)
        }
        val browse = target == Destination.Browse
        val searchPage = target == Destination.Search
        val popularPage = target == Destination.Popular
        val hideableHeader = (browse || popularPage) && section == null
        val headerHidden = hideableHeader && targetDisplay.autoHideHeader && bottomBarHidden
        val remotePage = target == Destination.Favorites
        val loginPage = target == Destination.Login
        val accountPage = loginPage || target == Destination.Account || (remotePage && !account.signedIn)
        val gallery = if (searchPage) model.searchResults else model.discovery
        val galleryState = if (searchPage) matches else feed
        val hasGallery = browse || searchPage
        val refresh: (() -> Unit)? = when {
            hasGallery -> gallery::refresh
            popularPage -> { { model.loadPopular(board.period) } }
            remotePage && account.signedIn -> model::refreshFavorites
            target == Destination.Subscriptions -> { { model.subscriptionsFeed.refresh(keepContent = true) } }
            target == Destination.Downloads -> { { scope.launch(Dispatchers.IO) { model.downloads.sync() } } }
            else -> null
        }
        val rawPosts = sourceFor(target)
        val visiblePosts = remember(target, rawPosts, historyPosts, safe, rules, prefState.ready) {
            when {
                target == Destination.History -> historyPosts
                !prefState.ready -> emptyList()
                else -> rawPosts.filter { (!safe || it.rating == "s") && !rules.hides(it) }
            }
        }
        val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }
        val preferenceStatus: @Composable () -> Unit = {
            if (prefState.loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            else {
                Text(stringResource(prefState.error ?: R.string.network_error), Modifier.padding(16.dp))
                Button(model.preferences::refresh, Modifier.padding(horizontal = 16.dp), shape = appFullShape()) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
        val barOnPage = !useRail && appSettings.showBottomBar &&
            target != Destination.Account && target != Destination.Downloads && !loginPage
        val pageContent: @Composable () -> Unit = {
            if (target == Destination.Bookmarks) {
                BookmarksSwitcher(pools = bookmarksPools) { selected ->
                    quickReadBookmark = null
                    bookmarksPools = selected
                }
            }
            if (target == Destination.Bookmarks && bookmarksPools) {
                PoolBookmarksScreen(
                    bookmarks = poolBookmarks,
                    progress = readingProgress,
                    coverFilterKey = coverFilterKey,
                    bottomPadding = PaddingValues(bottom = if (showBottomBar) bottomBarHeight + 16.dp else 16.dp),
                    openingPool = quickReadBookmark?.poolId,
                    onOpenPool = { openDetail(it.toPoolSummary(), fromBookmark = true) },
                    onQuickRead = { quickReadBookmark = it },
                )
            } else if (target == Destination.Bookmarks) {
                BookmarkPostsContent(
                    state = bookmarkPostsState,
                    folders = bookmarkFolders,
                    assignments = bookmarkAssignments,
                    posts = visiblePosts,
                    contentFiltered = visiblePosts.isEmpty() && rawPosts.isNotEmpty(),
                    grid = bookmarksGrid,
                    display = targetDisplay,
                    showStats = prefs.showStats,
                    pendingFavorites = account.pendingFavoriteIds,
                    open = {
                        model.postCache.put(it)
                        navigator.openPost(it.id, PostDetailSource.BOOKMARKS)
                    },
                    bookmark = model::toggleBookmark,
                    favorite = { if (account.signedIn) model.toggleFavorite(it) else navigator.openLogin() },
                    chooseFolder = { bookmarkPickerPost = it },
                    createFolder = model::createBookmarkFolder,
                    renameFolder = model::renameBookmarkFolder,
                    deleteFolder = model::deleteBookmarkFolder,
                    moveBookmarks = model::moveBookmarksToFolder,
                    reserveBottomBar = !useRail && appSettings.showBottomBar,
                    bottomBarHeight = bottomBarHeight,
                    interactive = true,
                )
            } else if (target == Destination.Pools) {
                PoolBrowserScreen(
                    model.pools,
                    safe = safe,
                    rules = rules,
                    bookmarkedIds = bookmarkedPoolIds,
                    onToggleBookmark = model::togglePoolBookmark,
                    onOpenPool = { openDetail(it, fromBookmark = false) },
                )
            } else if (target == Destination.Downloads) {
                DownloadSearch(downloadFilter) { downloadFilter = it }
                DownloadsScreen(
                    site = site,
                    filter = downloadFilter,
                    safeOnly = safe || waiting,
                    rules = rules,
                    snackbar = snacks,
                    onOpenDetails = ::openDownloadDetails,
                    onOpenPool = ::openReader,
                    readingProgress = readingProgress,
                    noteActions = DownloadNoteActions(
                        refreshPost = model::refreshOfflineNotes,
                        refreshPool = model::refreshOfflinePoolNotes,
                        loadOfflineNotes = model::storedOfflineNotes,
                    ),
                )
            } else {
                if (browse) DiscoveryFilters(
                    feed.sort,
                    feed.rankingPeriod,
                    selectSort = { sort ->
                        if (sort != feed.sort) {
                            feedGrid.reset()
                            model.discovery.setSort(sort)
                        }
                    },
                    selectPeriod = { period ->
                        if (period != feed.rankingPeriod) {
                            feedGrid.reset()
                            model.discovery.setRankingPeriod(period)
                        }
                    },
                )
                if (popularPage) PopularCalendar(board.period, model::loadPopular)
                if (remotePage && account.signedIn && !waiting) {
                    FavoriteSearch(site, safe, favoriteFilter, model::setFavoriteFilter)
                }
                if (accountPage) {
                    AccountScreen(
                        account,
                        safeOnly,
                        remotePage || loginPage,
                        section,
                        openSection = { next ->
                            if (next == null) navigator.pop() else navigator.openSettings(next)
                        },
                        model::login,
                        model::logout,
                        model::setSafeOnly,
                        tagDisplay,
                        model::setTagDisplay,
                        mediaPreferences,
                        model::setMediaPreferences,
                        appSettings.downloadPreferences,
                        { next ->
                            model.settingsStore.edit { it.copy(downloadPreferences = next) }
                            scope.launch(Dispatchers.IO) { model.downloads.updateSettings(next) }
                        },
                        appSettings.themeMode,
                        model.settingsStore::setThemeMode,
                        appSettings.demoTheme,
                        model.settingsStore::setDemoTheme,
                        appSettings.bottomBarBlur,
                        model.settingsStore::setBottomBarBlur,
                        appSettings.showBottomBar,
                        model.settingsStore::setShowBottomBar,
                        appSettings.bottomBarShowLabels,
                        model.settingsStore::setBottomBarShowLabels,
                        cornerRadiusScale,
                        model::persistCornerRadiusScale,
                        model.preferences,
                        galleryDisplays = displays,
                        galleryPage = settingsPage,
                        openGalleryPage = { next ->
                            if (next == null) navigator.pop() else navigator.openGalleryDisplaySettings(next)
                        },
                        updateGlobalGalleryDisplay = model::setGlobalGalleryDisplay,
                        saveGalleryPageDisplay = model::saveGalleryPageDisplay,
                        checkOnStartup = appSettings.checkUpdatesOnStartup,
                        setCheckOnStartup = updates::setCheckOnStartup,
                        about = { navigator.openAbout() },
                        site = site,
                        recordBrowsingHistory = appSettings.recordBrowsingHistory,
                        setRecordBrowsingHistory = model::setRecordBrowsingHistory,
                        historyPosts = historyPosts,
                        hasHistory = browsingHistory.isNotEmpty(),
                        onRemoveHistory = model::removeBrowsingHistory,
                        onClearBrowsingHistory = model::clearBrowsingHistory,
                        backupActions = backupActions,
                    )
                } else if (target == Destination.History) {
                    HistoryScreen(
                        posts = visiblePosts,
                        hasEntries = browsingHistory.isNotEmpty(),
                        recordingEnabled = appSettings.recordBrowsingHistory,
                        site = site,
                        saved = savedIds,
                        states = historyGrid,
                        display = targetDisplay,
                        showStats = prefs.showStats,
                        pendingFavorites = account.pendingFavoriteIds,
                        onToggleRecording = model::setRecordBrowsingHistory,
                        onRemove = model::removeBrowsingHistory,
                        onClear = model::clearBrowsingHistory,
                        preferenceStatus = preferenceStatus.takeIf { waiting },
                        onOpen = {
                            model.postCache.put(it)
                            historyDetailOrder = visiblePosts.map { post -> post.id }
                            navigator.openPost(it.id, PostDetailSource.HISTORY)
                        },
                        onBookmark = model::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        onFavorite = { if (account.signedIn) model.toggleFavorite(it) else navigator.openLogin() },
                        reserveBottomBar = !useRail && appSettings.showBottomBar,
                        bottomBarHeight = bottomBarHeight,
                    )
                } else if (waiting) {
                    preferenceStatus()
                } else if (target == Destination.Subscriptions) {
                    SubscriptionsScreen(
                        subscriptions = subscriptions.map { it.artistTag },
                        state = subscriptionFeed,
                        posts = visiblePosts,
                        rawPosts = rawPosts,
                        saved = savedIds,
                        states = subscriptionsGrid,
                        display = targetDisplay,
                        showStats = prefs.showStats,
                        pendingFavorites = account.pendingFavoriteIds,
                        onSelectArtist = model::selectSubscriptionArtist,
                        onRefresh = { model.subscriptionsFeed.refresh(keepContent = true) },
                        onLoadMore = model.subscriptionsFeed::loadMore,
                        onRetry = model.subscriptionsFeed::retry,
                        onOpen = {
                            model.markSubscriptionPostOpened(it)
                            model.postCache.put(it)
                            navigator.openPost(it.id, PostDetailSource.SUBSCRIPTIONS)
                        },
                        onBookmark = model::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        onFavorite = { if (account.signedIn) model.toggleFavorite(it) else navigator.openLogin() },
                        toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
                        reserveBottomBar = !useRail && appSettings.showBottomBar,
                        bottomBarHeight = bottomBarHeight,
                        onManageSubscriptions = { manageSubscriptions = true },
                        unread = subscriptionUnread,
                    )
                } else {
                    val grid = when (target) {
                        Destination.Browse -> feedGrid
                        Destination.Search -> searchGrid
                        Destination.Popular -> popularGrid
                        else -> favoritesGrid
                    }
                    PostGrid(
                        posts = visiblePosts,
                        saved = savedIds,
                        states = grid,
                        display = targetDisplay,
                        loading = when {
                            popularPage -> board.needsLoad || board.loading
                            hasGallery -> galleryState.loading
                            remotePage -> account.favoritesLoading
                            else -> false
                        },
                        page = if (hasGallery) galleryState.page else account.favoritesPage,
                        ranked = popularPage || (browse && feed.sort == SortMode.TOP_SCORE),
                        discoverySort = if (browse) feed.sort else null,
                        rankingPeriod = if (browse && feed.sort == SortMode.TOP_SCORE) feed.rankingPeriod else null,
                        hasMore = when {
                            hasGallery -> !galleryState.endReached
                            remotePage -> !account.favoritesEndReached
                            else -> false
                        },
                        error = when {
                            popularPage -> board.error
                            hasGallery -> galleryState.error
                            remotePage -> account.error
                            else -> null
                        },
                        empty = when {
                            popularPage -> R.string.popular_empty
                            searchPage -> R.string.empty_search
                            browse -> R.string.empty_discovery
                            remotePage -> R.string.empty_favorites
                            else -> R.string.empty_bookmarks
                        },
                        more = { if (hasGallery) gallery.loadMore() else model.loadMoreFavorites() },
                        previousPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> gallery::previousPage
                            remotePage -> model::previousFavoritesPage
                            else -> null
                        },
                        goToPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> gallery::goToPage
                            remotePage -> model::goToFavoritesPage
                            else -> null
                        },
                        pageChanging = if (hasGallery) galleryState.loadingMore else remotePage && account.favoritesLoadingMore,
                        refresh = refresh,
                        open = {
                            model.postCache.put(it)
                            navigator.openPost(it.id, PostDetailSource.from(target))
                        },
                        bookmark = model::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        pendingFavorites = account.pendingFavoriteIds,
                        showStats = prefs.showStats,
                        filtered = visiblePosts.isEmpty() && (rawPosts.isNotEmpty() || when {
                            hasGallery -> galleryState.page > 0 && !galleryState.endReached
                            remotePage -> account.favoritesPage > 0 && !account.favoritesEndReached
                            else -> false
                        }),
                        favorite = { if (account.signedIn) model.toggleFavorite(it) else navigator.openLogin() },
                        toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
                        reserveBottomBar = barOnPage,
                        bottomBarHeight = bottomBarHeight,
                    )
                }
            }
        }

        val snackbar: @Composable () -> Unit = { SnackbarHost(snacks) }
        if (searchPage) {
            SearchScreen(
                model = model,
                searchState = matches,
                adaptiveLayout = adaptiveLayout,
                safeOnly = safe,
                openMenu = openMenu,
                showMenu = !useRail,
                display = targetDisplay,
                useGlobal = targetUseGlobal,
                updateDisplay = targetUpdateDisplay,
                updateUseGlobal = targetUpdateUseGlobal,
                onSearchSubmit = ::submitSearch,
                onFiltersSubmit = { query, filters ->
                    if (matches.hasSearch) cacheSearchState(matches)
                    val normalized = normalizeSearchQuery(query)
                    navigator.openSearch(normalized)
                    model.applySearchFilters(normalized, filters)
                },
                sidePaneVisible = searchSidePaneVisible,
                onSidePaneVisibleChange = { searchSidePaneVisible = it },
                gesturesEnabled = drawer.isClosed && drawer.targetValue == DrawerValue.Closed,
                snackbarHost = snackbar,
                results = pageContent,
                onSavedDrawerOpen = { searchDrawerOpen = it },
            )
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                snackbarHost = snackbar,
                topBar = {
                    if (hideableHeader) {
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                            Spacer(Modifier.fillMaxWidth().statusBarsPadding())
                            AnimatedVisibility(
                                visible = !headerHidden,
                                enter = expandVertically(
                                    tween(180, easing = ExyzMotion.EmphasizedDecelerate),
                                    expandFrom = Alignment.Top,
                                ) + fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
                                exit = shrinkVertically(
                                    tween(140, easing = ExyzMotion.EmphasizedAccelerate),
                                    shrinkTowards = Alignment.Top,
                                ) + fadeOut(tween(140, easing = ExyzMotion.EmphasizedAccelerate)),
                            ) {
                                CompactGalleryTopBar(
                                    destination = target,
                                    hint = target.hint(feed.sort, board.period.scale),
                                    openDrawer = openMenu,
                                    showMenu = !useRail,
                                    today = if (popularPage) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                                    refresh = refresh,
                                    manageSubscriptions = if (target == Destination.Subscriptions) {
                                        { manageSubscriptions = true }
                                    } else {
                                        null
                                    },
                                    markSubscriptionsRead = if (target == Destination.Subscriptions && subscriptionUnread.totalNewPosts > 0) {
                                        model::markAllSubscriptionsRead
                                    } else {
                                        null
                                    },
                                    display = targetDisplay,
                                    useGlobal = targetUseGlobal,
                                    updateDisplay = targetUpdateDisplay,
                                    updateUseGlobal = targetUpdateUseGlobal,
                                )
                            }
                        }
                    } else {
                        GalleryTopBar(
                            destination = target,
                            hint = target.hint(feed.sort, board.period.scale),
                            openDrawer = openMenu,
                            showMenu = !useRail,
                            section = section,
                            settingsPage = settingsPage,
                            closeSection = { navigator.pop() },
                            today = if (popularPage) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                            refresh = refresh,
                            manageSubscriptions = if (target == Destination.Subscriptions) {
                                { manageSubscriptions = true }
                            } else {
                                null
                            },
                            markSubscriptionsRead = if (target == Destination.Subscriptions && subscriptionUnread.totalNewPosts > 0) {
                                model::markAllSubscriptionsRead
                            } else {
                                null
                            },
                            display = targetDisplay,
                            useGlobal = targetUseGlobal,
                            updateDisplay = targetUpdateDisplay,
                            updateUseGlobal = targetUpdateUseGlobal,
                            bookmarksPools = bookmarksPools,
                        )
                    }
                },
            ) { padding ->
                val direction = LocalLayoutDirection.current
                val contentModifier = Modifier.padding(
                    start = padding.calculateStartPadding(direction),
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(direction),
                    bottom = if (barOnPage) 0.dp else padding.calculateBottomPadding(),
                )
                Column(contentModifier.consumeWindowInsets(padding).fillMaxSize()) { pageContent() }
            }
        }
    }

    val immersiveUi = remember { ImmersiveUiState() }
    val mediaScope = remember(site, account.username) { MediaCacheScope(site, account.username) }
    val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }

    CompositionLocalProvider(LocalImmersiveUiState provides immersiveUi, LocalMediaCacheScope provides mediaScope) {
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = isTopLevel && !searchDrawerOpen,
            drawerContent = {
                LibraryDrawer(
                    drawer = drawer,
                    site = site,
                    selectSite = selectSite,
                    selected = activeDestination,
                    account = account,
                    bookmarks = saved.size + poolBookmarks.size,
                    downloading = downloadRecords.values.count { it.site == site.id && it.state == DownloadState.DOWNLOADING },
                    about = {
                        scope.launch {
                            drawer.close()
                            navigator.openAbout()
                        }
                    },
                    navigate = ::navigate,
                )
            },
        ) {
            Row(Modifier.fillMaxSize()) {
                if (useRail && !immersiveUi.active) {
                    AppNavigationRail(
                        selected = activeDestination,
                        navigate = ::navigate,
                        openMenu = openMenu,
                        modifier = Modifier.fillMaxHeight(),
                    )
                }
                BackdropBlurBox(
                    blurEnabled = bottomBarBlur && showBottomBar && !useRail,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    overlay = { state ->
                        if (barVisible) FloatingBottomBarVisibility(
                            visible = !bottomBarHidden,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            enter = slideInVertically(tween(220, easing = ExyzMotion.EmphasizedDecelerate)) { it } +
                                fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
                            exit = slideOutVertically(tween(180, easing = ExyzMotion.EmphasizedAccelerate)) { it } +
                                fadeOut(tween(140, easing = ExyzMotion.EmphasizedAccelerate)),
                        ) {
                            AppNavigationBar(
                                selected = activeDestination,
                                navigate = ::navigate,
                                blurEnabled = bottomBarBlur && !bottomBarHidden,
                                backdrop = state,
                                showLabels = appSettings.bottomBarShowLabels,
                            )
                        }
                    },
                ) {
                    NavDisplay(
                        backStack = backStack,
                        onBack = { navigator.pop() },
                        entryDecorators = entryDecorators,
                        transitionSpec = {
                            val fromDest = initialState.entries.lastOrNull()?.metadata?.get(DestinationMetadataKey) as? Destination
                            val toDest = targetState.entries.lastOrNull()?.metadata?.get(DestinationMetadataKey) as? Destination
                            val mainSwitch = fromDest != null && toDest != null && fromDest != toDest &&
                                fromDest in mainDestinations && toDest in mainDestinations
                            if (useRail && mainSwitch) {
                                val forward = toDest.ordinal > fromDest.ordinal
                                slideInVertically(tween(320, easing = ExyzMotion.Emphasized)) {
                                    if (forward) it else -it
                                } togetherWith slideOutVertically(tween(320, easing = ExyzMotion.Emphasized)) {
                                    if (forward) -it else it
                                }
                            } else {
                                slideInHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { it } togetherWith
                                    slideOutHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { -it }
                            }
                        },
                        popTransitionSpec = {
                            slideInHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { -it } togetherWith
                                slideOutHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { it }
                        },
                        predictivePopTransitionSpec = { _ ->
                            slideInHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { -it } togetherWith
                                slideOutHorizontally(tween(320, easing = ExyzMotion.Emphasized)) { it }
                        },
                        entryProvider = entryProvider {
                            entry<AppRoute.Browse>(metadata = destinationMetadata(Destination.Browse)) {
                                val browseVm: FeedViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            FeedViewModel(
                                                siteSession = model.siteSession,
                                                settingsRepository = model.settingsStore,
                                                page = GalleryPage.BROWSE,
                                            )
                                        }
                                    },
                                )
                                shell(Destination.Browse, null, null)
                            }
                            entry<AppRoute.Search>(metadata = destinationMetadata(Destination.Search)) {
                                val searchVm: FeedViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            FeedViewModel(
                                                siteSession = model.siteSession,
                                                settingsRepository = model.settingsStore,
                                                page = GalleryPage.SEARCH,
                                            )
                                        }
                                    },
                                )
                                shell(Destination.Search, null, null)
                            }
                            entry<AppRoute.Popular>(metadata = destinationMetadata(Destination.Popular)) {
                                val popularVm: PopularViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            PopularViewModel(siteSession = model.siteSession)
                                        }
                                    },
                                )
                                shell(Destination.Popular, null, null)
                            }
                            entry<AppRoute.Pools>(metadata = destinationMetadata(Destination.Pools)) {
                                shell(Destination.Pools, null, null)
                            }
                            entry<AppRoute.Subscriptions>(metadata = destinationMetadata(Destination.Subscriptions)) {
                                val subscriptionsVm: SubscriptionsViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            SubscriptionsViewModel(
                                                siteSession = model.siteSession,
                                                settingsRepository = model.settingsStore,
                                                subscriptionRepository = model.subscriptionRepository,
                                            )
                                        }
                                    },
                                )
                                shell(Destination.Subscriptions, null, null)
                            }
                            entry<AppRoute.Bookmarks>(metadata = destinationMetadata(Destination.Bookmarks)) {
                                shell(Destination.Bookmarks, null, null)
                            }
                            entry<AppRoute.History>(metadata = destinationMetadata(Destination.History)) {
                                shell(Destination.History, null, null)
                            }
                            entry<AppRoute.Favorites>(metadata = destinationMetadata(Destination.Favorites)) {
                                val favoritesVm: FavoritesViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            FavoritesViewModel(
                                                siteSession = model.siteSession,
                                                settingsRepository = model.settingsStore,
                                            )
                                        }
                                    },
                                )
                                shell(Destination.Favorites, null, null)
                            }
                            entry<AppRoute.Downloads>(metadata = destinationMetadata(Destination.Downloads)) {
                                shell(Destination.Downloads, null, null)
                            }
                            entry<AppRoute.Account>(metadata = destinationMetadata(Destination.Account)) {
                                shell(Destination.Account, null, null)
                            }
                            entry<AppRoute.Login>(metadata = destinationMetadata(Destination.Login)) {
                                shell(Destination.Login, null, null)
                            }
                            entry<AppRoute.Settings> { route ->
                                shell(Destination.Account, route.section, null)
                            }
                            entry<AppRoute.GalleryDisplaySettings> { route ->
                                shell(Destination.Account, SettingsSection.Gallery, route.page)
                            }
                            entry<AppRoute.About> {
                                AboutScreen(updates) { navigator.pop() }
                            }
                            entry<AppRoute.PostDetail> { route ->
                                val originDest = route.source.toDestination()
                                val originPosts = visiblePostsFor(originDest)
                                val cachedPost = remember(route.postId, originPosts, safe, rules, waiting) {
                                    if (waiting) {
                                        null
                                    } else {
                                        originPosts.firstOrNull { it.id == route.postId }
                                            ?: model.postCache.get(route.postId)?.takeIf {
                                                it.site == site && (!safe || it.rating == "s") && !rules.hides(it)
                                            }
                                    }
                                }
                                var reloaded by remember(route.postId, site, account.username, safe) {
                                    mutableStateOf<Post?>(null)
                                }
                                var loadFailed by remember(route.postId, site, account.username, safe) {
                                    mutableStateOf(false)
                                }
                                LaunchedEffect(route.postId, cachedPost == null, waiting, site, account.username, safe) {
                                    if (cachedPost == null && !waiting) {
                                        loadFailed = false
                                        val loaded = model.artworkDetails(route.postId)
                                        if (loaded != null) {
                                            reloaded = loaded
                                        } else {
                                            loadFailed = true
                                        }
                                    }
                                }
                                val targetPost = cachedPost ?: reloaded?.takeIf {
                                    !waiting && (!safe || it.rating == "s") && !rules.hides(it)
                                }
                                LaunchedEffect(targetPost?.site, targetPost?.id, currentRoute) {
                                    if (targetPost != null && currentRoute.visiblePostId() == targetPost.id) {
                                        model.recordBrowsingHistory(targetPost)
                                    }
                                }
                                LaunchedEffect(targetPost?.id, route.source, account.username, safe) {
                                    if (route.source == PostDetailSource.BOOKMARKS &&
                                        targetPost != null && !targetPost.relationshipsKnown
                                    ) {
                                        model.restoreTagGroups(targetPost.id)
                                    }
                                }
                                if (targetPost != null) {
                                    val navigationPosts = when (originDest) {
                                        Destination.History -> remember(originPosts, historyDetailOrder) {
                                            val byId = originPosts.associateBy { it.id }
                                            historyDetailOrder?.mapNotNull(byId::get) ?: originPosts
                                        }
                                        Destination.Bookmarks -> {
                                            val filter = bookmarkPostsState.effectiveFilter(bookmarkFolders)
                                            remember(originPosts, bookmarkAssignments, filter) {
                                                originPosts.filterByBookmarkFolder(bookmarkAssignments, filter)
                                            }
                                        }
                                        else -> originPosts
                                    }
                                    val (previousPost, nextPost) = adjacentPosts(navigationPosts, targetPost.id)
                                    PostDetailScreen(
                                        post = targetPost,
                                        wideLayout = adaptiveLayout.useArtworkTwoPaneLayout,
                                        saved = targetPost.id in savedIds,
                                        favoritePending = targetPost.id in account.pendingFavoriteIds,
                                        thread = model.comments,
                                        signedIn = account.signedIn,
                                        login = { navigator.openLogin() },
                                        snacks = snacks,
                                        back = { navigator.pop() },
                                        bookmark = { model.toggleBookmark(targetPost) },
                                        chooseBookmarkFolder = { bookmarkPickerPost = targetPost },
                                        favorite = {
                                            if (account.signedIn) model.toggleFavorite(targetPost) else navigator.openLogin()
                                        },
                                        search = ::submitSearch,
                                        query = if (route.source == PostDetailSource.SEARCH) navigator.activeSearchQuery() else "",
                                        tagDisplay = tagDisplay,
                                        mediaPreferences = mediaPreferences,
                                        preferences = prefs,
                                        rules = rules,
                                        updateTags = model::setTagDisplay,
                                        loadCounts = model::tagCounts,
                                        safe = safe,
                                        accountName = account.username,
                                        loadRelated = model::artworkSuggestions,
                                        loadPool = model::artworkPool,
                                        noteCache = model.notesCache,
                                        loadNotes = model::artworkNotesForViewer,
                                        loadOfflineNotes = model::offlineNotesForPost,
                                        onRefreshNotes = model::refreshOfflineNotesForPost,
                                        showNotes = appSettings.showNotes,
                                        setShowNotes = model::setShowNotes,
                                        onPoolPageSettled = model::recordPoolReadingProgress,
                                        openRelated = { related ->
                                            model.postCache.put(related)
                                            navigator.openRelatedPost(related.id)
                                        },
                                        previousPost = previousPost,
                                        nextPost = nextPost,
                                        openPost = { neighbor ->
                                            model.postCache.put(neighbor)
                                            navigator.replaceTopPost(neighbor.id)
                                            if (route.source == PostDetailSource.SUBSCRIPTIONS) {
                                                model.markSubscriptionPostOpened(neighbor)
                                            }
                                        },
                                        subscribedArtists = subscribedArtists,
                                        onToggleArtistSubscription = model::toggleArtistSubscription,
                                        bookmarkedPoolIds = bookmarkedPoolIds,
                                        onTogglePoolBookmark = { model.togglePoolBookmark(it) },
                                        onOpenPoolReader = { poolId, startPostId ->
                                            navigator.openPoolReader(poolId, startPostId)
                                        },
                                    )
                                } else {
                                    RouteFallbackScreen(
                                        loading = !loadFailed,
                                        errorText = stringResource(R.string.download_details_failed),
                                        onBack = { navigator.pop() },
                                    )
                                }
                            }
                            entry<AppRoute.PoolDetail> { route ->
                                val cachedPool = model.poolCache.get(route.poolId)
                                val bookmarkSnapshot = if (route.fromBookmark) {
                                    poolBookmarks.firstOrNull { it.poolId == route.poolId }?.toPoolSummary()
                                } else {
                                    null
                                }
                                val snapshot = cachedPool ?: bookmarkSnapshot
                                var reloadedPool by remember(route.poolId, site, account.username) {
                                    mutableStateOf<PoolSummary?>(null)
                                }
                                var poolLoadFailed by remember(route.poolId, site, account.username) {
                                    mutableStateOf(false)
                                }
                                val (onlineBookmarked, loadingBookmarkedDetail) = rememberBookmarkedPoolDetail(
                                    bookmark = if (route.fromBookmark) snapshot else null,
                                    site = site,
                                    username = account.username,
                                    load = model::loadBookmarkedPool,
                                )
                                LaunchedEffect(route.poolId, route.fromBookmark, snapshot == null, site, account.username) {
                                    if (!route.fromBookmark && snapshot == null) {
                                        poolLoadFailed = false
                                        val loaded = model.loadBookmarkedPool(route.poolId)
                                        if (loaded != null) {
                                            reloadedPool = loaded
                                        } else {
                                            poolLoadFailed = true
                                        }
                                    }
                                }
                                val basePool = snapshot ?: reloadedPool
                                if (basePool != null) {
                                    val online = onlineBookmarked?.takeIf { it.id == basePool.id && route.fromBookmark }
                                    val useLocal = route.fromBookmark && online == null
                                    val localRecords = remember(useLocal, basePool.id, downloadRecords, site) {
                                        if (useLocal) downloadedPoolRecords(downloadRecords.values, site, basePool.id) else null
                                    }
                                    val local = rememberOfflinePoolPages(localRecords, safe, rules)
                                    val detail = remember(basePool, online, localRecords) {
                                        online ?: if (localRecords == null) basePool else basePool.copy(postIds = localRecords.map { it.postId })
                                    }
                                    LaunchedEffect(detail, safe, rules, waiting, useLocal) {
                                        if (!useLocal && !waiting) model.refreshPoolBookmark(detail)
                                    }
                                    PoolDetailScreen(
                                        pool = detail,
                                        site = site,
                                        controller = poolDetailController,
                                        downloadAction = poolDownloadAction,
                                        saved = savedIds,
                                        display = displays.global,
                                        showStats = prefs.showStats,
                                        safe = safe,
                                        rules = rules,
                                        pendingFavorites = account.pendingFavoriteIds,
                                        back = { navigator.pop() },
                                        openPost = { tapped ->
                                            if (!useLocal) poolConnectionsCache.pools.prime(detail.id, detail.toArtworkPool())
                                            openReader(detail.id, tapped.id)
                                        },
                                        onStartReading = { startPostId ->
                                            if (!useLocal) poolConnectionsCache.pools.prime(detail.id, detail.toArtworkPool())
                                            openReader(detail.id, startPostId)
                                        },
                                        poolBookmarked = detail.id in bookmarkedPoolIds,
                                        onTogglePoolBookmark = { model.togglePoolBookmark(if (useLocal) basePool else detail) },
                                        localPosts = local.posts,
                                        localPagesFiltered = local.allFiltered,
                                        localPositions = local.positions,
                                        loadingPool = loadingBookmarkedDetail || local.loading,
                                        readingProgress = readingProgress[detail.id],
                                        bookmark = model::toggleBookmark,
                                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                                        favorite = {
                                            if (account.signedIn) model.toggleFavorite(it) else navigator.openLogin()
                                        },
                                    )
                                } else {
                                    RouteFallbackScreen(
                                        loading = !poolLoadFailed,
                                        errorText = stringResource(R.string.network_error),
                                        onBack = { navigator.pop() },
                                    )
                                }
                            }
                            entry<AppRoute.PoolReader> { route ->
                                ArtworkPoolReader(
                                    site = site,
                                    poolId = route.poolId,
                                    currentPost = route.startPostId,
                                    safe = safe || waiting,
                                    rules = rules,
                                    media = mediaPreferences,
                                    cache = poolConnectionsCache,
                                    noteCache = model.notesCache,
                                    loadPool = model::artworkPool,
                                    loadNotes = model::artworkNotesForViewer,
                                    loadOfflineNotes = model::offlineNotesForPost,
                                    onRefreshNotes = model::refreshOfflineNotesForPost,
                                    showNotes = appSettings.showNotes,
                                    onToggleShowNotes = model::setShowNotes,
                                    loadRelated = model::poolPosts,
                                    onPageSettled = { model.recordPoolReadingProgress(route.poolId, it) },
                                    knownPoolPostCount = poolBookmarks.firstOrNull { it.poolId == route.poolId }?.postCount,
                                    close = { navigator.pop() },
                                    poolBookmarked = route.poolId in bookmarkedPoolIds,
                                    onTogglePoolBookmark = { model.togglePoolBookmark(it) },
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    bookmarkPickerPost?.let { picked ->
        BookmarkFolderPicker(
            folders = bookmarkFolders,
            title = stringResource(if (picked.id in savedIds) R.string.bookmark_move_to_folder else R.string.bookmark_choose_folder),
            dismiss = { bookmarkPickerPost = null },
            createFolder = model::createBookmarkFolder,
            choose = { model.assignBookmarkToFolder(picked, it) },
        )
    }
    if (manageSubscriptions) {
        ManageSubscriptionsSheet(
            site = site,
            subscriptions = subscriptions.map { it.artistTag },
            suggestions = artistSuggestions,
            suggestionsLoading = artistSuggestionsLoading,
            onArtistPrefixChange = model::suggestArtists,
            onSubscribe = model::subscribeArtist,
            onUnsubscribe = model::unsubscribeArtist,
            onDismiss = {
                manageSubscriptions = false
                model.clearArtistSuggestions()
            },
        )
    }
    BackHandler(enabled = drawer.isOpen || drawer.targetValue == DrawerValue.Open) {
        scope.launch { drawer.close() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RouteFallbackScreen(
    loading: Boolean,
    errorText: String,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator()
            } else {
                Text(errorText, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FloatingBottomBarVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition,
    exit: ExitTransition,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = enter,
        exit = exit,
        content = content,
    )
}

@Composable
private fun CompactGalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    manageSubscriptions: (() -> Unit)?,
    markSubscriptionsRead: (() -> Unit)? = null,
    display: GalleryDisplaySettings,
    useGlobal: Boolean,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    updateUseGlobal: (Boolean) -> Unit,
) {
    var showQuickSettings by remember { mutableStateOf(false) }
    val page = destination.galleryPage
    if (showQuickSettings && page != null) GalleryQuickSettingsDialog(
        page = page,
        useGlobal = useGlobal,
        display = display,
        setUseGlobal = updateUseGlobal,
        updateDisplay = updateDisplay,
        dismiss = { showQuickSettings = false },
    )
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .padding(start = if (showMenu) 0.dp else 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showMenu) IconButton(openDrawer) {
                Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
            }
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    stringResource(destination.label),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (today != null) {
                TextButton(today, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.popular_today))
                }
            }
            if (markSubscriptionsRead != null) {
                IconButton(markSubscriptionsRead) {
                    Icon(Icons.Default.Check, stringResource(R.string.subscriptions_mark_all_read))
                }
            }
            if (manageSubscriptions != null) {
                IconButton(manageSubscriptions) {
                    Icon(Icons.Default.Edit, stringResource(R.string.subscriptions_manage))
                }
            }
            if (refresh != null) {
                IconButton({ showQuickSettings = true }) {
                    Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
                }
                IconButton(refresh) {
                    Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
                }
            }
        }
    }
}

@Composable
internal fun GalleryQuickSettingsDialog(
    page: GalleryPage,
    useGlobal: Boolean,
    display: GalleryDisplaySettings,
    setUseGlobal: (Boolean) -> Unit,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    dismiss: () -> Unit,
) {
    var draft by remember(page, useGlobal, display) { mutableStateOf(display) }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.widthIn(max = 420.dp),
        title = { Text(stringResource(R.string.gallery_quick_settings)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_use_global),
                    hint = stringResource(
                        if (useGlobal) R.string.gallery_use_global_hint_on
                        else R.string.gallery_use_global_hint_off,
                    ),
                    checked = useGlobal,
                    onChange = setUseGlobal,
                )
                HorizontalDivider()
                GalleryDisplaySettingsForm(
                    draft = draft,
                    page = page,
                    onChange = { draft = it },
                    onCommit = { if (it != display) updateDisplay(it) },
                    contentAlignment = Alignment.Start,
                )
            }
        },
        confirmButton = {
            TextButton(dismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    section: SettingsSection?,
    settingsPage: GalleryPage?,
    closeSection: () -> Unit,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    manageSubscriptions: (() -> Unit)?,
    markSubscriptionsRead: (() -> Unit)? = null,
    display: GalleryDisplaySettings,
    useGlobal: Boolean,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    updateUseGlobal: (Boolean) -> Unit,
    bookmarksPools: Boolean = false,
) {
    val showQuickSettingsButton = section == null && when (destination) {
        Destination.Bookmarks -> !bookmarksPools
        Destination.History -> true
        Destination.Subscriptions -> true
        Destination.Favorites -> refresh != null
        else -> false
    }
    var showQuickSettings by remember(showQuickSettingsButton) { mutableStateOf(false) }
    val page = destination.galleryPage
    if (showQuickSettings && page != null) GalleryQuickSettingsDialog(
        page = page,
        useGlobal = useGlobal,
        display = display,
        setUseGlobal = updateUseGlobal,
        updateDisplay = updateDisplay,
        dismiss = { showQuickSettings = false },
    )
    TopAppBar(
        title = {
            if (section == null) PageTitle(stringResource(destination.label), hint)
            else if (section == SettingsSection.Gallery && settingsPage != null)
                Text(stringResource(settingsPage.titleRes))
            else Text(stringResource(section.title))
        },
        navigationIcon = {
            if (section == null) {
                if (showMenu) IconButton(openDrawer) {
                    Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
                }
            } else {
                IconButton(closeSection) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            }
        },
        actions = {
            if (today != null) TextButton(today) { Text(stringResource(R.string.popular_today)) }
            if (markSubscriptionsRead != null) IconButton(markSubscriptionsRead) {
                Icon(Icons.Default.Check, stringResource(R.string.subscriptions_mark_all_read))
            }
            if (manageSubscriptions != null) IconButton(manageSubscriptions) {
                Icon(Icons.Default.Edit, stringResource(R.string.subscriptions_manage))
            }
            if (showQuickSettingsButton) IconButton({ showQuickSettings = true }) {
                Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
            }
            if (refresh != null) IconButton(refresh) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        },
    )
}
