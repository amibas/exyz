package net.exyz.app.ui

import net.exyz.app.ui.navigation.PredictivePage
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.computeSubscriptionUnread
import net.exyz.app.model.Post
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.poolCoverFilterKey
import net.exyz.app.model.toPoolSummary
import net.exyz.app.model.Site
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Blacklist
import net.exyz.app.model.filterByBookmarkFolder
import net.exyz.app.ui.gallery.PopularCalendar
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.PoolDetailController
import net.exyz.app.state.adjacentPosts
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.downloads.DownloadNoteActions
import net.exyz.app.ui.downloads.DownloadsScreen
import net.exyz.app.ui.gallery.BookmarkFolderPicker
import net.exyz.app.ui.gallery.BookmarkPostsContent
import net.exyz.app.ui.gallery.rememberBookmarkPostsState
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.galleryPage
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.gallery.titleRes
import net.exyz.app.ui.history.HistoryScreen
import net.exyz.app.ui.history.visibleHistoryPosts
import net.exyz.app.ui.media.LocalMediaCacheScope
import net.exyz.app.ui.media.MediaCacheScope
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.appBottomBarHeight
import net.exyz.app.ui.navigation.BackdropBlurBox
import net.exyz.app.ui.navigation.backdropBlurSupported
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.ImmersiveUiState
import net.exyz.app.ui.navigation.LocalImmersiveUiState
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.ui.navigation.mainDestinations
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.PostDetailScreen
import net.exyz.app.ui.post.rememberPoolDownloadAction
import net.exyz.app.ui.pools.BookmarksSwitcher
import net.exyz.app.ui.pools.PoolBookmarksScreen
import net.exyz.app.ui.pools.PoolBrowserScreen
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.ui.pools.PoolQuickReadEffect
import net.exyz.app.ui.pools.resolveQuickRead
import net.exyz.app.ui.pools.rememberBookmarkedPoolDetail
import net.exyz.app.ui.pools.rememberOfflinePoolPages
import net.exyz.app.ui.pools.PoolDetailScreen
import net.exyz.app.ui.search.SearchScreen
import net.exyz.app.ui.search.DownloadSearch
import net.exyz.app.ui.search.FavoriteSearch
import net.exyz.app.ui.subscriptions.ManageSubscriptionsSheet
import net.exyz.app.ui.subscriptions.SubscriptionsScreen
import net.exyz.app.state.DownloadFilter

@Composable
internal fun GalleryApp(
    model: GalleryViewModel,
    updates: AppUpdateViewModel,
    backupActions: @Composable () -> Unit,
    selectSite: (Site) -> Unit,
) {
    val site = model.site
    val startupNotice by updates.startupNotice.collectAsStateWithLifecycle()
    val feed by model.discovery.state.collectAsStateWithLifecycle()
    val matches by model.searchResults.state.collectAsStateWithLifecycle()
    val safeOnly by model.safeOnly.collectAsStateWithLifecycle()
    val tagDisplay by model.tagDisplay.collectAsStateWithLifecycle()
    val mediaPreferences by model.mediaPreferences.collectAsStateWithLifecycle()
    val cornerRadiusScale by model.cornerRadiusScale.collectAsStateWithLifecycle()
    val board by model.popular.state.collectAsStateWithLifecycle()
    val displays by model.galleryDisplays.collectAsStateWithLifecycle()
    val popularGrid = rememberPostGridScrollStates()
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
            net.exyz.app.model.SubscriptionUnreadState()
        } else {
            val visibleObserved = observedSubscriptionPosts.values.filter { (!safe || it.rating == "s") && !rules.hides(it) }
            computeSubscriptionUnread(subscriptions, visibleObserved, sessionSeenSubscriptionPosts)
        }
    }
    val browseDisplay = displays.forPage(GalleryPage.BROWSE)
    val searchDisplay = displays.forPage(GalleryPage.SEARCH)
    val favoritesDisplay = displays.forPage(GalleryPage.FAVORITES)
    val subscriptionsDisplay = displays.forPage(GalleryPage.SUBSCRIPTIONS)
    var destination by rememberSaveable { mutableStateOf(Destination.Browse) }
    var bookmarksPools by rememberSaveable(site.id) { mutableStateOf(false) }
    var quickReadBookmark by remember(site, account.username) { mutableStateOf<PoolBookmark?>(null) }
    val activePage = destination.galleryPage
    val activeDisplay = activePage?.let(displays::forPage) ?: displays.global
    var primary by rememberSaveable { mutableStateOf(Destination.Browse) }
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var galleryPage by rememberSaveable { mutableStateOf<GalleryPage?>(null) }
    var searchSidePaneVisible by rememberSaveable { mutableStateOf(true) }
    val searchHistory = remember(account.username) { mutableStateListOf<SearchHistoryEntry>() }
    var pendingSearchRestore by remember(account.username) { mutableStateOf<SearchHistoryEntry?>(null) }
    var searchRestoreToken by remember { mutableIntStateOf(0) }
    var transitionForward by remember { mutableStateOf(true) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val windowSize = LocalWindowInfo.current.containerDpSize
    val adaptiveLayout = remember(windowSize) { AdaptiveLayout(windowSize) }
    val useRail = adaptiveLayout.useNavigationRail
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { model.downloads.initialize() }
    }
    val hasActiveDownloads = downloadRecords.values.any { it.state == DownloadState.DOWNLOADING }
    LifecycleResumeEffect(hasActiveDownloads) {
        val job = scope.launch(Dispatchers.IO) {
            model.downloads.sync()
            if (hasActiveDownloads) {
                while (isActive) {
                    delay(450)
                    model.downloads.sync(activeOnly = true)
                    if (model.downloads.records.value.values.none { it.state == DownloadState.DOWNLOADING }) break
                }
            }
        }
        onPauseOrDispose { job.cancel() }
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
    var about by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable(site.id, account.username) { mutableStateOf<Long?>(null) }
    var openedExternal by remember(site.id, account.username) { mutableStateOf<Post?>(null) }
    var historyDetailOrder by remember(site.id, account.username) { mutableStateOf<List<Long>?>(null) }
    var loadingDetails by remember { mutableStateOf(false) }
    val poolNavigation = rememberPoolNavigation(site, account.username)
    var openPoolId by poolNavigation.readerId
    var openPoolStartPost by poolNavigation.startPost
    var openPoolDetail by poolNavigation.detail
    var poolDetailIsSnapshot by poolNavigation.fromSnapshot
    val bookmarkedDetail = openPoolDetail?.takeIf { poolDetailIsSnapshot }
    val (onlinePoolDetail, loadingBookmarkedDetail) = rememberBookmarkedPoolDetail(
        bookmarkedDetail, site, account.username, model::loadBookmarkedPool,
    )
    val poolDetailController = remember(scope, site, account.username) {
        PoolDetailController(scope, loadBatch = { query -> model.poolPosts(query) })
    }
    DisposableEffect(poolDetailController) { onDispose { poolDetailController.close() } }
    LaunchedEffect(openPoolDetail, site) {
        if (openPoolDetail == null) poolDetailController.close()
    }
    val poolCache = remember(scope, site, safe, account.username) { ArtworkConnectionsCache(scope) }
    val poolDownloadAction = rememberPoolDownloadAction(
        loadPool = model::artworkPool,
        loadRelated = model::poolPosts,
        safe = safe,
        rules = rules,
        onPoolStarted = model::scheduleOfflineNotes,
    )
    var relatedStack by remember(account.username, safe) { mutableStateOf(emptyList<Post>()) }
    val feedGrid = rememberPostGridScrollStates()
    val searchGrid = rememberPostGridScrollStates()
    val bookmarksGrid = rememberPostGridScrollStates()
    val historyGrid = rememberPostGridScrollStates()
    val favoritesGrid = rememberPostGridScrollStates()
    val subscriptionsGrid = rememberPostGridScrollStates()
    val popular = destination == Destination.Popular
    val remote = destination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, prefState.ready) {
        if (popular && board.needsLoad && prefState.ready) model.loadPopular(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.reset() }
    LaunchedEffect(destination) {
        if (destination == Destination.Subscriptions) model.ensureSubscriptionsLoaded()
    }
    val login = destination == Destination.Login
    val showAccount = login || destination == Destination.Account || remote && !account.signedIn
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
    val source = sourceFor(destination)
    val posts = remember(destination, source, safe, rules, prefState.ready) {
        when {
            destination == Destination.History -> source
            !prefState.ready -> emptyList()
            else -> source.filter { (!safe || it.rating == "s") && !rules.hides(it) }
        }
    }
    val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }
    val externalPost = openedExternal?.takeIf { prefState.ready && (!safe || it.rating == "s") && !rules.hides(it) }
    val rootPost = opened?.let { id -> posts.find { it.id == id } ?: externalPost?.takeIf { it.id == id } }
    val visibleRelated = remember(relatedStack, safe, rules, waiting) {
        if (waiting) emptyList() else relatedStack.filter { (!safe || it.rating == "s") && !rules.hides(it) }
    }
    val post = rootPost?.let { visibleRelated.lastOrNull() ?: it }
    LaunchedEffect(rootPost?.id, account.username, safe) {
        if (destination == Destination.Bookmarks && rootPost != null && !rootPost.relationshipsKnown) {
            model.restoreTagGroups(rootPost.id)
        }
    }
    fun closePost() {
        transitionForward = false
        val activeRelatedId = visibleRelated.lastOrNull()?.id
        if (activeRelatedId == null) {
            relatedStack = emptyList()
            opened = null
            openedExternal = null
        } else {
            relatedStack = relatedStack.takeWhile { it.id != activeRelatedId }
        }
    }
    fun closePool() {
        openPoolId = null
        openPoolStartPost = null
    }
    fun closePoolDetail() {
        openPoolDetail = null
        poolDetailIsSnapshot = false
    }
    fun openDetail(pool: PoolSummary, fromSnapshot: Boolean = false) {
        quickReadBookmark = null
        transitionForward = true
        relatedStack = emptyList()
        opened = null
        openedExternal = null
        poolDetailIsSnapshot = fromSnapshot
        openPoolDetail = pool
    }
    fun openReader(poolId: Long, startPostId: Long) {
        transitionForward = true
        relatedStack = emptyList()
        opened = null
        openedExternal = null
        openPoolId = poolId
        openPoolStartPost = startPostId
    }
    val snacks = remember { SnackbarHostState() }
    val detailsFailed = stringResource(R.string.download_details_failed)
    fun navigate(target: Destination) {
        val hadOverlay = about || post != null || openPoolId != null || openPoolDetail != null
        transitionForward = if (hadOverlay || target == destination) {
            false
        } else {
            target.ordinal > destination.ordinal
        }
        if (destination == Destination.Search && target != destination) {
            model.dismissSuggestions()
            searchHistory.clear()
        }
        if (destination == Destination.Subscriptions && target != destination) {
            model.onLeaveSubscriptions()
        }
        if (target == Destination.Search) searchSidePaneVisible = true
        if (target in mainDestinations) primary = target
        destination = target
        quickReadBookmark = null
        settingsSection = null
        galleryPage = null
        opened = null
        openedExternal = null
        closePool()
        closePoolDetail()
        relatedStack = emptyList()
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    LaunchedEffect(login, account.signedIn) {
        if (login && account.signedIn) navigate(primary)
    }
    fun recordSearchHistory() {
        val searchActive = destination == Destination.Search && matches.hasSearch
        val detailOpen = opened != null || openedExternal != null
        if (!searchActive && !detailOpen) return
        val (index, offset) = if (searchActive) {
            searchGrid.position(searchDisplay.layoutMode)
        } else {
            0 to 0
        }
        if (searchHistory.size >= 20) searchHistory.removeAt(0)
        searchHistory.add(
            SearchHistoryEntry(
                state = if (searchActive) matches else null,
                scrollIndex = index,
                scrollOffset = offset,
                destination = destination,
                primary = primary,
                opened = opened,
                openedExternal = openedExternal,
                relatedStack = relatedStack,
                sidePaneVisible = searchSidePaneVisible,
            ),
        )
    }
    fun restoreSearch(entry: SearchHistoryEntry) {
        transitionForward = false
        entry.state?.let { state ->
            model.restoreSearch(state)
            pendingSearchRestore = entry
            searchRestoreToken += 1
            searchSidePaneVisible = entry.sidePaneVisible
        }
        primary = entry.primary
        destination = entry.destination
        settingsSection = null
        galleryPage = null
        openPoolId = null
        openPoolStartPost = null
        openPoolDetail = null
        openedExternal = entry.openedExternal
        opened = entry.opened
        relatedStack = entry.relatedStack
    }
    fun search(query: String) {
        recordSearchHistory()
        navigate(Destination.Search)
        transitionForward = true
        model.submitSearch(query)
        searchSidePaneVisible = normalizeSearchQuery(query).isEmpty()
    }
    fun openDownloadDetails(record: DownloadRecord) {
        if (loadingDetails || record.site != site.id || waiting) return
        loadingDetails = true
        scope.launch {
            val details = model.artworkDetails(record.postId)
            loadingDetails = false
            if (details != null) {
                transitionForward = true
                relatedStack = emptyList()
                openedExternal = details
                opened = details.id
            } else {
                snacks.showSnackbar(detailsFailed)
            }
        }
    }
    fun goBack() {
        transitionForward = false
        when {
            about -> about = false
            openPoolId != null -> closePool()
            post != null -> closePost()
            openPoolDetail != null -> closePoolDetail()
            settingsSection != null -> {
                if (galleryPage != null) galleryPage = null else settingsSection = null
            }
            searchHistory.isNotEmpty() && destination == Destination.Search ->
                restoreSearch(searchHistory.removeAt(searchHistory.lastIndex))
            destination != primary -> navigate(primary)
            else -> navigate(Destination.Browse)
        }
    }
    val resources = LocalResources.current
    PoolQuickReadEffect(
        request = quickReadBookmark,
        enabled = !waiting && destination == Destination.Bookmarks && bookmarksPools,
        safe = safe,
        rules = rules,
        resolve = { resolveQuickRead(it, model, poolCache, safe, rules) },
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
    LaunchedEffect(startupNotice, about, updateMessage, downloadLabel) {
        val release = startupNotice ?: return@LaunchedEffect
        if (!about && updateMessage != null) {
            val action = snacks.showSnackbar(updateMessage, downloadLabel, withDismissAction = true,
                duration = SnackbarDuration.Long)
            if (action == SnackbarResult.ActionPerformed) context.openWeb(release.pageUrl)
        }
        updates.dismissStartupNotice()
    }
    LaunchedEffect(account.error, showAccount, remote, post?.id) {
        if (!showAccount && (!remote || post != null)) account.error?.let {
            snacks.showSnackbar(resources.getString(it))
            model.clearAccountError()
        }
    }
    LaunchedEffect(feed.loading, feed.page) {
        if (feed.loading) feedGrid.reset()
        else if (browseDisplay.paginated && feed.page > 0) {
            feedGrid.animateScrollToTop(browseDisplay.layoutMode)
        }
    }
    LaunchedEffect(matches.loading, matches.query, matches.filters, matches.page, searchRestoreToken) {
        val restore = pendingSearchRestore
        if (restore != null) {
            pendingSearchRestore = null
            searchGrid.restorePosition(searchDisplay.layoutMode, restore.scrollIndex, restore.scrollOffset)
            return@LaunchedEffect
        }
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

    val overlay = about || post != null || openPoolId != null || openPoolDetail != null
    val previous = when {
        overlay || settingsSection != null -> destination
        destination != primary -> primary
        else -> Destination.Browse
    }
    var searchDrawerOpen by remember { mutableStateOf(false) }
    val openMenu: () -> Unit = { scope.launch { drawer.open() } }
    val barVisible = !useRail && appSettings.showBottomBar && !overlay &&
        destination != Destination.Account && destination != Destination.Downloads &&
        destination != Destination.Login && !searchDrawerOpen
    var bottomBarHidden by remember { mutableStateOf(false) }
    val activeGridState = when (destination) {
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
    LaunchedEffect(destination, overlay, activeDisplay.layoutMode, activeDisplay.autoHideHeader, settingsSection, bookmarksPools) {
        bottomBarHidden = false
    }
    val showBottomBar = barVisible && !bottomBarHidden
    val shell: @Composable (Destination, SettingsSection?, GalleryPage?, Boolean) -> Unit = {
            target, section, settingsPage, preview ->
        val targetDisplay = target.galleryPage?.let(displays::forPage) ?: displays.global
        val targetUseGlobal = target.galleryPage?.let(displays::usesGlobal) ?: true
        val targetUpdateDisplay: (GalleryDisplaySettings) -> Unit = { updated ->
            val page = target.galleryPage
            if (!preview && page != null) {
                if (targetUseGlobal) model.setGlobalGalleryDisplay(updated)
                else model.setGalleryPageDisplay(page, updated)
            }
        }
        val targetUpdateUseGlobal: (Boolean) -> Unit = { enabled ->
            val page = target.galleryPage
            if (!preview && page != null) model.setGalleryPageUsesGlobal(page, enabled)
        }
        val browse = target == Destination.Browse
        val searchPage = target == Destination.Search
        val popular = target == Destination.Popular
        val hideableHeader = (browse || popular) && section == null
        val headerHidden = hideableHeader && targetDisplay.autoHideHeader && !preview && bottomBarHidden
        val remote = target == Destination.Favorites
        val loginPage = target == Destination.Login
        val accountPage = loginPage || target == Destination.Account || remote && !account.signedIn
        val gallery = if (searchPage) model.searchResults else model.discovery
        val galleryState = if (searchPage) matches else feed
        val hasGallery = browse || searchPage
        val refresh: (() -> Unit)? = when {
            preview -> null
            hasGallery -> gallery::refresh
            popular -> { { model.loadPopular(board.period) } }
            remote && account.signedIn -> model::refreshFavorites
            target == Destination.Subscriptions -> { { model.subscriptionsFeed.refresh(keepContent = true) } }
            target == Destination.Downloads -> { { scope.launch(Dispatchers.IO) { model.downloads.sync() } } }
            else -> null
        }
        val rawPosts = if (target == destination) source else sourceFor(target)
        val visiblePosts = when (target) {
            destination -> posts
            Destination.History -> historyPosts
            else -> remember(rawPosts, safe, rules, prefState.ready) {
                if (!prefState.ready) emptyList() else rawPosts.filter { (!safe || it.rating == "s") && !rules.hides(it) }
            }
        }
        val preferenceStatus: @Composable () -> Unit = {
            if (prefState.loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            else {
                Text(stringResource(prefState.error ?: R.string.network_error), Modifier.padding(16.dp))
                Button(model.preferences::refresh, Modifier.padding(horizontal = 16.dp), shape = appFullShape()) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
        val pageContent: @Composable () -> Unit = {
            if (target == Destination.Bookmarks) {
                BookmarksSwitcher(pools = bookmarksPools) { selected ->
                    if (!preview) {
                        quickReadBookmark = null
                        bookmarksPools = selected
                    }
                }
            }
            if (target == Destination.Bookmarks && bookmarksPools) {
                PoolBookmarksScreen(
                    bookmarks = poolBookmarks,
                    progress = readingProgress,
                    coverFilterKey = coverFilterKey,
                    bottomPadding = PaddingValues(bottom = if (showBottomBar) bottomBarHeight + 16.dp else 16.dp),
                    openingPool = quickReadBookmark?.poolId,
                    onOpenPool = { if (!preview) openDetail(it.toPoolSummary(), fromSnapshot = true) },
                    onQuickRead = { if (!preview) quickReadBookmark = it },
                )
            } else if (target == Destination.Bookmarks) {
                BookmarkPostsContent(
                    state = bookmarkPostsState, folders = bookmarkFolders, assignments = bookmarkAssignments,
                    posts = visiblePosts, contentFiltered = visiblePosts.isEmpty() && rawPosts.isNotEmpty(),
                    grid = bookmarksGrid, display = targetDisplay, showStats = prefs.showStats,
                    pendingFavorites = account.pendingFavoriteIds,
                    open = {
                        transitionForward = true
                        relatedStack = emptyList()
                        opened = it.id
                    },
                    bookmark = model::toggleBookmark,
                    favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                    chooseFolder = { bookmarkPickerPost = it },
                    createFolder = model::createBookmarkFolder,
                    renameFolder = model::renameBookmarkFolder,
                    deleteFolder = model::deleteBookmarkFolder,
                    moveBookmarks = model::moveBookmarksToFolder,
                    reserveBottomBar = !useRail && appSettings.showBottomBar,
                    bottomBarHeight = bottomBarHeight,
                    interactive = !preview,
                )
            } else if (target == Destination.Pools) {
                PoolBrowserScreen(
                    model.pools,
                    safe = safe,
                    rules = rules,
                    bookmarkedIds = bookmarkedPoolIds,
                    onToggleBookmark = if (preview) null else model::togglePoolBookmark,
                    onOpenPool = { if (!preview) openDetail(it) },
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
                    feed.sort, feed.rankingPeriod,
                    selectSort = { sort ->
                        if (!preview && sort != feed.sort) {
                            feedGrid.reset()
                            model.discovery.setSort(sort)
                        }
                    },
                    selectPeriod = { period ->
                        if (!preview && period != feed.rankingPeriod) {
                            feedGrid.reset()
                            model.discovery.setRankingPeriod(period)
                        }
                    },
                )
                if (popular) PopularCalendar(board.period, model::loadPopular)
                if (remote && account.signedIn && !waiting) {
                    FavoriteSearch(site, safe, favoriteFilter, model::setFavoriteFilter)
                }
                if (accountPage) {
                    AccountScreen(
                        account, safeOnly, remote || loginPage, section, { next ->
                            if (!preview) {
                                transitionForward = next != null
                                settingsSection = next
                                galleryPage = null
                            }
                        },
                        model::login, model::logout, model::setSafeOnly,
                        tagDisplay, model::setTagDisplay,
                        mediaPreferences, model::setMediaPreferences,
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
                        cornerRadiusScale, model::persistCornerRadiusScale,
                        model.preferences,
                        galleryDisplays = displays,
                        galleryPage = settingsPage,
                        openGalleryPage = { next ->
                            if (!preview) {
                                transitionForward = next != null
                                galleryPage = next
                            }
                        },
                        updateGlobalGalleryDisplay = model::setGlobalGalleryDisplay,
                        saveGalleryPageDisplay = model::saveGalleryPageDisplay,
                        checkOnStartup = appSettings.checkUpdatesOnStartup,
                        setCheckOnStartup = updates::setCheckOnStartup,
                        about = { transitionForward = true; about = true },
                        site = site,
                        recordBrowsingHistory = appSettings.recordBrowsingHistory,
                        setRecordBrowsingHistory = model::setRecordBrowsingHistory,
                        historyPosts = historyPosts,
                        hasHistory = browsingHistory.isNotEmpty(),
                        onRemoveHistory = model::removeBrowsingHistory,
                        onClearBrowsingHistory = model::clearBrowsingHistory,
                        backupActions = if (preview) ({}) else backupActions,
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
                            if (!preview) {
                                transitionForward = true
                                relatedStack = emptyList()
                                historyDetailOrder = visiblePosts.map { post -> post.id }
                                opened = it.id
                            }
                        },
                        onBookmark = model::toggleBookmark,
                        chooseBookmarkFolder = if (preview) null else { { bookmarkPickerPost = it } },
                        onFavorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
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
                        onSelectArtist = { if (!preview) model.selectSubscriptionArtist(it) },
                        onRefresh = { if (!preview) model.subscriptionsFeed.refresh(keepContent = true) },
                        onLoadMore = { if (!preview) model.subscriptionsFeed.loadMore() },
                        onRetry = { if (!preview) model.subscriptionsFeed.retry() },
                        onOpen = {
                            if (!preview) {
                                model.markSubscriptionPostOpened(it)
                                transitionForward = true
                                relatedStack = emptyList()
                                opened = it.id
                            }
                        },
                        onBookmark = model::toggleBookmark,
                        chooseBookmarkFolder = if (preview) null else { { bookmarkPickerPost = it } },
                        onFavorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                        toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
                        reserveBottomBar = !useRail && appSettings.showBottomBar,
                        bottomBarHeight = bottomBarHeight,
                        onManageSubscriptions = { if (!preview) manageSubscriptions = true },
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
                        posts = visiblePosts, saved = savedIds, states = grid,
                        display = targetDisplay,
                        loading = when {
                            popular -> board.needsLoad || board.loading
                            hasGallery -> galleryState.loading
                            remote -> account.favoritesLoading
                            else -> false
                        },
                        page = if (hasGallery) galleryState.page else account.favoritesPage,
                        ranked = popular || browse && feed.sort == SortMode.TOP_SCORE,
                        discoverySort = if (browse) feed.sort else null,
                        rankingPeriod = if (browse && feed.sort == SortMode.TOP_SCORE) feed.rankingPeriod else null,
                        hasMore = when { hasGallery -> !galleryState.endReached; remote -> !account.favoritesEndReached; else -> false },
                        error = when { popular -> board.error; hasGallery -> galleryState.error; remote -> account.error; else -> null },
                        empty = when {
                            popular -> R.string.popular_empty
                            searchPage -> R.string.empty_search
                            browse -> R.string.empty_discovery
                            remote -> R.string.empty_favorites
                            else -> R.string.empty_bookmarks
                        },
                        more = { if (!preview) { if (hasGallery) gallery.loadMore() else model.loadMoreFavorites() } },
                        previousPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> { { if (!preview) gallery.previousPage() } }
                            remote -> { { if (!preview) model.previousFavoritesPage() } }
                            else -> null
                        },
                        goToPage = when {
                            !targetDisplay.paginated -> null
                            hasGallery -> { { if (!preview) gallery.goToPage(it) } }
                            remote -> { { if (!preview) model.goToFavoritesPage(it) } }
                            else -> null
                        },
                        pageChanging = if (hasGallery) galleryState.loadingMore else remote && account.favoritesLoadingMore,
                        refresh = refresh,
                        open = {
                            transitionForward = true
                            relatedStack = emptyList()
                            opened = it.id
                        }, bookmark = model::toggleBookmark,
                        chooseBookmarkFolder = if (preview) null else { { bookmarkPickerPost = it } },
                        pendingFavorites = account.pendingFavoriteIds,
                        showStats = prefs.showStats,
                        filtered = visiblePosts.isEmpty() && (rawPosts.isNotEmpty() || when {
                            hasGallery -> galleryState.page > 0 && !galleryState.endReached
                            remote -> account.favoritesPage > 0 && !account.favoritesEndReached
                            else -> false
                        }),
                        favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                        toolbarBottomPadding = if (showBottomBar) bottomBarHeight + 16.dp else 24.dp,
                        reserveBottomBar = !useRail && appSettings.showBottomBar &&
                            target != Destination.Account && target != Destination.Downloads && !loginPage,
                        bottomBarHeight = bottomBarHeight,
                    )
                }
            }
        }
        val barOnPage = !useRail && appSettings.showBottomBar &&
            target != Destination.Account && target != Destination.Downloads && !loginPage
        val snackbar: @Composable () -> Unit = { if (!preview) SnackbarHost(snacks) }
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
                onBeforeSearch = ::recordSearchHistory,
                sidePaneVisible = searchSidePaneVisible,
                onSidePaneVisibleChange = { searchSidePaneVisible = it },
                gesturesEnabled = !preview && drawer.isClosed && drawer.targetValue == DrawerValue.Closed,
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
                                    today = if (popular) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                                    refresh = refresh,
                                    manageSubscriptions = if (target == Destination.Subscriptions && !preview) {
                                        { manageSubscriptions = true }
                                    } else {
                                        null
                                    },
                                    markSubscriptionsRead = if (target == Destination.Subscriptions && !preview && subscriptionUnread.totalNewPosts > 0) {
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
                            closeSection = {
                                transitionForward = false
                                if (galleryPage != null) galleryPage = null else settingsSection = null
                            },
                            today = if (popular) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                            refresh = refresh,
                            manageSubscriptions = if (target == Destination.Subscriptions && !preview) {
                                { manageSubscriptions = true }
                            } else {
                                null
                            },
                            markSubscriptionsRead = if (target == Destination.Subscriptions && !preview && subscriptionUnread.totalNewPosts > 0) {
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
    val pageTarget = PageTarget(
        destination, about, post?.id, openPoolId, openPoolDetail, settingsSection, galleryPage, poolDetailIsSnapshot,
    )
    val detailPost = pageTarget.visibleDetailPost(post)
    LaunchedEffect(detailPost?.site, detailPost?.id) {
        detailPost?.let(model::recordBrowsingHistory)
    }
    val immersiveUi = remember { ImmersiveUiState() }
    val mediaScope = remember(site, account.username) { MediaCacheScope(site, account.username) }
    CompositionLocalProvider(LocalImmersiveUiState provides immersiveUi, LocalMediaCacheScope provides mediaScope) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !overlay && settingsSection == null && !searchDrawerOpen,
        drawerContent = {
            LibraryDrawer(drawer, site, selectSite, destination, account, saved.size + poolBookmarks.size,
                downloading = downloadRecords.values.count { it.site == site.id && it.state == DownloadState.DOWNLOADING },
                about = {
                    scope.launch { drawer.close(); transitionForward = true; about = true }
                }, navigate = ::navigate)
        },
    ) {
        Row(Modifier.fillMaxSize()) {
            if (useRail && !immersiveUi.active) {
                AppNavigationRail(
                    selected = destination,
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
                        selected = destination,
                        navigate = ::navigate,
                        blurEnabled = bottomBarBlur && !bottomBarHidden,
                        backdrop = state,
                        showLabels = appSettings.bottomBarShowLabels,
                    )
                }
            },
        ) {
                    PredictivePage(
                        enabled = !drawer.isOpen && !searchDrawerOpen &&
                            (overlay || destination != Destination.Browse),
                        back = ::goBack,
                        preview = {
                            if (overlay || settingsSection != null || destination != previous) {
                                shell(
                                    previous,
                                    if (overlay) settingsSection else null,
                                    if (overlay) galleryPage else null,
                                    true,
                                )
                            }
                        },
                    ) {
                        AnimatedContent(
            targetState = pageTarget,
            transitionSpec = {
                val forward = transitionForward
                val mainSwitch = targetState.destination != initialState.destination &&
                    targetState.destination in mainDestinations &&
                    initialState.destination in mainDestinations
                if (useRail && mainSwitch) {
                    slideInVertically(tween(320, easing = ExyzMotion.Emphasized)) {
                        if (forward) it else -it
                    } togetherWith slideOutVertically(tween(320, easing = ExyzMotion.Emphasized)) {
                        if (forward) -it else it
                    }
                } else {
                    slideInHorizontally(tween(320, easing = ExyzMotion.Emphasized)) {
                        if (forward) it else -it
                    } togetherWith slideOutHorizontally(tween(320, easing = ExyzMotion.Emphasized)) {
                        if (forward) -it else it
                    }
                }
            },
            contentAlignment = Alignment.Center,
            label = "page transition",
        ) { target ->
            when {
                target.about -> AboutScreen(updates) { transitionForward = false; about = false }
                target.postId != null -> {
                    val targetPost = post?.takeIf { it.id == target.postId }
                        ?: visibleRelated.find { it.id == target.postId }
                        ?: posts.find { it.id == target.postId }
                        ?: externalPost?.takeIf { it.id == target.postId }
                    if (targetPost != null) {
                        val navigationPosts = when (target.destination) {
                            Destination.History -> remember(posts, historyDetailOrder) {
                                val byId = posts.associateBy { it.id }
                                historyDetailOrder?.mapNotNull(byId::get) ?: posts
                            }
                            Destination.Bookmarks -> {
                                val filter = bookmarkPostsState.effectiveFilter(bookmarkFolders)
                                remember(posts, bookmarkAssignments, filter) {
                                    posts.filterByBookmarkFolder(bookmarkAssignments, filter)
                                }
                            }
                            else -> posts
                        }
                        val (previousPost, nextPost) = adjacentPosts(navigationPosts, targetPost.id)
                        PostDetailScreen(
                            post = targetPost,
                            wideLayout = adaptiveLayout.useArtworkTwoPaneLayout,
                            saved = targetPost.id in savedIds,
                            favoritePending = targetPost.id in account.pendingFavoriteIds,
                            thread = model.comments,
                            signedIn = account.signedIn,
                            login = { navigate(Destination.Login) },
                            snacks = snacks,
                            back = ::closePost,
                            bookmark = { model.toggleBookmark(targetPost) },
                            chooseBookmarkFolder = { bookmarkPickerPost = targetPost },
                            favorite = {
                                if (account.signedIn) model.toggleFavorite(targetPost) else navigate(Destination.Login)
                            },
                            search = ::search,
                            query = if (target.destination == Destination.Search) matches.query else "",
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
                                val index = relatedStack.indexOfFirst { it.id == related.id }
                                when {
                                    related.id == rootPost?.id -> if (relatedStack.isNotEmpty()) {
                                        transitionForward = false
                                        relatedStack = emptyList()
                                    }
                                    index >= 0 -> if (index < relatedStack.lastIndex) {
                                        transitionForward = false
                                        relatedStack = relatedStack.take(index + 1)
                                    }
                                    else -> {
                                        transitionForward = true
                                        relatedStack = relatedStack + related
                                    }
                                }
                            },
                            previousPost = previousPost,
                            nextPost = nextPost,
                            openPost = { neighbor ->
                                transitionForward = neighbor.id != previousPost?.id
                                relatedStack = emptyList()
                                openedExternal = neighbor
                                opened = neighbor.id
                                if (destination == Destination.Subscriptions) {
                                    model.markSubscriptionPostOpened(neighbor)
                                }
                            },
                            subscribedArtists = subscribedArtists,
                            onToggleArtistSubscription = model::toggleArtistSubscription,
                            bookmarkedPoolIds = bookmarkedPoolIds,
                            onTogglePoolBookmark = { model.togglePoolBookmark(it) },
                            onDownloadStarted = model::scheduleOfflineNotes,
                        )
                    }
                }
                target.poolDetail != null && target.poolId == null -> {
                    val snapshot = target.poolDetail
                    val online = onlinePoolDetail?.takeIf { it.id == snapshot.id && target.poolDetailIsSnapshot }
                    val useLocal = target.poolDetailIsSnapshot && online == null
                    val localRecords = remember(useLocal, snapshot.id, downloadRecords, site) {
                        if (useLocal) downloadedPoolRecords(downloadRecords.values, site, snapshot.id) else null
                    }
                    val local = rememberOfflinePoolPages(localRecords, safe, rules)
                    val detail = remember(snapshot, online, localRecords) {
                        online ?: if (localRecords == null) snapshot else snapshot.copy(postIds = localRecords.map { it.postId })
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
                        back = { transitionForward = false; closePoolDetail() },
                        openPost = { tapped ->
                            if (!useLocal) poolCache.pools.prime(detail.id, detail.toArtworkPool())
                            openReader(detail.id, tapped.id)
                        },
                        onStartReading = { startPostId ->
                            if (!useLocal) poolCache.pools.prime(detail.id, detail.toArtworkPool())
                            openReader(detail.id, startPostId)
                        },
                        poolBookmarked = detail.id in bookmarkedPoolIds,
                        onTogglePoolBookmark = { model.togglePoolBookmark(if (useLocal) snapshot else detail) },
                        localPosts = local.posts,
                        localPagesFiltered = local.allFiltered,
                        localPositions = local.positions,
                        loadingPool = loadingBookmarkedDetail || local.loading,
                        readingProgress = readingProgress[detail.id],
                        bookmark = model::toggleBookmark,
                        chooseBookmarkFolder = { bookmarkPickerPost = it },
                        favorite = {
                            if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login)
                        },
                    )
                }
                target.poolId != null -> {
                    val startPost = openPoolStartPost
                    if (startPost != null) {
                        ArtworkPoolReader(
                            site = site,
                            poolId = target.poolId,
                            currentPost = startPost,
                            safe = safe || waiting,
                            rules = rules,
                            media = mediaPreferences,
                            cache = poolCache,
                            noteCache = model.notesCache,
                            loadPool = model::artworkPool,
                            loadNotes = model::artworkNotesForViewer,
                            loadOfflineNotes = model::offlineNotesForPost,
                            onRefreshNotes = model::refreshOfflineNotesForPost,
                            showNotes = appSettings.showNotes,
                            onToggleShowNotes = model::setShowNotes,
                            loadRelated = model::poolPosts,
                            onPageSettled = { model.recordPoolReadingProgress(target.poolId, it) },
                            knownPoolPostCount = poolBookmarks.firstOrNull { it.poolId == target.poolId }?.postCount,
                            close = { transitionForward = false; closePool() },
                            poolBookmarked = target.poolId in bookmarkedPoolIds,
                            onTogglePoolBookmark = { model.togglePoolBookmark(it) },
                        )
                    }
                }
                else -> shell(target.destination, target.settingsSection, target.settingsPage, false)
            }
        }
                    }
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

private data class SearchHistoryEntry(
    val state: GalleryUiState?,
    val scrollIndex: Int,
    val scrollOffset: Int,
    val destination: Destination,
    val primary: Destination,
    val opened: Long?,
    val openedExternal: Post?,
    val relatedStack: List<Post>,
    val sidePaneVisible: Boolean,
)

internal class PoolNavigationState(
    val readerId: MutableState<Long?>,
    val startPost: MutableState<Long?>,
    val detail: MutableState<PoolSummary?>,
    val fromSnapshot: MutableState<Boolean>,
)

@Composable
internal fun rememberPoolNavigation(site: Site, username: String?): PoolNavigationState {
    val readerId = rememberSaveable(site.id, username) { mutableStateOf<Long?>(null) }
    val startPost = rememberSaveable(site.id, username) { mutableStateOf<Long?>(null) }
    val detail = rememberSaveable(site.id, username, stateSaver = PoolSummarySaver) { mutableStateOf<PoolSummary?>(null) }
    val fromSnapshot = rememberSaveable(site.id, username) { mutableStateOf(false) }
    return remember(readerId, startPost, detail, fromSnapshot) {
        PoolNavigationState(readerId, startPost, detail, fromSnapshot)
    }
}

private val PoolSummarySaver = listSaver<PoolSummary?, Any>(
    save = { pool ->
        if (pool == null) {
            emptyList()
        } else {
            listOf<Any>(
                pool.id,
                pool.name,
                pool.description,
                pool.category,
                pool.isActive,
                pool.postCount,
                pool.postIds,
                pool.createdAt.orEmpty(),
                pool.updatedAt.orEmpty(),
                pool.creatorName.orEmpty(),
            )
        }
    },
    restore = { values ->
        if (values.isEmpty()) {
            null
        } else {
            PoolSummary(
                id = (values[0] as Number).toLong(),
                name = values[1] as String,
                description = values[2] as String,
                category = values[3] as String,
                isActive = values[4] as Boolean,
                postCount = (values[5] as Number).toLong(),
                postIds = (values[6] as? List<*>)?.mapNotNull { (it as? Number)?.toLong() } ?: emptyList(),
                createdAt = (values[7] as? String)?.takeIf { it.isNotEmpty() },
                updatedAt = (values[8] as? String)?.takeIf { it.isNotEmpty() },
                creatorName = (values[9] as? String)?.takeIf { it.isNotEmpty() },
            )
        }
    },
)

internal data class PageTarget(
    val destination: Destination,
    val about: Boolean,
    val postId: Long?,
    val poolId: Long? = null,
    val poolDetail: PoolSummary? = null,
    val settingsSection: SettingsSection? = null,
    val settingsPage: GalleryPage? = null,
    val poolDetailIsSnapshot: Boolean = false,
) {
    val overlay: Boolean get() = about || postId != null || poolId != null || poolDetail != null

    fun visibleDetailPost(post: Post?): Post? = post?.takeIf { !about && it.id == postId }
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
