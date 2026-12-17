package net.exyz.app.ui

import net.exyz.app.ui.navigation.PredictivePage
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post
import net.exyz.app.model.Blacklist
import net.exyz.app.ui.gallery.PopularCalendar
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.downloads.DownloadsScreen
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.BackdropBlurBox
import net.exyz.app.ui.navigation.BackdropState
import net.exyz.app.ui.navigation.backdropBlurSupported
import net.exyz.app.ui.navigation.Destination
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
    val popularGrid = rememberLazyStaggeredGridState()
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
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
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
    val feedGrid = rememberLazyStaggeredGridState()
    val searchGrid = rememberLazyStaggeredGridState()
    val bookmarksGrid = rememberLazyStaggeredGridState()
    val favoritesGrid = rememberLazyStaggeredGridState()
    val popular = destination == Destination.Popular
    val remote = destination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, waiting) {
        if (popular && board.needsLoad && !waiting) model.loadPopular(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.scrollToItem(0) }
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
        if (destination == Destination.Search && target != destination) model.dismissSuggestions()
        if (target in mainDestinations) primary = target
        destination = target
        opened = null
        openedExternal = null
        closePool()
        relatedStack = emptyList()
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    LaunchedEffect(login, account.signedIn) {
        if (login && account.signedIn) navigate(primary)
    }
    fun search(query: String) {
        navigate(Destination.Search)
        model.submitSearch(query)
    }
    fun openDownloadDetails(record: DownloadRecord) {
        if (loadingDetails) return
        loadingDetails = true
        scope.launch {
            val details = model.artworkDetails(record.postId)
            loadingDetails = false
            if (details != null) {
                relatedStack = emptyList()
                openedExternal = details
                opened = details.id
            } else {
                snacks.showSnackbar(detailsFailed)
            }
        }
    }
    fun goBack() {
        when {
            about -> about = false
            openPoolId != null -> closePool()
            post != null -> closePost()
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
    LaunchedEffect(feed.loading) { if (feed.loading) feedGrid.scrollToItem(0) }
    LaunchedEffect(matches.loading, matches.query, matches.filters) { if (matches.loading) searchGrid.scrollToItem(0) }
    LaunchedEffect(account.favoritesLoading) { if (account.favoritesLoading) favoritesGrid.scrollToItem(0) }

    val overlay = about || post != null || openPoolId != null
    val previous = when {
        overlay -> destination
        destination != primary -> primary
        else -> Destination.Browse
    }
    val useRail = LocalConfiguration.current.screenWidthDp >= 600
    var searchDrawerOpen by remember { mutableStateOf(false) }
    val openMenu: () -> Unit = { scope.launch { drawer.open() } }
    val barVisible = !useRail && !overlay && destination != Destination.Account &&
        destination != Destination.Downloads && destination != Destination.Login && !searchDrawerOpen
    var bottomBarHidden by remember { mutableStateOf(false) }
    val activeGridState = when (destination) {
        Destination.Browse -> feedGrid
        Destination.Search -> searchGrid
        Destination.Popular -> popularGrid
        Destination.Bookmarks -> bookmarksGrid
        Destination.Favorites -> favoritesGrid
        Destination.Downloads, Destination.Account, Destination.Login -> null
    }
    LaunchedEffect(activeGridState) {
        val grid = activeGridState ?: return@LaunchedEffect
        var previousIndex = grid.firstVisibleItemIndex
        var previousOffset = grid.firstVisibleItemScrollOffset
        snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }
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
    LaunchedEffect(destination, overlay) { bottomBarHidden = false }
    val showBottomBar = barVisible && !bottomBarHidden
    val shell: @Composable (Destination, Boolean) -> Unit = { target, preview ->
        val browse = target == Destination.Browse
        val searchPage = target == Destination.Search
        val popular = target == Destination.Popular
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
                        relatedStack = emptyList()
                        opened = null
                        openedExternal = null
                        openPoolId = poolId
                        openPoolStartPost = startPostId
                    },
                )
            } else {
                if (browse) DiscoveryFilters(feed.sort, feed.rankingPeriod, model.discovery::setSort, model.discovery::setRankingPeriod)
                if (popular) PopularCalendar(board.period, model::loadPopular)
                if (accountPage) {
                    AccountScreen(
                        account, safeOnly, remote || loginPage, model::login, model::logout, model::setSafeOnly,
                        actions, model::setCardActions,
                        tagDisplay, model::setTagDisplay,
                        mediaPreferences, model::setMediaPreferences,
                        cornerRadiusScale, model::previewCornerRadiusScale, model::persistCornerRadiusScale,
                        model.preferences,
                        checkOnStartup = checkOnStartup,
                        setCheckOnStartup = updates::setCheckOnStartup,
                        about = { about = true },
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
                        posts = visiblePosts, saved = savedIds, state = grid,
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
                        refresh = refresh,
                        open = {
                            relatedStack = emptyList()
                            opened = it.id
                        }, bookmark = model::toggleBookmark,
                        actions = actions,
                        pendingFavorites = account.pendingFavoriteIds,
                        showStats = prefs.showStats,
                        filtered = visiblePosts.isEmpty() && rawPosts.isNotEmpty(),
                        favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                        toolbarBottomPadding = if (showBottomBar) 108.dp else 24.dp,
                    )
                }
            }
        }
        val barOnPage = !useRail && target != Destination.Account && target != Destination.Downloads && !loginPage
        val snackbar: @Composable () -> Unit = { if (!preview) SnackbarHost(snacks) }
        if (searchPage) {
            SearchScreen(
                model = model,
                searchState = matches,
                safeOnly = safe,
                openMenu = openMenu,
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
                    GalleryTopBar(
                        destination = target,
                        hint = target.hint(feed.sort, board.period.scale),
                        openDrawer = openMenu,
                        today = if (popular) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                        refresh = refresh,
                    )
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
    val pageTarget = PageTarget(destination, about, post?.id, openPoolId)
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !overlay,
        drawerContent = {
            LibraryDrawer(drawer, destination, account, saved.size,
                downloading = downloadRecords.values.count { it.state == DownloadState.DOWNLOADING },
                about = {
                    scope.launch { drawer.close(); about = true }
                }, navigate = ::navigate)
        },
    ) {
        BackdropBlurBox(
            blurEnabled = bottomBarBlur && showBottomBar,
            modifier = Modifier.fillMaxSize(),
            overlay = { state ->
                if (barVisible) AnimatedVisibility(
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
                    )
                }
            },
        ) {
            Row(Modifier.fillMaxSize()) {
                if (useRail && !overlay) AppNavigationRail(destination, ::navigate)
                Box(Modifier.weight(1f).fillMaxSize()) {
                    PredictivePage(
                        enabled = !drawer.isOpen && (overlay || destination != Destination.Browse),
                        back = ::goBack,
                        preview = { if (overlay || destination != previous) shell(previous, true) },
                    ) {
                        AnimatedContent(
            targetState = pageTarget,
            transitionSpec = {
                val forward = targetState.follows(initialState)
                slideInHorizontally(tween(320, easing = ExyzMotion.Emphasized)) {
                    if (forward) it else -it
                } togetherWith slideOutHorizontally(tween(320, easing = ExyzMotion.Emphasized)) {
                    if (forward) -it else it
                }
            },
            contentAlignment = Alignment.Center,
            label = "page transition",
        ) { target ->
            when {
                target.about -> AboutScreen(updates) { about = false }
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
                            close = ::closePool,
                        )
                    }
                }
                target.postId != null -> {
                    val targetPost = post?.takeIf { it.id == target.postId }
                        ?: visibleRelated.find { it.id == target.postId }
                        ?: posts.find { it.id == target.postId }
                        ?: openedExternal?.takeIf { it.id == target.postId }
                    if (targetPost != null) {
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
                                relatedStack = when {
                                    related.id == rootPost?.id -> emptyList()
                                    index >= 0 -> relatedStack.take(index + 1)
                                    else -> relatedStack + related
                                }
                            },
                        )
                    }
                }
                else -> shell(target.destination, false)
            }
        }
                    }
                }
            }
        }
    }
}

private data class PageTarget(
    val destination: Destination,
    val about: Boolean,
    val postId: Long?,
    val poolId: Long? = null,
) {
    val overlay: Boolean get() = about || postId != null || poolId != null

    fun follows(previous: PageTarget): Boolean = when {
        overlay != previous.overlay -> overlay
        overlay -> false
        else -> destination.ordinal > previous.destination.ordinal
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
) {
    TopAppBar(
        title = { PageTitle(stringResource(destination.label), hint) },
        navigationIcon = {
            IconButton(openDrawer) { Icon(Icons.Default.Menu, stringResource(R.string.open_menu)) }
        },
        actions = {
            if (today != null) TextButton(today) { Text(stringResource(R.string.popular_today)) }
            if (refresh != null) IconButton(refresh) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        },
    )
}
