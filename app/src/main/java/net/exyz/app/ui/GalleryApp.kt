package net.exyz.app.ui

import net.exyz.app.ui.navigation.PredictivePage
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Blacklist
import net.exyz.app.ui.gallery.PopularCalendar
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.about.openWeb
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.navigation.mainDestinations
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
    val board by model.popular.state.collectAsStateWithLifecycle()
    val popularGrid = rememberLazyStaggeredGridState()
    val saved by model.bookmarks.collectAsStateWithLifecycle()
    val account by model.account.collectAsStateWithLifecycle()
    val prefState by model.preferences.state.collectAsStateWithLifecycle()
    val prefs = prefState.value
    val rules = remember(prefs.blocked) { Blacklist(prefs.blocked) }
    val waiting = account.signedIn && prefs.id == 0L
    val safe = safeOnly || prefs.safe
    var destination by rememberSaveable { mutableStateOf(Destination.Browse) }
    var primary by rememberSaveable { mutableStateOf(Destination.Browse) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(drawer.isOpen, account.username, safe, waiting) {
        if (drawer.isOpen && account.signedIn && !waiting) model.loadDrawerAvatar()
    }
    var about by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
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
        Destination.Account, Destination.Login -> emptyList()
    }
    val source = sourceFor(destination)
    val posts = remember(source, safe, rules, waiting) {
        if (waiting) emptyList() else source.filter { (!safe || it.rating == "s") && !rules.hides(it) }
    }
    val savedIds = remember(saved) { saved.mapTo(hashSetOf()) { it.id } }
    val post = opened?.let { id -> posts.find { it.id == id } }
    LaunchedEffect(post?.id) {
        if (destination == Destination.Bookmarks && post != null && post.tagGroups.isEmpty() && post.tags.isNotEmpty()) {
            model.restoreTagGroups(post.id)
        }
    }
    val snacks = remember { SnackbarHostState() }
    fun navigate(target: Destination) {
        if (destination == Destination.Search && target != destination) model.dismissSuggestions()
        if (target in mainDestinations) primary = target
        destination = target
        opened = null
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    LaunchedEffect(login, account.signedIn) {
        if (login && account.signedIn) navigate(primary)
    }
    fun search(query: String) {
        navigate(Destination.Search)
        model.submitSearch(query)
    }
    fun goBack() {
        when {
            about -> about = false
            post != null -> opened = null
            destination != primary -> navigate(primary)
            else -> navigate(Destination.Browse)
        }
    }
    val context = LocalContext.current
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
            snacks.showSnackbar(context.getString(it))
            model.clearAccountError()
        }
    }
    LaunchedEffect(feed.loading) { if (feed.loading) feedGrid.scrollToItem(0) }
    LaunchedEffect(matches.loading, matches.query, matches.filters) { if (matches.loading) searchGrid.scrollToItem(0) }
    LaunchedEffect(account.favoritesLoading) { if (account.favoritesLoading) favoritesGrid.scrollToItem(0) }

    val overlay = about || post != null
    val previous = when {
        overlay -> destination
        destination != primary -> primary
        else -> Destination.Browse
    }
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
            else -> null
        }
        val rawPosts = if (target == destination) source else sourceFor(target)
        val visiblePosts = if (target == destination) posts else remember(rawPosts, safe, rules, waiting) {
            if (waiting) emptyList() else rawPosts.filter { (!safe || it.rating == "s") && !rules.hides(it) }
        }
        val pageContent: @Composable () -> Unit = {
            if (browse) DiscoveryFilters(feed.sort, feed.rankingPeriod, model.discovery::setSort, model.discovery::setRankingPeriod)
            if (popular) PopularCalendar(board.period, model::loadPopular)
            if (accountPage) {
                AccountScreen(
                    account, safeOnly, remote || loginPage, model::login, model::logout, model::setSafeOnly,
                    actions, model::setCardActions,
                    tagDisplay, model::setTagDisplay,
                    mediaPreferences, model::setMediaPreferences,
                    model.preferences,
                    checkOnStartup = checkOnStartup,
                    setCheckOnStartup = updates::setCheckOnStartup,
                    about = { about = true },
                )
            } else if (waiting) {
                if (prefState.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    Text(stringResource(prefState.error ?: R.string.network_error), Modifier.padding(16.dp))
                    Button(model.preferences::refresh, Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.retry)) }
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
                    open = { opened = it.id }, bookmark = model::toggleBookmark,
                    actions = actions,
                    pendingFavorites = account.pendingFavoriteIds,
                    showStats = prefs.showStats,
                    filtered = visiblePosts.isEmpty() && rawPosts.isNotEmpty(),
                    favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                )
            }
        }
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = !preview && (!searchPage || !drawer.isClosed),
            drawerContent = {
                LibraryDrawer(drawer, target, account, saved.size, about = {
                    scope.launch { drawer.close(); about = true }
                }, navigate = ::navigate)
            },
        ) {
            val useRail = LocalConfiguration.current.screenWidthDp >= 600
            val openMenu: () -> Unit = { scope.launch { drawer.open() } }
            val rail: @Composable () -> Unit = { if (useRail) AppNavigationRail(target, ::navigate) }
            val navigation: @Composable () -> Unit = { if (!useRail) AppNavigationBar(target, ::navigate) }
            val snackbar: @Composable () -> Unit = { if (!preview) SnackbarHost(snacks) }
            if (searchPage) {
                SearchScreen(
                    model = model,
                    searchState = matches,
                    safeOnly = safe,
                    openMenu = openMenu,
                    gesturesEnabled = !preview && drawer.isClosed && drawer.targetValue == DrawerValue.Closed,
                    navigationRail = rail,
                    bottomBar = navigation,
                    snackbarHost = snackbar,
                    results = pageContent,
                )
            } else {
                Row {
                    rail()
                    Scaffold(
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
                        bottomBar = navigation,
                    ) { padding ->
                        PageEntrance(target, Modifier.padding(padding).consumeWindowInsets(padding),
                            animate = !preview, content = pageContent)
                    }
                }
            }
        }
    }
    key(destination, about, post?.id) {
        PredictivePage(
            enabled = !drawer.isOpen && (overlay || destination != Destination.Browse),
            back = ::goBack,
            preview = { if (overlay || destination != previous) shell(previous, true) },
        ) {
            when {
                about -> PageEntrance(destination) { AboutScreen(updates) { about = false } }
                post != null -> PageEntrance(destination) {
                    PostDetailScreen(
                        post = post,
                        saved = post.id in savedIds,
                        favoritePending = post.id in account.pendingFavoriteIds,
                        thread = model.comments,
                        signedIn = account.signedIn,
                        login = { navigate(Destination.Login) },
                        snacks = snacks,
                        back = { opened = null },
                        bookmark = { model.toggleBookmark(post) },
                        favorite = { if (account.signedIn) model.toggleFavorite(post) else navigate(Destination.Login) },
                        search = ::search,
                        query = if (destination == Destination.Search) matches.query else "",
                        tagDisplay = tagDisplay,
                        mediaPreferences = mediaPreferences,
                        preferences = prefs,
                        rules = rules,
                        updateTags = model::setTagDisplay,
                        loadCounts = model::tagCounts,
                    )
                }
                else -> shell(destination, false)
            }
        }
    }
}

@Composable
private fun PageEntrance(page: Destination, modifier: Modifier = Modifier, animate: Boolean = true, content: @Composable () -> Unit) {
    val progress = remember(page) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(page) { progress.animateTo(1f, tween(190)) }
    Column(modifier.fillMaxSize().graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 10.dp.toPx()
    }) { content() }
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
