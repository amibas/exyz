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
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import kotlin.math.roundToInt
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.model.Blacklist
import net.exyz.app.ui.gallery.PopularCalendar
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.components.GallerySliderSetting
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.downloads.DownloadsScreen
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.GalleryViewSelector
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.navigation.AppNavigationBar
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
import net.exyz.app.ui.search.SearchScreen

@Composable
internal fun GalleryApp(model: GalleryViewModel, updates: AppUpdateViewModel) {
    val checkOnStartup by updates.checkOnStartup.collectAsStateWithLifecycle()
    val startupNotice by updates.startupNotice.collectAsStateWithLifecycle()
    val feed by model.discovery.state.collectAsStateWithLifecycle()
    val matches by model.searchResults.state.collectAsStateWithLifecycle()
    val safeOnly by model.safeOnly.collectAsStateWithLifecycle()
    val actions by model.cardActions.collectAsStateWithLifecycle()
    val tagDisplay by model.tagDisplay.collectAsStateWithLifecycle()
    val mediaPreferences by model.mediaPreferences.collectAsStateWithLifecycle()
    val cornerRadiusScale by model.cornerRadiusScale.collectAsStateWithLifecycle()
    val board by model.popular.state.collectAsStateWithLifecycle()
    val display by model.galleryDisplay.collectAsStateWithLifecycle()
    val popularGrid = rememberPostGridScrollStates()
    val saved by model.bookmarks.collectAsStateWithLifecycle()
    val account by model.account.collectAsStateWithLifecycle()
    val downloadRecords by Downloads.records.collectAsStateWithLifecycle()
    val prefState by model.preferences.state.collectAsStateWithLifecycle()
    val prefs = prefState.value
    val rules = remember(prefs.blocked) { Blacklist(prefs.blocked) }
    val waiting = account.signedIn && prefs.id == 0L
    val safe = safeOnly || prefs.safe
    var destination by rememberSaveable { mutableStateOf(Destination.Browse) }
    var primary by rememberSaveable { mutableStateOf(Destination.Browse) }
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var searchSidePaneVisible by rememberSaveable { mutableStateOf(true) }
    val searchHistory = remember { mutableStateListOf<SearchHistoryEntry>() }
    var pendingSearchRestore by remember { mutableStateOf<SearchHistoryEntry?>(null) }
    var searchRestoreToken by remember { mutableStateOf(0) }
    var transitionForward by remember { mutableStateOf(true) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val useRail = configuration.screenWidthDp >= 600
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Downloads.initialize(context) }
    }
    val hasActiveDownloads = downloadRecords.values.any { it.state == DownloadState.DOWNLOADING }
    LifecycleResumeEffect(hasActiveDownloads) {
        val job = scope.launch(Dispatchers.IO) {
            Downloads.sync(context)
            if (hasActiveDownloads) {
                while (isActive) {
                    delay(450)
                    Downloads.sync(context, activeOnly = true)
                    if (Downloads.records.value.values.none { it.state == DownloadState.DOWNLOADING }) break
                }
            }
        }
        onPauseOrDispose { job.cancel() }
    }
    LaunchedEffect(drawer.isOpen, account.username, safe, waiting) {
        if (drawer.isOpen && account.signedIn && !waiting) model.loadDrawerAvatar()
    }
    var about by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    var openedExternal by remember { mutableStateOf<Post?>(null) }
    var loadingDetails by remember { mutableStateOf(false) }
    var openPoolId by rememberSaveable { mutableStateOf<Long?>(null) }
    var openPoolStartPost by rememberSaveable { mutableStateOf<Long?>(null) }
    val poolCache = remember(scope, safe, account.username) { ArtworkConnectionsCache(scope) }
    var relatedStack by remember(account.username, safe) { mutableStateOf(emptyList<Post>()) }
    val feedGrid = rememberPostGridScrollStates()
    val searchGrid = rememberPostGridScrollStates()
    val bookmarksGrid = rememberPostGridScrollStates()
    val favoritesGrid = rememberPostGridScrollStates()
    val popular = destination == Destination.Popular
    val remote = destination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, waiting) {
        if (popular && board.needsLoad && !waiting) model.loadPopular(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.reset() }
    val login = destination == Destination.Login
    val showAccount = login || destination == Destination.Account || remote && !account.signedIn
    fun sourceFor(target: Destination) = when (target) {
        Destination.Browse -> feed.posts
        Destination.Search -> matches.posts
        Destination.Popular -> board.posts
        Destination.Bookmarks -> saved
        Destination.Favorites -> account.favorites
        Destination.Downloads, Destination.Account, Destination.Login -> emptyList()
    }
    val source = sourceFor(destination)
    val posts = remember(source, safe, rules, waiting) {
        if (waiting) emptyList() else source.filter { (!safe || it.rating == "s") && !rules.hides(it) }
    }
    val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }
    val rootPost = opened?.let { id -> posts.find { it.id == id } ?: openedExternal?.takeIf { it.id == id } }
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
    val snacks = remember { SnackbarHostState() }
    val detailsFailed = stringResource(R.string.download_details_failed)
    fun navigate(target: Destination) {
        val hadOverlay = about || post != null || openPoolId != null
        transitionForward = if (hadOverlay || target == destination) {
            false
        } else {
            target.ordinal > destination.ordinal
        }
        if (destination == Destination.Search && target != destination) {
            model.dismissSuggestions()
            searchHistory.clear()
        }
        if (target == Destination.Search) searchSidePaneVisible = true
        if (target in mainDestinations) primary = target
        destination = target
        settingsSection = null
        opened = null
        openedExternal = null
        closePool()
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
            searchGrid.position(display.layoutMode)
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
        openPoolId = null
        openPoolStartPost = null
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
        if (loadingDetails) return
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
            settingsSection != null -> settingsSection = null
            searchHistory.isNotEmpty() && destination == Destination.Search ->
                restoreSearch(searchHistory.removeAt(searchHistory.lastIndex))
            destination != primary -> navigate(primary)
            else -> navigate(Destination.Browse)
        }
    }
    val resources = LocalResources.current
    val appSettings by remember(context) { SettingsRepository.get(context) }.settings.collectAsStateWithLifecycle()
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
        else if (display.paginated && feed.page > 0) {
            feedGrid.animateScrollToTop(display.layoutMode)
        }
    }
    LaunchedEffect(matches.loading, matches.query, matches.filters, matches.page, searchRestoreToken) {
        val restore = pendingSearchRestore
        if (restore != null) {
            pendingSearchRestore = null
            searchGrid.restorePosition(display.layoutMode, restore.scrollIndex, restore.scrollOffset)
            return@LaunchedEffect
        }
        if (matches.loading) searchGrid.reset()
        else if (display.paginated && matches.page > 0) {
            searchGrid.animateScrollToTop(display.layoutMode)
        }
    }
    LaunchedEffect(account.favoritesLoading, account.favoritesPage) {
        if (account.favoritesLoading) favoritesGrid.reset()
        else if (display.paginated && account.favoritesPage > 0) {
            favoritesGrid.animateScrollToTop(display.layoutMode)
        }
    }

    val overlay = about || post != null || openPoolId != null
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
        Destination.Bookmarks -> bookmarksGrid
        Destination.Favorites -> favoritesGrid
        Destination.Downloads, Destination.Account, Destination.Login -> null
    }
    LaunchedEffect(activeGridState, display.layoutMode) {
        val grid = activeGridState ?: return@LaunchedEffect
        var (previousIndex, previousOffset) = grid.position(display.layoutMode)
        snapshotFlow { grid.position(display.layoutMode) }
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
    LaunchedEffect(destination, overlay, display.layoutMode, display.autoHideHeader, settingsSection) {
        bottomBarHidden = false
    }
    val showBottomBar = barVisible && !bottomBarHidden
    val shell: @Composable (Destination, SettingsSection?, Boolean) -> Unit = { target, section, preview ->
        val browse = target == Destination.Browse
        val searchPage = target == Destination.Search
        val popular = target == Destination.Popular
        val hideableHeader = (browse || popular) && section == null
        val headerHidden = hideableHeader && display.autoHideHeader && !preview && bottomBarHidden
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
            target == Destination.Downloads -> { { scope.launch(Dispatchers.IO) { Downloads.sync(context) } } }
            else -> null
        }
        val rawPosts = if (target == destination) source else sourceFor(target)
        val visiblePosts = if (target == destination) posts else remember(rawPosts, safe, rules, waiting) {
            if (waiting) emptyList() else rawPosts.filter { (!safe || it.rating == "s") && !rules.hides(it) }
        }
        val pageContent: @Composable () -> Unit = {
            if (target == Destination.Downloads) {
                DownloadsScreen(
                    snackbar = snacks,
                    onOpenDetails = ::openDownloadDetails,
                    onOpenPool = { poolId, startPostId ->
                        transitionForward = true
                        relatedStack = emptyList()
                        opened = null
                        openedExternal = null
                        openPoolId = poolId
                        openPoolStartPost = startPostId
                    },
                )
            } else {
                if (browse) DiscoveryFilters(
                    feed.sort, feed.rankingPeriod, model.discovery::setSort, model.discovery::setRankingPeriod,
                )
                if (popular) PopularCalendar(board.period, model::loadPopular)
                if (accountPage) {
                    AccountScreen(
                        account, safeOnly, remote || loginPage, section, { next ->
                            if (!preview) {
                                transitionForward = next != null
                                settingsSection = next
                            }
                        },
                        model::login, model::logout, model::setSafeOnly,
                        actions, model::setCardActions,
                        tagDisplay, model::setTagDisplay,
                        mediaPreferences, model::setMediaPreferences,
                        cornerRadiusScale, model::previewCornerRadiusScale, model::persistCornerRadiusScale,
                        model.preferences,
                        galleryDisplay = display,
                        updateGalleryDisplay = model::setGalleryDisplay,
                        checkOnStartup = checkOnStartup,
                        setCheckOnStartup = updates::setCheckOnStartup,
                        about = { transitionForward = true; about = true },
                    )
                } else if (waiting) {
                    if (prefState.loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        Text(stringResource(prefState.error ?: R.string.network_error), Modifier.padding(16.dp))
                        Button(model.preferences::refresh, Modifier.padding(horizontal = 16.dp), shape = appFullShape()) { Text(stringResource(R.string.retry)) }
                    }
                } else {
                    val grid = when (target) {
                        Destination.Browse -> feedGrid
                        Destination.Search -> searchGrid
                        Destination.Popular -> popularGrid
                        Destination.Bookmarks -> bookmarksGrid
                        else -> favoritesGrid
                    }
                    PostGrid(
                        posts = visiblePosts, saved = savedIds, states = grid,
                        display = display,
                        loading = when {
                            popular -> board.needsLoad || board.loading
                            hasGallery -> galleryState.loading
                            remote -> account.favoritesLoading
                            else -> false
                        },
                        page = if (hasGallery) galleryState.page else account.favoritesPage,
                        ranked = popular || browse && feed.sort == SortMode.TOP_SCORE,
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
                            !display.paginated -> null
                            hasGallery -> { { if (!preview) gallery.previousPage() } }
                            remote -> { { if (!preview) model.previousFavoritesPage() } }
                            else -> null
                        },
                        goToPage = when {
                            !display.paginated -> null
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
                        actions = actions,
                        pendingFavorites = account.pendingFavoriteIds,
                        showStats = prefs.showStats,
                        filtered = visiblePosts.isEmpty() && rawPosts.isNotEmpty(),
                        favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                        toolbarBottomPadding = if (showBottomBar) 96.dp else 24.dp,
                        reserveBottomBar = !useRail && appSettings.showBottomBar &&
                            target != Destination.Account && target != Destination.Downloads && !loginPage,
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
                safeOnly = safe,
                openMenu = openMenu,
                showMenu = !useRail,
                display = display,
                updateDisplay = model::setGalleryDisplay,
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
                                    display = display,
                                    updateDisplay = model::setGalleryDisplay,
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
                            closeSection = { transitionForward = false; settingsSection = null },
                            today = if (popular) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                            refresh = refresh,
                            display = display,
                            updateDisplay = model::setGalleryDisplay,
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
    val pageTarget = PageTarget(destination, about, post?.id, openPoolId, settingsSection)
    val immersiveUi = remember { ImmersiveUiState() }
    CompositionLocalProvider(LocalImmersiveUiState provides immersiveUi) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !overlay && settingsSection == null,
        drawerContent = {
            LibraryDrawer(drawer, destination, account, saved.size,
                downloading = downloadRecords.values.count { it.state == DownloadState.DOWNLOADING },
                about = {
                    scope.launch { drawer.close(); transitionForward = true; about = true }
                }, navigate = ::navigate)
        },
    ) {
        Row(Modifier.fillMaxSize()) {
            if (useRail && !immersiveUi.active) {
                NavigationRail(
                    modifier = Modifier.fillMaxHeight(),
                    header = {
                        IconButton(openMenu) {
                            Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
                        }
                    },
                ) {
                    mainDestinations.forEach { item ->
                        val selected = destination == item
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigate(item) },
                            icon = {
                                Icon(
                                    imageVector = if (selected) item.selectedIcon else item.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                )
                            },
                            label = {
                                Text(
                                    stringResource(item.label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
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
                                shell(previous, if (overlay) settingsSection else null, true)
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
                if (useRail && configuration.screenWidthDp > configuration.screenHeightDp && mainSwitch) {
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
                target.poolId != null -> {
                    val startPost = openPoolStartPost
                    if (startPost != null) {
                        ArtworkPoolReader(
                            poolId = target.poolId,
                            currentPost = startPost,
                            safe = safe,
                            rules = rules,
                            media = mediaPreferences,
                            cache = poolCache,
                            loadPool = model::artworkPool,
                            loadRelated = model::artworkSuggestions,
                            close = { transitionForward = false; closePool() },
                        )
                    }
                }
                target.postId != null -> {
                    val targetPost = post?.takeIf { it.id == target.postId }
                        ?: visibleRelated.find { it.id == target.postId }
                        ?: posts.find { it.id == target.postId }
                        ?: openedExternal?.takeIf { it.id == target.postId }
                    if (targetPost != null) {
                        val detailIndex = posts.indexOfFirst { it.id == targetPost.id }
                        val previousPost = if (detailIndex > 0) posts[detailIndex - 1] else null
                        val nextPost = if (detailIndex >= 0 && detailIndex < posts.lastIndex) {
                            posts[detailIndex + 1]
                        } else {
                            null
                        }
                        PostDetailScreen(
                            post = targetPost,
                            saved = targetPost.id in savedIds,
                            favoritePending = targetPost.id in account.pendingFavoriteIds,
                            thread = model.comments,
                            signedIn = account.signedIn,
                            login = { navigate(Destination.Login) },
                            snacks = snacks,
                            back = ::closePost,
                            bookmark = { model.toggleBookmark(targetPost) },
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
                            },
                        )
                    }
                }
                else -> shell(target.destination, target.settingsSection, false)
            }
        }
                    }
        }
        }
    }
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

private data class PageTarget(
    val destination: Destination,
    val about: Boolean,
    val postId: Long?,
    val poolId: Long? = null,
    val settingsSection: SettingsSection? = null,
) {
    val overlay: Boolean get() = about || postId != null || poolId != null
}

@Composable
private fun CompactGalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    display: GalleryDisplaySettings,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
) {
    var showQuickSettings by remember { mutableStateOf(false) }
    if (showQuickSettings) GalleryQuickSettingsDialog(
        display = display,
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
    display: GalleryDisplaySettings,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    dismiss: () -> Unit,
) {
    var draft by remember(display) { mutableStateOf(display) }
    fun apply(updated: GalleryDisplaySettings) {
        draft = updated
        updateDisplay(updated)
    }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.widthIn(max = 420.dp),
        title = { Text(stringResource(R.string.gallery_quick_settings)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GalleryViewSelector(
                    mode = draft.layoutMode,
                    onSelect = { apply(draft.copy(layoutMode = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    alignment = Alignment.Start,
                )
                if (draft.layoutMode != GalleryLayoutMode.LIST) GallerySliderSetting(
                    title = stringResource(R.string.gallery_columns),
                    hint = stringResource(R.string.gallery_columns_hint),
                    value = draft.columns.toFloat(),
                    valueLabel = if (draft.columns == GalleryDisplaySettings.AUTO_COLUMNS)
                        stringResource(R.string.gallery_auto_columns)
                    else stringResource(R.string.gallery_columns_value, draft.columns),
                    range = GalleryDisplaySettings.AUTO_COLUMNS.toFloat()..
                        GalleryDisplaySettings.MAX_COLUMNS.toFloat(),
                    steps = GalleryDisplaySettings.MAX_COLUMNS - 1,
                    onChange = { draft = draft.copy(columns = it.roundToInt()) },
                    onValueChangeFinished = { if (draft != display) updateDisplay(draft) },
                )
                if (draft.layoutMode == GalleryLayoutMode.MASONRY) GalleryToggleSetting(
                    title = stringResource(R.string.gallery_uniform_height),
                    hint = stringResource(R.string.gallery_uniform_height_hint),
                    checked = draft.uniformImageHeight,
                    onChange = { apply(draft.copy(uniformImageHeight = it)) },
                )
                if (draft.layoutMode == GalleryLayoutMode.GRID ||
                    draft.layoutMode == GalleryLayoutMode.MASONRY && draft.uniformImageHeight) {
                    GallerySliderSetting(
                        title = stringResource(R.string.gallery_image_height),
                        hint = stringResource(R.string.gallery_image_height_hint),
                        value = draft.imageHeightPercent.toFloat(),
                        valueLabel = stringResource(
                            R.string.gallery_percent_value,
                            draft.imageHeightPercent,
                        ),
                        range = GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT.toFloat()..
                            GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT.toFloat(),
                        steps = (GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT -
                            GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT) / 5 - 1,
                        onChange = { draft = draft.copy(imageHeightPercent = it.roundToInt()) },
                        onValueChangeFinished = { if (draft != display) updateDisplay(draft) },
                    )
                }
                Text(stringResource(R.string.gallery_paging), style = MaterialTheme.typography.titleSmall)
                ToggleButtonGroup(
                    options = listOf(
                        false to stringResource(R.string.gallery_infinite_scroll),
                        true to stringResource(R.string.gallery_paged),
                    ),
                    selected = draft.paginated,
                    onSelect = { apply(draft.copy(paginated = it)) },
                    alignment = Alignment.Start,
                )
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_auto_hide_header),
                    hint = stringResource(R.string.gallery_auto_hide_header_hint),
                    checked = draft.autoHideHeader,
                    onChange = { apply(draft.copy(autoHideHeader = it)) },
                )
                GallerySliderSetting(
                    title = stringResource(R.string.gallery_page_size),
                    value = draft.pageSize.toFloat(),
                    valueLabel = stringResource(R.string.gallery_page_size_value, draft.pageSize),
                    range = GalleryDisplaySettings.MIN_PAGE_SIZE.toFloat()..
                        GalleryDisplaySettings.MAX_PAGE_SIZE.toFloat(),
                    steps = (GalleryDisplaySettings.MAX_PAGE_SIZE -
                        GalleryDisplaySettings.MIN_PAGE_SIZE) / 5 - 1,
                    onChange = {
                        draft = draft.copy(
                            pageSize = ((it / 5f).roundToInt() * 5).coerceIn(
                                GalleryDisplaySettings.MIN_PAGE_SIZE,
                                GalleryDisplaySettings.MAX_PAGE_SIZE,
                            ),
                        )
                    },
                    onValueChangeFinished = { if (draft != display) updateDisplay(draft) },
                )
                HorizontalDivider()
                Text(stringResource(R.string.gallery_title_mode), style = MaterialTheme.typography.titleSmall)
                ToggleButtonGroup(
                    options = listOf(
                        ThumbnailTitleMode.ARTIST to stringResource(R.string.gallery_title_artist),
                        ThumbnailTitleMode.ID to stringResource(R.string.gallery_title_id),
                        ThumbnailTitleMode.HIDDEN to stringResource(R.string.gallery_title_hidden),
                    ),
                    selected = draft.titleMode,
                    onSelect = { apply(draft.copy(titleMode = it)) },
                    alignment = Alignment.Start,
                )
                if (draft.titleMode == ThumbnailTitleMode.ID) GalleryToggleSetting(
                    title = stringResource(R.string.gallery_show_artist),
                    hint = stringResource(R.string.gallery_show_artist_hint),
                    checked = draft.showArtist,
                    onChange = { apply(draft.copy(showArtist = it)) },
                )
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_show_uploader),
                    checked = draft.showUploader,
                    onChange = { apply(draft.copy(showUploader = it)) },
                )
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_show_tags),
                    hint = stringResource(R.string.gallery_show_tags_hint),
                    checked = draft.showTags,
                    onChange = { apply(draft.copy(showTags = it)) },
                )
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_animate_gifs),
                    hint = stringResource(R.string.gallery_animate_gifs_hint),
                    checked = draft.animateGifs,
                    onChange = { apply(draft.copy(animateGifs = it)) },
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
private fun GalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    section: SettingsSection?,
    closeSection: () -> Unit,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    display: GalleryDisplaySettings,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
) {
    var showQuickSettings by remember { mutableStateOf(false) }
    val showQuickSettingsButton = refresh != null && section == null &&
        (destination == Destination.Bookmarks || destination == Destination.Favorites)
    if (showQuickSettings) GalleryQuickSettingsDialog(
        display = display,
        updateDisplay = updateDisplay,
        dismiss = { showQuickSettings = false },
    )
    TopAppBar(
        title = {
            if (section == null) PageTitle(stringResource(destination.label), hint)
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
            if (showQuickSettingsButton) IconButton({ showQuickSettings = true }) {
                Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
            }
            if (refresh != null) IconButton(refresh) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        },
    )
}
