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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.downloadKey
import net.exyz.app.data.DownloadState
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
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
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.SettingsRepository
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PoolDetailViewModel
import net.exyz.app.state.UserProfileViewModel
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.ProfileUploadsState
import net.exyz.app.ui.gallery.PostGridScrollStates
import net.exyz.app.model.passesContentFilter
import net.exyz.app.state.withFavoriteOverrides
import net.exyz.app.state.PoolsViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.PostDetailViewModel
import net.exyz.app.state.PreferenceState
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.data.toLocalPost
import net.exyz.app.state.SortMode
import net.exyz.app.state.adjacentPosts
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.StartupUpdateSheet
import net.exyz.app.ui.about.isActiveUpdateTransfer
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.about.isStartupSheetDismissedForSkip
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.account.CachedFilterNotice
import net.exyz.app.ui.account.isActionableAccountError
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.data.passesContentFilter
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
import net.exyz.app.ui.navigation.CompactGalleryTopBar
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.FloatingBottomBarVisibility
import net.exyz.app.ui.navigation.GalleryTopBar
import net.exyz.app.ui.navigation.ImmersiveUiState
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.LocalImmersiveUiState
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.navigation.ProfileTab
import net.exyz.app.ui.navigation.RouteFallbackScreen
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
import net.exyz.app.ui.pools.isReadablePoolPage
import net.exyz.app.state.parsePoolIdBatchQuery
import net.exyz.app.ui.pools.rememberOfflinePoolPages
import net.exyz.app.ui.pools.resolveQuickRead
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.PostDetailScreen
import net.exyz.app.ui.post.UserProfileScreen
import net.exyz.app.ui.post.rememberPoolDownloadAction
import net.exyz.app.ui.search.DownloadSearch
import net.exyz.app.ui.search.FavoriteSearch
import net.exyz.app.ui.search.SearchScreen
import net.exyz.app.ui.subscriptions.ManageSubscriptionsSheet
import net.exyz.app.ui.subscriptions.SubscriptionsScreen
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape

private const val DestinationMetadataKey = "exyz.destination"

private fun destinationMetadata(destination: Destination): Map<String, Any> =
    mapOf(DestinationMetadataKey to destination)

// A covered Search can leave composition while its NavEntry and feed remain alive.
private class ActiveSearch : ViewModel() {
    val entryId = MutableStateFlow<String?>(null)

    fun track(id: String, feed: FeedViewModel) {
        feed.viewModelScope.launch { entryId.collect { feed.setActive(it == id) } }
    }
}

private val NavJson = Json { encodeDefaults = true }

internal val AppRouteBackStackSaver: Saver<NavBackStack<AppRoute>, List<String>> = Saver(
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
internal fun ReaderPreferenceGate(
    preferences: PreferenceState,
    retry: () -> Unit,
    offlineOnly: Boolean = false,
    login: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    when {
        preferences.filterReady -> content()
        preferences.loading -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        else -> Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(
                if (preferences.retryAfterMs > 0L) {
                    stringResource(R.string.vote_wait, 1 + (preferences.retryAfterMs - 1) / 1000)
                } else {
                    stringResource(preferences.error ?: R.string.network_error)
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!offlineOnly) {
                Button(retry, enabled = preferences.retryAfterMs == 0L, shape = appFullShape()) {
                    Text(stringResource(R.string.retry))
                }
                if (preferences.error.isActionableAccountError() && login != null) {
                    OutlinedButton(login, shape = appFullShape()) { Text(stringResource(R.string.sign_in)) }
                }
            }
        }
    }
}

@Composable
internal fun ProfileGrid(
    vm: ProfileUploadsViewModel,
    state: ProfileUploadsState,
    posts: List<Post>,
    scroll: PostGridScrollStates,
    display: GalleryDisplaySettings,
    tab: ProfileTab,
    favoriteCount: Long?,
    waiting: Boolean,
    saved: Set<Long>,
    pendingFavorites: Set<Long>,
    showStats: Boolean,
    login: () -> Unit,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    chooseBookmarkFolder: (Post) -> Unit,
    favorite: (Post) -> Unit,
) {
    Column {
        ProfileGridError(state.error, state.retryAfterMs, vm::retry, login)
        if (state.error != null && posts.isEmpty()) return@Column
        PostGrid(
            posts = posts, saved = saved, states = scroll, display = display,
            loading = state.loading || waiting || (state.page == 0 && !state.visibilityDenied),
            page = state.page, ranked = false, hasMore = !state.endReached && state.error == null, error = null,
            empty = when {
                tab == ProfileTab.UPLOADS -> R.string.user_profile_uploads_empty
                state.visibilityDenied || (state.emptyRaw && favoriteCount != 0L) -> R.string.user_profile_favorites_unavailable
                state.emptyRaw -> R.string.user_profile_favorites_empty
                else -> R.string.user_profile_end_page
            },
            more = vm::loadMore,
            previousPage = if (display.paginated) vm::previousPage else null,
            goToPage = if (display.paginated) vm::goToPage else null,
            pageChanging = state.loadingMore, refresh = if (state.retryBlocked) null else vm::refresh,
            open = open, bookmark = bookmark, chooseBookmarkFolder = chooseBookmarkFolder,
            pendingFavorites = pendingFavorites, showStats = showStats,
            filtered = state.filtered || (posts.isEmpty() && state.posts.isNotEmpty()), favorite = favorite,
        )
    }
}

@Composable
private fun ProfileGridError(error: Int?, waitMs: Long, retry: () -> Unit, login: () -> Unit) {
    if (error == null) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (waitMs > 0) stringResource(R.string.vote_wait, 1 + (waitMs - 1) / 1000) else stringResource(error),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(onClick = if (error == R.string.auth_error) login else retry, enabled = waitMs == 0L,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(stringResource(if (error == R.string.auth_error) R.string.sign_in else R.string.retry))
        }
    }
}

@Composable
internal fun GalleryApp(
    site: Site,
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    database: AppDatabase,
    downloads: DownloadCoordinator,
    updates: AppUpdateViewModel,
    backupActions: @Composable () -> Unit,
    backStack: NavBackStack<AppRoute> = rememberSaveable(site.id, saver = AppRouteBackStackSaver) {
        NavBackStack(AppRoute.Browse)
    },
    selectSite: (Site) -> Unit,
) {
    val navigator = remember(backStack) { AppNavigator(backStack) }
    val currentRoute = navigator.current
    val activeDestination = navigator.activeDestination()
    val readingDestination = navigator.activeReadingDestination()
    val activeSearchEntryId = navigator.activeSearchEntryId()
    val activeSearch = viewModel { ActiveSearch() }
    SideEffect { activeSearch.entryId.value = activeSearchEntryId }
    val siteViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "GalleryApp requires a per-Site ViewModelStoreOwner"
    }
    val saveableDecorator = rememberSaveableStateHolderNavEntryDecorator<AppRoute>()
    val viewModelDecorator = rememberViewModelStoreNavEntryDecorator<AppRoute>(siteViewModelStoreOwner)
    val entryDecorators = remember(saveableDecorator, viewModelDecorator) {
        listOf(saveableDecorator, viewModelDecorator)
    }

    val siteSession = session.session
    val offlineNotesResolver = remember(session, site) {
        OfflineNotesResolver(
            repository = session.offlineNotesRepository,
            site = site,
            shouldPersist = { post -> downloads.localRecord(post) != null },
        )
    }
    val browseVm: FeedViewModel = viewModel(
        key = "browse:${site.id}",
        factory = viewModelFactory {
            initializer {
                FeedViewModel(
                    siteSession,
                    settingsStore,
                    page = GalleryPage.BROWSE,
                    initialActive = readingDestination == Destination.Browse,
                )
            }
        },
    )
    val popularVm: PopularViewModel = viewModel(
        key = "popular:${site.id}",
        factory = viewModelFactory {
            initializer { PopularViewModel(siteSession, initialActive = readingDestination == Destination.Popular) }
        },
    )
    val favoritesVm: FavoritesViewModel = viewModel(
        key = "favorites:${site.id}",
        factory = viewModelFactory {
            initializer {
                FavoritesViewModel(siteSession, settingsStore, initialActive = readingDestination == Destination.Favorites)
            }
        },
    )
    val subscriptionsVm: SubscriptionsViewModel = viewModel(
        key = "subscriptions:${site.id}",
        factory = viewModelFactory {
            initializer {
                SubscriptionsViewModel(
                    siteSession,
                    settingsStore,
                    session.libraries.artistSubscriptions,
                    initialActive = readingDestination == Destination.Subscriptions,
                )
            }
        },
    )
    val libraryVm: LibraryViewModel = viewModel(
        key = "library:${site.id}",
        factory = viewModelFactory { initializer { LibraryViewModel(siteSession, session.libraries, settingsStore) } },
    )
    val poolsVm: PoolsViewModel = viewModel(
        key = "pools:${site.id}",
        factory = viewModelFactory { initializer { PoolsViewModel(siteSession) } },
    )

    val startupNotice by updates.startupNotice.collectAsStateWithLifecycle()
    val updateStatus by updates.status.collectAsStateWithLifecycle()
    val updateLastCheckedAtMillis by updates.lastCheckedAtMillis.collectAsStateWithLifecycle()
    val updateRateLimitResetAtMillis by updates.rateLimitResetAtMillis.collectAsStateWithLifecycle()
    val updatePermissionDenied by updates.permissionDenied.collectAsStateWithLifecycle()
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val feed by browseVm.state.collectAsStateWithLifecycle()
    val safeOnly = appSettings.contentFor(site).safeOnly
    val tagDisplay = appSettings.contentFor(site).tagDisplay
    val mediaPreferences = appSettings.mediaPreferences
    val cornerRadiusScale = appSettings.cornerRadiusScale
    val board by popularVm.state.collectAsStateWithLifecycle()
    val displays = remember(appSettings) {
        net.exyz.app.model.GalleryDisplayState(appSettings.galleryDisplay, appSettings.galleryPageDisplays)
    }
    val saved by libraryVm.bookmarks.collectAsStateWithLifecycle()
    val bookmarkFolders by libraryVm.bookmarkFolders.collectAsStateWithLifecycle()
    val bookmarkAssignments by libraryVm.bookmarkFolderByPostId.collectAsStateWithLifecycle()
    val bookmarkPostsState = rememberBookmarkPostsState(site)
    var bookmarkPickerPost by remember(site) { mutableStateOf<Post?>(null) }
    val browsingHistory by libraryVm.browsingHistory.collectAsStateWithLifecycle()
    val historyFavoriteChanges by libraryVm.historyFavoriteOverrides.collectAsStateWithLifecycle()
    val progressItems by libraryVm.readingProgress.collectAsStateWithLifecycle(initialValue = null)
    val readingProgress = remember(progressItems) { progressItems.orEmpty().associateBy { it.poolId } }
    val poolBookmarks by libraryVm.poolBookmarks.collectAsStateWithLifecycle()
    val bookmarkedPoolIds by libraryVm.bookmarkedPoolIds.collectAsStateWithLifecycle()
    val subscribedArtists by subscriptionsVm.subscribedArtistTags.collectAsStateWithLifecycle()
    val subscriptions by subscriptionsVm.subscriptions.collectAsStateWithLifecycle()
    val subscriptionFeed by subscriptionsVm.state.collectAsStateWithLifecycle()
    val observedSubscriptionPosts by subscriptionsVm.observedPosts.collectAsStateWithLifecycle()
    val sessionSeenSubscriptionPosts by subscriptionsVm.sessionSeenPosts.collectAsStateWithLifecycle()
    val artistSuggestions by subscriptionsVm.artistSuggestions.collectAsStateWithLifecycle()
    val artistSuggestionsLoading by subscriptionsVm.artistSuggestionsLoading.collectAsStateWithLifecycle()
    val account by siteSession.account.collectAsStateWithLifecycle()
    val sessionEpoch by siteSession.sessionEpoch.collectAsStateWithLifecycle()
    val downloadRecords by downloads.records.collectAsStateWithLifecycle()
    var downloadFilter by rememberSaveable(account.username) { mutableStateOf(DownloadFilter()) }
    val favoritesState by favoritesVm.state.collectAsStateWithLifecycle()
    val favoriteFilter = favoritesState.filter
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    val prefs = prefState.value
    val fullPrefs = prefState.fullPreferences
    val showStats = fullPrefs?.showStats == true
    val rules = remember(prefs.blocked) { Blacklist(prefs.blocked) }
    val waiting = !prefState.filterReady
    val safe = safeOnly || prefs.safe || waiting
    val knownFavorites = remember(favoritesState.posts) { favoritesState.posts.mapTo(HashSet()) { it.id } }
    val revokedIds by siteSession.postCache.revokedIds.collectAsStateWithLifecycle()
    val historyPosts = remember(browsingHistory, safe, rules, prefs.blockAuthors, waiting, revokedIds, knownFavorites, historyFavoriteChanges) {
        if (waiting) emptyList() else visibleHistoryPosts(browsingHistory, safe, rules, prefs.blockAuthors, revokedIds).map { post ->
            if (historyFavoriteChanges[post.id] ?: (post.id in knownFavorites)) post.copy(favorited = true) else post
        }
    }
    val coverFilterKey = remember(safe, rules, prefs.blockAuthors, waiting) {
        if (waiting) null else poolCoverFilterKey(safe, rules, prefs.blockAuthors)
    }
    fun visible(post: Post) = post.site == site && post.id !in revokedIds && post.passesContentFilter(safe, rules, prefs.blockAuthors)
    val subscriptionUnread = remember(subscriptions, observedSubscriptionPosts, sessionSeenSubscriptionPosts, safe, rules, prefs.blockAuthors, revokedIds, prefState.filterReady) {
        if (!prefState.filterReady) {
            SubscriptionUnreadState()
        } else {
            val visibleObserved = observedSubscriptionPosts.values.filter(::visible)
            computeSubscriptionUnread(subscriptions, visibleObserved, sessionSeenSubscriptionPosts)
        }
    }
    val browseDisplay = displays.forPage(GalleryPage.BROWSE)
    val searchDisplay = displays.forPage(GalleryPage.SEARCH)
    val favoritesDisplay = displays.forPage(GalleryPage.FAVORITES)
    val subscriptionsDisplay = displays.forPage(GalleryPage.SUBSCRIPTIONS)
    var bookmarksPools by rememberSaveable(site.id) { mutableStateOf(false) }
    var quickReadBookmark by remember(site, account.username) { mutableStateOf<PoolBookmark?>(null) }
    var quickRecovery by remember(site, sessionEpoch, safe, rules, prefs.blockAuthors) {
        mutableStateOf<Pair<Long, net.exyz.app.model.PoolReadingDecision>?>(null)
    }
    val activePage = activeDestination.galleryPage
    val activeDisplay = activePage?.let(displays::forPage) ?: displays.global
    var searchSidePaneVisible by rememberSaveable { mutableStateOf(true) }

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snacks = remember { SnackbarHostState() }
    val windowSize = LocalWindowInfo.current.containerDpSize
    val adaptiveLayout = remember(windowSize) { AdaptiveLayout(windowSize) }
    val useRail = adaptiveLayout.useNavigationRail

    suspend fun poolPosts(query: String): List<Post> {
        val requestSession = siteSession.epoch.get()
        val ids = parsePoolIdBatchQuery(query)
        if (ids != null) {
            val batch = siteSession.poolCoordinator.loadPosts(ids, requestSession = requestSession)
            batch.error?.let { throw it }
            return ids.mapNotNull(batch.postsById::get)
        }
        val auth = siteSession.credentials.get()
        return siteSession.galleryGateway.search(
            query,
            1,
            GalleryDisplaySettings.DEFAULT_PAGE_SIZE,
            auth,
        ) { requestSession == siteSession.epoch.get() }.filter { it.site == site }
    }
    suspend fun artworkPool(id: Long) = siteSession.loadPool(id).toArtworkPool()

    var downloadsReady by remember(downloads) { mutableStateOf(false) }
    LaunchedEffect(downloads) {
        withContext(Dispatchers.IO) { downloads.initialize() }
        downloadsReady = true
    }

    var manageSubscriptions by rememberSaveable(site.id, account.username) { mutableStateOf(false) }
    LaunchedEffect(site.id, account.username) {
        subscriptionsVm.clearArtistSuggestions()
    }
    var historyDetailOrder by remember(site.id, account.username) { mutableStateOf<List<Long>?>(null) }
    val deniedIds by siteSession.poolCoordinator.deniedIds.collectAsStateWithLifecycle()
    val poolDownloadAction = rememberPoolDownloadAction(
        loadPool = ::artworkPool,
        loadRelated = ::poolPosts,
        safe = safe,
        blockAuthors = prefs.blockAuthors,
        rules = rules,
        downloads = downloads,
    )

    val feedGrid = rememberPostGridScrollStates()
    val searchGrid = rememberPostGridScrollStates()
    val popularGrid = rememberPostGridScrollStates()
    val bookmarksGrid = rememberPostGridScrollStates()
    val historyGrid = rememberPostGridScrollStates()
    val favoritesGrid = rememberPostGridScrollStates()
    val subscriptionsGrid = rememberPostGridScrollStates()
    val profileUploads = remember(siteSession, siteSession.accountGeneration) { mutableStateMapOf<Pair<String, ProfileTab>, ProfileUploadsViewModel>() }
    LaunchedEffect(backStack.toList(), profileUploads) {
        val activeProfiles = backStack.filterIsInstance<AppRoute.UserProfile>().mapTo(hashSetOf()) { it.entryId }
        profileUploads.keys.retainAll { it.first in activeProfiles }
    }

    LaunchedEffect(readingDestination) {
        browseVm.setActive(readingDestination == Destination.Browse)
        popularVm.setActive(readingDestination == Destination.Popular)
        favoritesVm.setActive(readingDestination == Destination.Favorites)
        subscriptionsVm.setActive(readingDestination == Destination.Subscriptions)
    }

    var previousDestination by remember(site.id) { mutableStateOf(activeDestination) }
    LaunchedEffect(activeDestination) {
        if (previousDestination == Destination.Subscriptions && activeDestination != Destination.Subscriptions) {
            subscriptionsVm.onLeave()
        }
        if (activeDestination == Destination.Subscriptions) {
            subscriptionsVm.ensureLoaded()
        }
        previousDestination = activeDestination
    }

    val popular = readingDestination == Destination.Popular
    val remote = activeDestination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, prefState.filterReady) {
        if (popular && board.needsLoad && prefState.filterReady) popularVm.load(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.reset() }

    var lastAccountEpoch by remember(siteSession) { mutableStateOf(sessionEpoch) }
    var lastAccountGeneration by remember(siteSession) { mutableStateOf(siteSession.accountGeneration) }
    LaunchedEffect(siteSession, sessionEpoch) {
        if (lastAccountEpoch == sessionEpoch) return@LaunchedEffect
        lastAccountEpoch = sessionEpoch
        val switched = lastAccountGeneration != siteSession.accountGeneration
        lastAccountGeneration = siteSession.accountGeneration
        if (switched) {
            quickReadBookmark = null
            manageSubscriptions = false
        }
        navigator.onAccountChanged(signedIn = siteSession.credentials.get().isSignedIn, switched = switched)
    }

    fun sourceFor(target: Destination) = when (target) {
        Destination.Browse -> feed.posts
        Destination.Search -> emptyList()
        Destination.Popular -> board.posts
        Destination.Bookmarks -> saved
        Destination.History -> historyPosts
        Destination.Favorites -> favoritesState.posts
        Destination.Subscriptions -> subscriptionFeed.posts
        Destination.Pools, Destination.Downloads, Destination.Account, Destination.Login -> emptyList()
    }

    fun visiblePostsFor(target: Destination, raw: List<Post> = sourceFor(target)): List<Post> {
        return when {
            target == Destination.History -> raw
            !prefState.filterReady -> emptyList()
            else -> raw.filter(::visible)
        }
    }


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
        searchSidePaneVisible = query.isEmpty()
        navigator.openSearch(query)
    }

    fun openDetail(pool: PoolSummary, fromBookmark: Boolean = false) {
        quickReadBookmark = null
        siteSession.poolCache.put(pool)
        navigator.openPoolDetail(pool.id, fromBookmark = fromBookmark)
    }

    fun openDownloadDetails(record: DownloadRecord) {
        if (record.site != site.id || waiting || record.postId in revokedIds || record.postId in deniedIds ||
            !record.passesContentFilter(safe, rules, prefs.blockAuthors)) return
        if (siteSession.postCache.get(record.postId) == null) {
            siteSession.postCache.put(record.toLocalPost())
        }
        navigator.openPost(record.postId, PostDetailSource.DOWNLOADS)
    }

    PoolQuickReadEffect(
        request = quickReadBookmark,
        enabled = downloadsReady && !waiting && currentRoute == AppRoute.Bookmarks && bookmarksPools,
        safe = safe,
        rules = rules,
        resolve = { bookmark ->
            val retry = quickRecovery?.takeIf { it.first == bookmark.poolId }?.second?.unresolvedTarget?.postId
            quickRecovery = null
            resolveQuickRead(bookmark, session, downloads, retry) { decision ->
                if (decision.unresolvedTarget != null || decision.outcome == net.exyz.app.model.PoolReadOutcome.LOADING) {
                    quickRecovery = bookmark.poolId to decision
                }
            }
        },
        onResolved = { _, route ->
            if (route != null) navigator.openPoolReader(route.poolId, route.startPostId, route.offlineOnly)
            else if (quickRecovery == null) scope.launch { snacks.showSnackbar(resources.getString(R.string.pool_bookmarks_read_unavailable)) }
        },
        onFinished = { if (quickReadBookmark === it) quickReadBookmark = null },
    )
    val bottomBarHeight = appBottomBarHeight(appSettings.bottomBarShowLabels)
    val bottomBarBlur = appSettings.bottomBarBlur && backdropBlurSupported
    val isAbout = currentRoute == AppRoute.About
    LaunchedEffect(startupNotice, isAbout) {
        if (startupNotice != null && isAbout) {
            updates.dismissStartupNotice()
        }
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
                siteSession.account.value = siteSession.account.value.copy(error = null)
            }
        }
    }
    LaunchedEffect(feed.loading, feed.page) {
        if (feed.loading) feedGrid.reset()
        else if (browseDisplay.paginated && feed.page > 0) {
            feedGrid.animateScrollToTop(browseDisplay.layoutMode)
        }
    }
    LaunchedEffect(favoritesState.loading, favoritesState.page) {
        if (favoritesState.loading) favoritesGrid.reset()
        else if (favoritesDisplay.paginated && favoritesState.page > 0) {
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

    val preferenceStatus: @Composable () -> Unit = {
        ReaderPreferenceGate(prefState, siteSession.preferences::refresh, login = navigator::openLogin) {}
    }

    val shell: @Composable (Destination, SettingsSection?, GalleryPage?, FeedViewModel?) -> Unit = { target, section, settingsPage, entrySearchVm ->
        val targetDisplay = target.galleryPage?.let(displays::forPage) ?: displays.global
        val targetUseGlobal = target.galleryPage?.let(displays::usesGlobal) ?: true
        val targetUpdateDisplay: (GalleryDisplaySettings) -> Unit = { updated ->
            val page = target.galleryPage
            if (page != null) {
                val normalized = updated.normalized()
                if (targetUseGlobal) settingsStore.edit { it.copy(galleryDisplay = normalized) }
                else settingsStore.edit { s ->
                    s.copy(galleryPageDisplays = s.galleryPageDisplays + (page to net.exyz.app.model.GalleryPageDisplay(useGlobal = false, custom = normalized)))
                }
            }
        }
        val targetUpdateUseGlobal: (Boolean) -> Unit = { enabled ->
            val page = target.galleryPage
            if (page != null) {
                settingsStore.edit { s ->
                    val current = displays.entry(page)
                    val entry = if (enabled) current.copy(useGlobal = true)
                    else current.copy(useGlobal = false, custom = current.custom ?: displays.forPage(page))
                    val nextMap = if (entry == net.exyz.app.model.GalleryPageDisplay()) s.galleryPageDisplays - page
                    else s.galleryPageDisplays + (page to entry)
                    s.copy(galleryPageDisplays = nextMap)
                }
            }
        }
        val browse = target == Destination.Browse
        val searchPage = target == Destination.Search
        val popularPage = target == Destination.Popular
        val hideableHeader = (browse || popularPage) && section == null
        val headerHidden = hideableHeader && targetDisplay.autoHideHeader && bottomBarHidden
        val remotePage = target == Destination.Favorites
        val loginPage = target == Destination.Login
        val accountPage = loginPage || target == Destination.Account || (remotePage && !account.signedIn)
        val searchStateValue = entrySearchVm?.state?.collectAsStateWithLifecycle()?.value ?: GalleryUiState()
        val gallery = if (searchPage && entrySearchVm != null) entrySearchVm else browseVm
        val galleryState = if (searchPage) searchStateValue else feed
        val hasGallery = browse || searchPage
        val refresh: (() -> Unit)? = when {
            hasGallery -> gallery::refresh
            popularPage -> { { popularVm.load(board.period) } }
            remotePage && account.signedIn -> favoritesVm::refresh
            target == Destination.Subscriptions -> { { subscriptionsVm.refresh(keepContent = true) } }
            target == Destination.Downloads && !waiting -> { { scope.launch(Dispatchers.IO) { downloads.sync() } } }
            else -> null
        }
        val rawPosts = if (searchPage) searchStateValue.posts else sourceFor(target)
        val visiblePosts = remember(target, rawPosts, safe, rules, prefs.blockAuthors, revokedIds, prefState.filterReady) {
            visiblePostsFor(target, rawPosts)
        }
        val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }
        val barOnPage = !useRail && appSettings.showBottomBar &&
            target != Destination.Account && target != Destination.Downloads && !loginPage
        val pageSnacks = if (target == Destination.Downloads && waiting) remember { SnackbarHostState() } else snacks
        val pageContent: @Composable () -> Unit = {
            if (!accountPage && prefState.isCachedFilter) {
                CachedFilterNotice(
                    refreshing = prefState.loading,
                    error = prefState.error,
                    retryAfterMs = prefState.retryAfterMs,
                    onRefresh = siteSession.preferences::refresh,
                )
            }
            if (target == Destination.Bookmarks) {
                BookmarksSwitcher(pools = bookmarksPools) { selected ->
                    quickReadBookmark = null
                    bookmarksPools = selected
                }
            }
            if (waiting && target == Destination.Bookmarks && bookmarksPools) {
                ReaderPreferenceGate(prefState, siteSession.preferences::refresh, login = navigator::openLogin) {}
            } else if (target == Destination.Bookmarks && bookmarksPools) {
                PoolBookmarksScreen(
                    bookmarks = poolBookmarks,
                    progress = readingProgress,
                    coverFilterKey = coverFilterKey,
                    bottomPadding = PaddingValues(bottom = if (showBottomBar) bottomBarHeight + 16.dp else 16.dp),
                    openingPool = quickReadBookmark?.poolId,
                    onOpenPool = { openDetail(it.toPoolSummary(), fromBookmark = true) },
                    onQuickRead = { quickReadBookmark = it },
                    recovery = quickRecovery?.let { (id, decision) ->
                        val alternative = decision.alternative?.takeUnless { it.postId in deniedIds || it.postId in revokedIds }
                        if (siteSession.poolCoordinator.currentOrderVersion(id) == decision.orderVersion) {
                            id to decision.copy(alternative = alternative)
                        } else null
                    },
                    onOpenAlternative = { poolId, postId ->
                        quickRecovery = null
                        navigator.openPoolReader(poolId, postId)
                    },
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
                    showStats = showStats,
                    pendingFavorites = account.pendingFavoriteIds,
                    open = {
                        siteSession.postCache.put(it)
                        navigator.openPost(it.id, PostDetailSource.BOOKMARKS)
                    },
                    bookmark = libraryVm::toggleBookmark,
                    favorite = { if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin() },
                    chooseFolder = { bookmarkPickerPost = it },
                    createFolder = libraryVm::createBookmarkFolder,
                    renameFolder = libraryVm::renameBookmarkFolder,
                    deleteFolder = libraryVm::deleteBookmarkFolder,
                    moveBookmarks = libraryVm::moveBookmarksToFolder,
                    reserveBottomBar = !useRail && appSettings.showBottomBar,
                    bottomBarHeight = bottomBarHeight,
                    interactive = true,
                )
            } else if (target == Destination.Pools && waiting) {
                preferenceStatus()
            } else if (target == Destination.Pools) {
                PoolBrowserScreen(
                    poolsVm.controller,
                    safe = safe,
                    rules = rules,
                    blockAuthors = prefs.blockAuthors,
                    bookmarkedIds = bookmarkedPoolIds,
                    onToggleBookmark = libraryVm::togglePoolBookmark,
                    onOpenPool = { openDetail(it, fromBookmark = false) },
                )
            } else if (target == Destination.Downloads && !waiting && progressItems == null) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            } else if (target == Destination.Downloads) {
                if (!waiting) DownloadSearch(downloadFilter) { downloadFilter = it }
                val epoch = sessionEpoch
                val policy = PoolReadingPolicy(safe, rules, prefs.blockAuthors, offlineOnly = true,
                    revokedIds = revokedIds, deniedIds = deniedIds, siteAccessDenied = waiting)
                DownloadsScreen(
                    site = site,
                    downloadCoordinator = downloads,
                    filter = downloadFilter,
                    policy = policy,
                    accessCurrent = {
                        // Permission results and I/O may resume before the next composition.
                        val live = siteSession.preferences.state.value
                        siteSession.epoch.get() == epoch && live.filterReady && siteSession.isEffectiveSafe() == policy.safe &&
                            live.value.blocked == prefs.blocked && live.value.blockAuthors == policy.blockAuthors &&
                            siteSession.postCache.revokedIds.value == policy.revokedIds &&
                            siteSession.poolCoordinator.deniedIds.value == policy.deniedIds
                    },
                    snackbar = pageSnacks,
                    preferenceStatus = preferenceStatus,
                    onOpenDetails = ::openDownloadDetails,
                    onOpenPool = { poolId, postId -> navigator.openPoolReader(poolId, postId, offlineOnly = true) },
                    readingProgress = readingProgress,
                    noteActions = DownloadNoteActions(
                        refreshPost = { record -> downloads.refreshOfflineNotesSingle(site, record.postId) },
                        refreshPool = { key -> downloads.refreshOfflineNotesPool(site, key.poolId) },
                        loadOfflineNotes = { postId -> session.offlineNotesRepository.load(postId)?.notes },
                        showNotes = appSettings.showNotes,
                        onToggleShowNotes = settingsStore::setShowNotes,
                    ),
                )
            } else {
                if (browse) DiscoveryFilters(
                    feed.sort,
                    feed.rankingPeriod,
                    selectSort = { sort ->
                        if (sort != feed.sort) {
                            feedGrid.reset()
                            browseVm.setSort(sort)
                        }
                    },
                    selectPeriod = { period ->
                        if (period != feed.rankingPeriod) {
                            feedGrid.reset()
                            browseVm.setRankingPeriod(period)
                        }
                    },
                )
                if (popularPage) PopularCalendar(board.period, popularVm::load)
                if (remotePage && account.signedIn && !waiting) {
                    FavoriteSearch(site, safe, favoriteFilter, favoritesVm::setFilter)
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
                        login = { rawUser, rawKey ->
                            val username = rawUser.trim()
                            val key = rawKey.trim()
                            if (username.isEmpty() || key.isEmpty()) {
                                siteSession.account.value = siteSession.account.value.copy(error = R.string.missing_login)
                            } else {
                                val loginEpoch = siteSession.epoch.get()
                                siteSession.account.value = siteSession.account.value.copy(busy = true, error = null)
                                scope.launch {
                                    try {
                                        siteSession.signIn(username, key, session.credentialStore::save)
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        if (loginEpoch != siteSession.epoch.get()) return@launch
                                        siteSession.account.value = siteSession.account.value.copy(
                                            busy = false,
                                            error = net.exyz.app.state.userMessage(e),
                                        )
                                    }
                                }
                            }
                        },
                        logout = {
                            session.credentialStore.clear()
                            siteSession.switchAccount(net.exyz.app.data.Credentials.ANONYMOUS)
                        },
                        setSafeOnly = { enabled ->
                            settingsStore.edit { s -> s.updateContent(site) { it.copy(safeOnly = enabled) } }
                            siteSession.safeOnly.value = enabled
                        },
                        tagDisplay,
                        updateTags = { display ->
                            settingsStore.edit { s -> s.updateContent(site) { it.copy(tagDisplay = display) } }
                        },
                        mediaPreferences,
                        updateMediaPreferences = { prefs ->
                            settingsStore.edit { it.copy(mediaPreferences = prefs) }
                        },
                        appSettings.downloadPreferences,
                        { next -> scope.launch(Dispatchers.IO) { downloads.updateSettings(next) } },
                        appSettings.themeMode,
                        settingsStore::setThemeMode,
                        appSettings.demoTheme,
                        settingsStore::setDemoTheme,
                        appSettings.bottomBarBlur,
                        settingsStore::setBottomBarBlur,
                        appSettings.showBottomBar,
                        settingsStore::setShowBottomBar,
                        appSettings.bottomBarShowLabels,
                        settingsStore::setBottomBarShowLabels,
                        cornerRadiusScale,
                        { scale -> settingsStore.setCornerRadiusScale(net.exyz.app.model.normalizeCornerRadiusScale(scale)) },
                        siteSession.preferences,
                        galleryDisplays = displays,
                        galleryPage = settingsPage,
                        openGalleryPage = { next ->
                            if (next == null) navigator.pop() else navigator.openGalleryDisplaySettings(next)
                        },
                        updateGlobalGalleryDisplay = { d -> settingsStore.edit { it.copy(galleryDisplay = d.normalized()) } },
                        saveGalleryPageDisplay = { p, g, e ->
                            val ng = g.normalized()
                            val ne = e.copy(custom = e.custom?.normalized()).let {
                                if (!it.useGlobal && it.custom == null) it.copy(custom = ng) else it
                            }
                            settingsStore.edit { s ->
                                val nextMap = if (ne == net.exyz.app.model.GalleryPageDisplay()) s.galleryPageDisplays - p
                                else s.galleryPageDisplays + (p to ne)
                                s.copy(galleryDisplay = ng, galleryPageDisplays = nextMap)
                            }
                        },
                        checkOnStartup = appSettings.checkUpdatesOnStartup,
                        setCheckOnStartup = updates::setCheckOnStartup,
                        about = { navigator.openAbout() },
                        site = site,
                        recordBrowsingHistory = appSettings.recordBrowsingHistory,
                        setRecordBrowsingHistory = libraryVm::setRecordBrowsingHistory,
                        historyPosts = historyPosts,
                        hasHistory = browsingHistory.isNotEmpty(),
                        onRemoveHistory = libraryVm::removeBrowsingHistory,
                        onClearBrowsingHistory = libraryVm::clearBrowsingHistory,
                        backupActions = backupActions,
                        onSignIn = navigator::openLogin,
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
                        showStats = showStats,
                        pendingFavorites = account.pendingFavoriteIds,
                        onToggleRecording = libraryVm::setRecordBrowsingHistory,
                        onRemove = libraryVm::removeBrowsingHistory,
                        onClear = libraryVm::clearBrowsingHistory,
                        preferenceStatus = preferenceStatus.takeIf { waiting },
                        onOpen = {
                            siteSession.postCache.put(it)
                            historyDetailOrder = visiblePosts.map { post -> post.id }
                            navigator.openPost(it.id, PostDetailSource.HISTORY)
                        },
                        onBookmark = libraryVm::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        onFavorite = { if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin() },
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
                        showStats = showStats,
                        pendingFavorites = account.pendingFavoriteIds,
                        onSelectArtist = subscriptionsVm::selectArtist,
                        onRefresh = { subscriptionsVm.refresh(keepContent = true) },
                        onLoadMore = subscriptionsVm::loadMore,
                        onRetry = subscriptionsVm::retry,
                        onOpen = {
                            subscriptionsVm.markPostOpened(it)
                            siteSession.postCache.put(it)
                            navigator.openPost(it.id, PostDetailSource.SUBSCRIPTIONS)
                        },
                        onBookmark = libraryVm::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        onFavorite = { if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin() },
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
                            remotePage -> favoritesState.loading
                            else -> false
                        },
                        page = if (hasGallery) galleryState.page else favoritesState.page,
                        ranked = popularPage || (browse && feed.sort == SortMode.TOP_SCORE),
                        discoverySort = if (browse) feed.sort else null,
                        rankingPeriod = if (browse && feed.sort == SortMode.TOP_SCORE) feed.rankingPeriod else null,
                        hasMore = when {
                            hasGallery -> !galleryState.endReached
                            remotePage -> !favoritesState.endReached
                            else -> false
                        },
                        error = when {
                            popularPage -> board.error
                            hasGallery -> galleryState.error
                            remotePage -> favoritesState.error
                            else -> null
                        },
                        refreshError = when {
                            popularPage -> board.error != null
                            hasGallery -> galleryState.refreshFailed
                            remotePage -> favoritesState.refreshFailed
                            else -> false
                        },
                        empty = when {
                            popularPage -> R.string.popular_empty
                            searchPage -> R.string.empty_search
                            browse -> R.string.empty_discovery
                            remotePage -> R.string.empty_favorites
                            else -> R.string.empty_bookmarks
                        },
                        more = { if (hasGallery) gallery.loadMore() else favoritesVm.loadMore() },
                        previousPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> gallery::previousPage
                            remotePage -> favoritesVm::previousPage
                            else -> null
                        },
                        goToPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> gallery::goToPage
                            remotePage -> favoritesVm::goToPage
                            else -> null
                        },
                        pageChanging = if (hasGallery) galleryState.loadingMore else remotePage && favoritesState.loadingMore,
                        refresh = refresh,
                        open = {
                            siteSession.postCache.put(it)
                            navigator.openPost(it.id, PostDetailSource.from(target))
                        },
                        bookmark = libraryVm::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        pendingFavorites = account.pendingFavoriteIds,
                        showStats = showStats,
                        filtered = visiblePosts.size < rawPosts.size || (visiblePosts.isEmpty() && when {
                            hasGallery -> galleryState.page > 0 && !galleryState.endReached
                            remotePage -> favoritesState.page > 0 && !favoritesState.endReached
                            else -> false
                        }),
                        favorite = {
                            when {
                                !account.signedIn -> navigator.openLogin()
                                remotePage -> favoritesVm.toggleFavorite(it)
                                else -> siteSession.toggleFavorite(it)
                            }
                        },
                        toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
                        reserveBottomBar = barOnPage,
                        bottomBarHeight = bottomBarHeight,
                    )
                }
            }
        }

        val snackbar: @Composable () -> Unit = { key(pageSnacks) { SnackbarHost(pageSnacks) } }
        if (searchPage && entrySearchVm != null) {
            LaunchedEffect(searchStateValue.loading, searchStateValue.query, searchStateValue.filters, searchStateValue.page) {
                if (searchStateValue.loading) searchGrid.reset()
                else if (searchDisplay.paginated && searchStateValue.page > 0) {
                    searchGrid.animateScrollToTop(searchDisplay.layoutMode)
                }
            }
            DisposableEffect(entrySearchVm) {
                onDispose { entrySearchVm.dismissSuggestions() }
            }
            SearchScreen(
                model = entrySearchVm,
                searchState = searchStateValue,
                adaptiveLayout = adaptiveLayout,
                safeOnly = safe,
                openMenu = openMenu,
                showMenu = !useRail,
                display = targetDisplay,
                useGlobal = targetUseGlobal,
                updateDisplay = targetUpdateDisplay,
                updateUseGlobal = targetUpdateUseGlobal,
                onSearchSubmit = { raw ->
                    val normalized = normalizeSearchQuery(raw)
                    searchSidePaneVisible = normalized.isEmpty()
                    if (normalized == normalizeSearchQuery(searchStateValue.query)) {
                        entrySearchVm.submit(normalized, searchStateValue.filters)
                    } else {
                        navigator.openSearch(normalized, searchStateValue.filters)
                    }
                },
                onFiltersSubmit = { query, filters ->
                    val normalized = normalizeSearchQuery(query)
                    if (normalized == normalizeSearchQuery(searchStateValue.query)) {
                        entrySearchVm.submit(normalized, filters)
                    } else {
                        navigator.openSearch(normalized, filters)
                    }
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
                                    today = if (popularPage) ({ popularVm.load(PopularPeriod(scale = board.period.scale)) }) else null,
                                    refresh = refresh,
                                    manageSubscriptions = if (target == Destination.Subscriptions) {
                                        { manageSubscriptions = true }
                                    } else {
                                        null
                                    },
                                    markSubscriptionsRead = if (target == Destination.Subscriptions && subscriptionUnread.totalNewPosts > 0) {
                                        subscriptionsVm::markAllRead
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
                            today = if (popularPage) ({ popularVm.load(PopularPeriod(scale = board.period.scale)) }) else null,
                            refresh = refresh,
                            manageSubscriptions = if (target == Destination.Subscriptions) {
                                { manageSubscriptions = true }
                            } else {
                                null
                            },
                            markSubscriptionsRead = if (target == Destination.Subscriptions && subscriptionUnread.totalNewPosts > 0) {
                                subscriptionsVm::markAllRead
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
    val mediaScope = remember(siteSession, sessionEpoch) { MediaCacheScope(site, siteSession.credentials.get()) }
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
                                shell(Destination.Browse, null, null, null)
                            }
                            entry<AppRoute.Search>(clazzContentKey = { it.entryId }, metadata = destinationMetadata(Destination.Search)) { route ->
                                val entrySearchVm: FeedViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            FeedViewModel(
                                                siteSession,
                                                settingsStore,
                                                page = GalleryPage.SEARCH,
                                                initialActive = navigator.isSearchEntryActive(route.entryId),
                                            ).also { vm ->
                                                val initialQuery = normalizeSearchQuery(route.query)
                                                if (initialQuery.isNotEmpty() || route.filters.isNotEmpty()) vm.submit(initialQuery, route.filters)
                                                activeSearch.track(route.entryId, vm)
                                            }
                                        }
                                    },
                                )
                                LaunchedEffect(entrySearchVm, navigator) {
                                    entrySearchVm.state.collect { state ->
                                        navigator.updateSearch(route.entryId, state.query, state.filters)
                                    }
                                }
                                shell(Destination.Search, null, null, entrySearchVm)
                            }
                            entry<AppRoute.Popular>(metadata = destinationMetadata(Destination.Popular)) {
                                shell(Destination.Popular, null, null, null)
                            }
                            entry<AppRoute.Pools>(metadata = destinationMetadata(Destination.Pools)) {
                                shell(Destination.Pools, null, null, null)
                            }
                            entry<AppRoute.Subscriptions>(metadata = destinationMetadata(Destination.Subscriptions)) {
                                shell(Destination.Subscriptions, null, null, null)
                            }
                            entry<AppRoute.Bookmarks>(metadata = destinationMetadata(Destination.Bookmarks)) {
                                shell(Destination.Bookmarks, null, null, null)
                            }
                            entry<AppRoute.History>(metadata = destinationMetadata(Destination.History)) {
                                shell(Destination.History, null, null, null)
                            }
                            entry<AppRoute.Favorites>(metadata = destinationMetadata(Destination.Favorites)) {
                                shell(Destination.Favorites, null, null, null)
                            }
                            entry<AppRoute.Downloads>(metadata = destinationMetadata(Destination.Downloads)) {
                                key(site, sessionEpoch) { shell(Destination.Downloads, null, null, null) }
                            }
                            entry<AppRoute.Account>(metadata = destinationMetadata(Destination.Account)) {
                                shell(Destination.Account, null, null, null)
                            }
                            entry<AppRoute.Login>(metadata = destinationMetadata(Destination.Login)) {
                                shell(Destination.Login, null, null, null)
                            }
                            entry<AppRoute.Settings> { route ->
                                shell(Destination.Account, route.section, null, null)
                            }
                            entry<AppRoute.GalleryDisplaySettings> { route ->
                                shell(Destination.Account, SettingsSection.Gallery, route.page, null)
                            }
                            entry<AppRoute.About> {
                                AboutScreen(updates) { navigator.pop() }
                            }
                            entry<AppRoute.UserProfile> { route ->
                                val profileVm: UserProfileViewModel = viewModel(
                                    factory = viewModelFactory { initializer { UserProfileViewModel(siteSession, route.userId) } },
                                )
                                val profileState by profileVm.state.collectAsStateWithLifecycle()
                                val uploadsVm: ProfileUploadsViewModel = viewModel(
                                    factory = viewModelFactory { initializer { ProfileUploadsViewModel(siteSession, route.userId, settingsStore) } },
                                )
                                val favoritesVm: ProfileUploadsViewModel = viewModel(
                                    key = "profile-favorites",
                                    factory = viewModelFactory { initializer { ProfileUploadsViewModel(siteSession, route.userId, settingsStore, publicFavorites = true) } },
                                )
                                val uploads by uploadsVm.state.collectAsStateWithLifecycle()
                                val favorites by favoritesVm.state.collectAsStateWithLifecycle()
                                val favoriteOverrides by siteSession.favoriteOverrides.collectAsStateWithLifecycle()
                                fun visible(posts: List<Post>, vm: ProfileUploadsViewModel) = if (waiting) emptyList() else posts.filter {
                                    vm.permits(it, safe, rules, prefs.blockAuthors)
                                }.withFavoriteOverrides(favoriteOverrides)
                                val visibleUploads = visible(uploads.posts, uploadsVm)
                                val visibleFavorites = visible(favorites.posts, favoritesVm)
                                val uploadGrid = rememberPostGridScrollStates()
                                val favoriteGrid = rememberPostGridScrollStates()
                                var profileTab by rememberSaveable(route.entryId) { mutableStateOf(ProfileTab.UPLOADS) }
                                LaunchedEffect(route.entryId, uploadsVm, favoritesVm) {
                                    profileUploads[route.entryId to ProfileTab.UPLOADS] = uploadsVm
                                    profileUploads[route.entryId to ProfileTab.FAVORITES] = favoritesVm
                                }
                                @Composable
                                fun grid(tab: ProfileTab) {
                                    val favoritesTab = tab == ProfileTab.FAVORITES
                                    ProfileGrid(
                                        vm = if (favoritesTab) favoritesVm else uploadsVm,
                                        state = if (favoritesTab) favorites else uploads,
                                        posts = if (favoritesTab) visibleFavorites else visibleUploads,
                                        scroll = if (favoritesTab) favoriteGrid else uploadGrid,
                                        display = displays.global, tab = tab, favoriteCount = profileState.profile?.favoriteCount,
                                        waiting = waiting, saved = savedIds, pendingFavorites = account.pendingFavoriteIds,
                                        showStats = showStats, login = navigator::openLogin,
                                        open = { navigator.openPost(it.id, PostDetailSource.PROFILE, tab) },
                                        bookmark = libraryVm::toggleBookmark, chooseBookmarkFolder = { bookmarkPickerPost = it },
                                        favorite = { if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin() },
                                    )
                                }
                                UserProfileScreen(
                                    profileState, route.displayName, site,
                                    back = { navigator.pop() }, retry = profileVm::reload, login = navigator::openLogin,
                                    tab = profileTab, selectTab = { profileTab = it },
                                    favorites = { grid(ProfileTab.FAVORITES) }, uploads = { grid(ProfileTab.UPLOADS) },
                                )
                            }
                            entry<AppRoute.PostDetail> { route ->
                                val uploadOwner = navigator.uploadOwner(route)
                                val detailVm: PostDetailViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            PostDetailViewModel(
                                                siteSession = siteSession,
                                                postId = route.postId,
                                                fromDownload = route.source == PostDetailSource.DOWNLOADS,
                                                uploadOwner = uploadOwner,
                                                commentGateway = session.commentGateway,
                                                offlineNotesResolver = offlineNotesResolver,
                                                localPostLookup = { id ->
                                                    val bookmark = if (route.source == PostDetailSource.DOWNLOADS) null
                                                        else session.libraries.bookmarks.findBookmark(id)
                                                    bookmark ?: downloads.loadRecord(id, site)?.takeIf {
                                                        downloads.localRecord(id, site) != null && siteSession.canReadOffline(it)
                                                    }?.toLocalPost()?.copy(original = "")
                                                },
                                            )
                                        }
                                    },
                                )
                                val detailState by detailVm.state.collectAsStateWithLifecycle()
                                val originDest = route.source.toDestination()
                                val profileOrigin = route.profileEntryId?.let { profileUploads[it to route.profileTab] }
                                val profilePosts = profileOrigin?.state?.collectAsStateWithLifecycle()?.value?.posts.orEmpty()
                                LaunchedEffect(profileOrigin, detailState.post, detailState.error) {
                                    if (detailState.post != null || detailState.error == R.string.denied ||
                                        detailState.error == R.string.not_found) {
                                        profileOrigin?.applyDetail(route.postId, detailState.post)
                                    }
                                }
                                val originPosts = if (route.source == PostDetailSource.PROFILE) {
                                    if (waiting || profileOrigin == null) emptyList() else profilePosts.filter {
                                        profileOrigin.permits(it, safe, rules, prefs.blockAuthors)
                                    }
                                } else visiblePostsFor(originDest)
                                val targetPost = detailState.post?.takeIf {
                                    !waiting && it.site == site && it.id !in revokedIds &&
                                        it.passesContentFilter(safe, rules, prefs.blockAuthors, uploadOwner) &&
                                        (route.source != PostDetailSource.DOWNLOADS || it.id !in deniedIds &&
                                            downloadRecords[downloadKey(it)]?.passesContentFilter(safe, rules, prefs.blockAuthors) == true)
                                }
                                // A pending open expires when the entry is covered, restored or re-filtered.
                                var entered by rememberSaveable(route) { mutableStateOf(false) }
                                var opening by remember(route, currentRoute, waiting, safe, rules, prefs.blockAuthors) {
                                    mutableStateOf(!entered && !waiting && currentRoute == route)
                                }
                                LaunchedEffect(route) { entered = true }
                                LaunchedEffect(targetPost?.site, targetPost?.id, currentRoute) {
                                    if (opening && targetPost != null && currentRoute.visiblePostId() == targetPost.id) {
                                        opening = false
                                        libraryVm.recordBrowsingHistory(targetPost)
                                    }
                                }
                                val commentsThread = detailVm.comments
                                if (targetPost != null && commentsThread != null) {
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
                                        openProfile = { id, name -> navigator.openUserProfile(id, name) },
                                        downloads = downloads,
                                        canReadOffline = siteSession::canReadOffline,
                                        defaultDownloadLocation = appSettings.downloadPreferences.location,
                                        playbackVolume = appSettings.playbackVolume,
                                        playbackLoop = appSettings.playbackLoop,
                                        wideLayout = adaptiveLayout.useArtworkTwoPaneLayout,
                                        saved = targetPost.id in savedIds,
                                        favoritePending = targetPost.id in account.pendingFavoriteIds,
                                        thread = commentsThread,
                                        signedIn = account.signedIn,
                                        vote = detailState.vote,
                                        onVote = detailVm::vote,
                                        retryVote = detailVm::retryVote,
                                        login = { navigator.openLogin() },
                                        snacks = snacks,
                                        back = { navigator.pop() },
                                        bookmark = { libraryVm.toggleBookmark(targetPost) },
                                        chooseBookmarkFolder = { bookmarkPickerPost = targetPost },
                                        favorite = {
                                            if (account.signedIn) detailVm.toggleFavorite() else navigator.openLogin()
                                        },
                                        search = ::submitSearch,
                                        query = if (route.source == PostDetailSource.SEARCH) navigator.activeSearchQuery() else "",
                                        tagDisplay = tagDisplay,
                                        mediaPreferences = mediaPreferences,
                                        preferences = fullPrefs,
                                        blockAuthors = prefs.blockAuthors,
                                        cachedFilter = prefState.isCachedFilter,
                                        cachedFilterRefreshing = prefState.loading,
                                        cachedFilterError = prefState.error,
                                        cachedFilterRetryAfterMs = prefState.retryAfterMs,
                                        onRefreshPreferences = siteSession.preferences::refresh,
                                        rules = rules,
                                        updateTags = { display ->
                                            settingsStore.edit { s -> s.updateContent(site) { it.copy(tagDisplay = display) } }
                                        },
                                        loadCounts = siteSession::tagCounts,
                                        safe = safe,
                                        accountName = account.username,
                                        loadRelated = { q -> poolPosts(if (safe) "$q rating:s" else q) },
                                        loadPool = ::artworkPool,
                                        noteCache = siteSession.notesCache,
                                        loadNotes = { post -> siteSession.galleryGateway.notes(post.id, siteSession.credentials.get()) },
                                        loadOfflineNotes = { post -> offlineNotesResolver.loadOffline(post) },
                                        onRefreshNotes = { postId -> downloads.refreshOfflineNotesSingle(site, postId) },
                                        showNotes = appSettings.showNotes,
                                        setShowNotes = settingsStore::setShowNotes,
                                        onPoolPageSettled = libraryVm::recordPoolReadingProgress,
                                        openRelated = { related ->
                                            siteSession.postCache.put(related)
                                            navigator.openRelatedPost(related.id)
                                        },
                                        previousPost = previousPost,
                                        nextPost = nextPost,
                                        openPost = open@{ neighbor ->
                                            if (route.source == PostDetailSource.PROFILE && neighbor.id in siteSession.postCache.revokedIds.value) return@open
                                            siteSession.postCache.put(neighbor)
                                            navigator.replaceTopPost(neighbor.id)
                                            if (route.source == PostDetailSource.SUBSCRIPTIONS) {
                                                subscriptionsVm.markPostOpened(neighbor)
                                            }
                                        },
                                        subscribedArtists = subscribedArtists,
                                        onToggleArtistSubscription = { tag ->
                                            if (tag in subscribedArtists) subscriptionsVm.unsubscribeArtist(tag)
                                            else subscriptionsVm.subscribeArtist(tag)
                                        },
                                        bookmarkedPoolIds = bookmarkedPoolIds,
                                        onTogglePoolBookmark = { libraryVm.togglePoolBookmark(it) },
                                        onOpenPoolReader = { poolId, startPostId ->
                                            siteSession.poolCoordinator.clearOrderSnapshot(poolId)
                                            navigator.openPoolReader(poolId, startPostId)
                                        },
                                    )
                                } else {
                                    val retryAfter = if (waiting) prefState.retryAfterMs else detailState.vote.problem?.retryAfterMs ?: 0L
                                    RouteFallbackScreen(
                                        loading = if (waiting) prefState.error == null && prefState.loading else detailState.loading ||
                                            (detailState.post == null && detailState.error == null),
                                        errorText = when {
                                            retryAfter > 0 -> stringResource(R.string.vote_wait, 1 + (retryAfter - 1) / 1000)
                                            waiting -> stringResource(prefState.error ?: R.string.network_error)
                                            else -> stringResource(detailState.error ?: R.string.download_details_failed)
                                        },
                                        onBack = { navigator.pop() },
                                        onRetry = when {
                                            retryAfter > 0 -> null
                                            waiting -> siteSession.preferences::refresh
                                            else -> ({
                                                opening = true
                                                detailVm.retry()
                                            })
                                        },
                                        onLogin = if ((if (waiting) prefState.error else detailState.error).isActionableAccountError())
                                            navigator::openLogin else null,
                                    )
                                }
                            }
                            entry<AppRoute.PoolDetail> { route ->
                                if (waiting) {
                                    preferenceStatus()
                                    return@entry
                                }
                                val poolDetailVm: PoolDetailViewModel = viewModel(
                                    factory = viewModelFactory {
                                        initializer {
                                            PoolDetailViewModel(
                                                siteSession = siteSession,
                                                poolId = route.poolId,
                                                poolBookmarkRepository = session.libraries.poolBookmarks,
                                                downloads = downloads,
                                            )
                                        }
                                    },
                                )
                                val poolDetailState by poolDetailVm.state.collectAsStateWithLifecycle()
                                val orderRefreshFailed by poolDetailVm.orderRefreshFailed.collectAsStateWithLifecycle()
                                val detail = poolDetailState.pool
                                if (detail != null) {
                                    val fallback = !detail.orderKnown && orderRefreshFailed && downloadsReady
                                    val localRecords = remember(fallback, detail.id, downloadRecords, site) {
                                        if (fallback) downloadedPoolRecords(downloadRecords.values, site, detail.id)
                                            .takeIf { it.isNotEmpty() } else null
                                    }
                                    val useLocal = localRecords != null
                                    val local = rememberOfflinePoolPages(localRecords, safe, rules, prefs.blockAuthors, downloads::displayUri)
                                    LaunchedEffect(local.posts, site, detail) {
                                        if (useLocal && !local.loading && poolDetailVm.detailController.state.value.pool == detail) {
                                            poolDetailVm.detailController.open(detail, site, localPosts = local.posts)
                                        }
                                    }
                                    LaunchedEffect(detail, safe, rules, waiting, useLocal) {
                                        if (!useLocal && !waiting && detail.orderKnown) {
                                            session.libraries.poolBookmarks.refresh(detail, null, null, updateCover = false)
                                        }
                                    }
                                    PoolDetailScreen(
                                        pool = detail,
                                        site = site,
                                        openProfile = { id, name -> navigator.openUserProfile(id, name) },
                                        controller = poolDetailVm.detailController,
                                        downloadAction = poolDownloadAction,
                                        saved = savedIds,
                                        display = displays.global,
                                        showStats = showStats,
                                        safe = safe,
                                        rules = rules,
                                        blockAuthors = prefs.blockAuthors,
                                        pendingFavorites = account.pendingFavoriteIds,
                                        back = { navigator.pop() },
                                        openPost = { tapped ->
                                            navigator.openPoolReader(detail.id, tapped.id, offlineOnly = useLocal)
                                        },
                                        onStartReading = { startPostId ->
                                            navigator.openPoolReader(detail.id, startPostId, offlineOnly = useLocal)
                                        },
                                        poolBookmarked = detail.id in bookmarkedPoolIds,
                                        onTogglePoolBookmark = { libraryVm.togglePoolBookmark(detail) },
                                        localPosts = local.posts,
                                        localPagesFiltered = local.allFiltered,
                                        localPositions = local.positions,
                                        localDisplayUris = local.displayUris,
                                        loadingPool = poolDetailState.loading || local.loading,
                                        orderError = poolDetailState.error,
                                        retryOrder = poolDetailVm::retry,
                                        readingProgress = readingProgress[detail.id],
                                        progressReady = progressItems != null,
                                        bookmark = libraryVm::toggleBookmark,
                                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                                        favorite = {
                                            if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin()
                                        },
                                        manageController = false,
                                    )
                                } else {
                                    RouteFallbackScreen(
                                        loading = poolDetailState.loading || poolDetailState.error == null,
                                        errorText = stringResource(poolDetailState.error ?: R.string.network_error),
                                        onBack = { navigator.pop() },
                                    )
                                }
                            }
                            entry<AppRoute.PoolReader> { route ->
                                // The preference gate can discard the reader subtree while the route stays open.
                                val entered = rememberSaveable(route) { mutableStateOf(false) }
                                ReaderPreferenceGate(prefState, siteSession.preferences::refresh, route.offlineOnly, login = navigator::openLogin) {
                                    if (route.offlineOnly && !downloadsReady) {
                                        RouteFallbackScreen(
                                            loading = true,
                                            errorText = stringResource(R.string.network_error),
                                            onBack = { navigator.pop() },
                                        )
                                        return@ReaderPreferenceGate
                                    }
                                    val displayedRevocations = revokedIds
                                    val displayedDenials = deniedIds
                                    val epoch = remember(route) { sessionEpoch }
                                    val readerScope = rememberCoroutineScope()
                                    val coordinator = siteSession.poolCoordinator
                                    val cache = remember(route, epoch) {
                                        ArtworkConnectionsCache(readerScope) { siteSession.epoch.get() == epoch }
                                    }
                                    var version by remember(cache) {
                                        mutableStateOf(if (route.offlineOnly) null else coordinator.restoreVisit(route.poolId) { pool, batches ->
                                            cache.pools.prime(pool.id, pool.toArtworkPool())
                                            batches.forEach { (ids, batch) -> cache.poolBatches.prime(ids, batch) }
                                        })
                                    }
                                    ArtworkPoolReader(
                                        site = site,
                                        poolId = route.poolId,
                                        currentPost = route.startPostId,
                                        entered = entered,
                                        policy = PoolReadingPolicy(safe, rules, prefs.blockAuthors,
                                            offlineOnly = route.offlineOnly, revokedIds = revokedIds, deniedIds = deniedIds),
                                        cachedFilter = prefState.isCachedFilter,
                                        cachedFilterRefreshing = prefState.loading,
                                        cachedFilterError = prefState.error,
                                        cachedFilterRetryAfterMs = prefState.retryAfterMs,
                                        onRefreshPreferences = siteSession.preferences::refresh,
                                        media = mediaPreferences,
                                        cache = cache,
                                        noteCache = siteSession.notesCache,
                                        loadPool = { id ->
                                            val pool = siteSession.loadPool(id, epoch)
                                            if (pool.orderKnown) version = coordinator.freezeOrderSnapshot(pool, forceRefresh = true).orderVersion
                                            pool.toArtworkPool()
                                        },
                                        loadNotes = { post -> siteSession.galleryGateway.notes(post.id, siteSession.credentials.get()) },
                                        loadOfflineNotes = { post -> offlineNotesResolver.loadOffline(post) },
                                        onRefreshNotes = { postId -> downloads.refreshOfflineNotesSingle(site, postId) },
                                        showNotes = appSettings.showNotes,
                                        onToggleShowNotes = settingsStore::setShowNotes,
                                        sessionEpoch = epoch,
                                        orderVersion = version ?: 0L,
                                        policyCurrent = {
                                            val live = siteSession.preferences.state.value
                                            navigator.current === route && siteSession.epoch.get() == epoch && live.filterReady &&
                                                (version == null || siteSession.poolCoordinator.currentOrderVersion(route.poolId) == version) &&
                                                (settingsStore.settings.value.contentFor(site).safeOnly || live.value.safe) == safe &&
                                                live.value.blocked == prefs.blocked && live.value.blockAuthors == prefs.blockAuthors &&
                                                siteSession.postCache.revokedIds.value == displayedRevocations &&
                                                siteSession.poolCoordinator.deniedIds.value == displayedDenials
                                        },
                                        loadBatch = { ids -> coordinator.loadPosts(ids, route.poolId, version, epoch) },
                                        confirmSinglePost = { id -> siteSession.poolCoordinator.confirmSinglePost(id, epoch, route.poolId, version) },
                                        onPageSettled = libraryVm::recordPoolReadingProgress,
                                        loadProgress = session.libraries.readingProgress::load,
                                        knownPoolPostCount = poolBookmarks.firstOrNull { it.poolId == route.poolId }?.postCount,
                                        close = { navigator.pop() },
                                        poolBookmarked = route.poolId in bookmarkedPoolIds,
                                        onTogglePoolBookmark = { libraryVm.togglePoolBookmark(it) },
                                        downloadRecords = downloads.records,
                                        resolveDisplayUri = downloads::displayUri,
                                    )
                                }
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
            createFolder = libraryVm::createBookmarkFolder,
            choose = { libraryVm.assignBookmarkToFolder(picked, it) },
        )
    }
    if (manageSubscriptions) {
        ManageSubscriptionsSheet(
            site = site,
            subscriptions = subscriptions.map { it.artistTag },
            suggestions = artistSuggestions,
            suggestionsLoading = artistSuggestionsLoading,
            onArtistPrefixChange = subscriptionsVm::suggestArtists,
            onSubscribe = subscriptionsVm::subscribeArtist,
            onUnsubscribe = subscriptionsVm::unsubscribeArtist,
            onDismiss = {
                manageSubscriptions = false
                subscriptionsVm.clearArtistSuggestions()
            },
        )
    }
    val activeStartupRelease = startupNotice
    if (activeStartupRelease != null && !isAbout) {
        val downloadContinuesHint = stringResource(R.string.update_download_continues_in_about)
        StartupUpdateSheet(
            status = updateStatus,
            lastCheckedAtMillis = updateLastCheckedAtMillis,
            rateLimitResetAtMillis = updateRateLimitResetAtMillis,
            permissionDenied = updatePermissionDenied,
            onCheck = updates::checkNow,
            onDownload = updates::startDownload,
            onCancelDownload = updates::cancelDownload,
            onInstallReady = updates::installReady,
            onOpenPermissionSettings = updates::openInstallPermissionSettings,
            onRetry = updates::retry,
            onOpenBrowser = context::openWeb,
            onSkipVersion = { tag ->
                updates.skipVersion(tag)
                if (isStartupSheetDismissedForSkip(startupNotice?.tag, tag)) updates.dismissStartupNotice()
            },
            onLater = updates::dismissStartupNotice,
            onDismiss = {
                val keepTransferHint = isActiveUpdateTransfer(updateStatus)
                updates.dismissStartupNotice()
                if (keepTransferHint) {
                    scope.launch {
                        snacks.showSnackbar(
                            message = downloadContinuesHint,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            },
        )
    }
    BackHandler(enabled = drawer.isOpen || drawer.targetValue == DrawerValue.Open) {
        scope.launch { drawer.close() }
    }
}
