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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.AccountScreen
import net.exyz.app.ui.about.AboutScreen
import net.exyz.app.ui.gallery.DiscoveryFilters
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.post.PostDetailScreen
import net.exyz.app.ui.search.SearchScreen

@Composable
internal fun GalleryApp(model: GalleryViewModel) {
    val feed by model.uiState.collectAsStateWithLifecycle()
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
    val safe = feed.safeOnly || prefs.safe
    var destination by rememberSaveable { mutableStateOf(Destination.Browse) }
    var primary by rememberSaveable { mutableStateOf(Destination.Browse) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(drawer.isOpen, account.username, safe, waiting) {
        if (drawer.isOpen && account.signedIn && !waiting) model.loadDrawerAvatar()
    }
    var about by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    val feedGrid = rememberLazyStaggeredGridState()
    val bookmarksGrid = rememberLazyStaggeredGridState()
    val favoritesGrid = rememberLazyStaggeredGridState()
    val browse = destination == Destination.Browse
    val popular = destination == Destination.Popular
    val remote = destination == Destination.Favorites
    LaunchedEffect(popular, board.needsLoad, waiting) {
        if (popular && board.needsLoad && !waiting) model.loadPopular(board.period)
    }
    LaunchedEffect(board.period) { popularGrid.scrollToItem(0) }
    val login = destination == Destination.Login
    val showAccount = login || destination == Destination.Account || remote && !account.signedIn
    val source = when (destination) {
        Destination.Browse -> feed.posts
        Destination.Popular -> board.posts
        Destination.Bookmarks -> saved
        Destination.Favorites -> account.favorites
        Destination.Account, Destination.Login -> emptyList()
    }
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
        if (target == Destination.Browse || target == Destination.Popular) primary = target
        destination = target
        opened = null
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    LaunchedEffect(login, account.signedIn) {
        if (login && account.signedIn) navigate(primary)
    }
    fun search(query: String) {
        searching = false
        navigate(Destination.Browse)
        model.submitSearch(query)
    }
    fun closeSearch() {
        searching = false
        model.dismissSuggestions()
    }
    fun goBack() {
        when {
            about -> about = false
            searching -> closeSearch()
            post != null -> opened = null
            destination != primary -> navigate(primary)
            popular -> navigate(Destination.Browse)
            else -> search("")
        }
    }
    val context = LocalContext.current
    LaunchedEffect(account.error, showAccount, remote, post?.id) {
        if (!showAccount && (!remote || post != null)) account.error?.let {
            snacks.showSnackbar(context.getString(it))
            model.clearAccountError()
        }
    }
    LaunchedEffect(feed.loading) { if (feed.loading) feedGrid.scrollToItem(0) }
    LaunchedEffect(account.favoritesLoading) { if (account.favoritesLoading) favoritesGrid.scrollToItem(0) }

    val overlay = about || searching || post != null
    val previous = when {
        overlay -> destination
        destination != primary -> primary
        else -> Destination.Browse
    }
    val shell: @Composable (Destination, Boolean) -> Unit = { destination, preview ->
        val browse = destination == Destination.Browse
        val popular = destination == Destination.Popular
        val remote = destination == Destination.Favorites
        val visiblePosts = when {
            !preview || overlay -> posts
            waiting -> emptyList()
            else -> remember(destination, feed.posts, board.posts, safe, rules) {
                (if (popular) board.posts else feed.posts).filter { (!safe || it.rating == "s") && !rules.hides(it) }
            }
        }
        ModalNavigationDrawer(
            drawerState = drawer,
            drawerContent = {
                LibraryDrawer(drawer, destination, account, saved.size, about = {
                    scope.launch { drawer.close(); about = true }
                }, navigate = ::navigate)
            },
        ) {
            val useRail = LocalConfiguration.current.screenWidthDp >= 600
            Row {
                if (useRail) AppNavigationRail(destination, ::navigate)
                Scaffold(
                    snackbarHost = { if (!preview) SnackbarHost(snacks) },
                    topBar = {
                        GalleryTopBar(
                            destination = destination,
                            query = feed.query,
                            hint = destination.hint(feed.sort, board.period.scale),
                            openDrawer = { scope.launch { drawer.open() } },
                            clearSearch = { search("") },
                            openSearch = { searching = true },
                            today = if (popular) ({ model.loadPopular(PopularPeriod(scale = board.period.scale)) }) else null,
                            refresh = when {
                                browse -> model::refresh
                                popular -> { { model.loadPopular(board.period) } }
                                remote && account.signedIn -> model::refreshFavorites
                                else -> null
                            },
                        )
                    },
                    bottomBar = { if (!useRail) AppNavigationBar(destination, ::navigate) },
                ) { padding ->
                    PageEntrance(destination, Modifier.padding(padding).consumeWindowInsets(padding), animate = !preview) {
                        if (browse) DiscoveryFilters(feed.sort, feed.rankingPeriod, model::setSort, model::setRankingPeriod)
                        if (popular) PopularCalendar(board.period, model::loadPopular)
                        if (showAccount && (!preview || overlay)) {
                            AccountScreen(
                                account, feed.safeOnly, remote || login, model::login, model::logout, model::setSafeOnly,
                                actions, model::setCardActions,
                                tagDisplay, model::setTagDisplay,
                                mediaPreferences, model::setMediaPreferences,
                                model.preferences,
                                about = { about = true },
                            )
                        } else if (waiting) {
                            if (prefState.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else {
                                Text(stringResource(prefState.error ?: R.string.network_error), Modifier.padding(16.dp))
                                Button(model.preferences::refresh, Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.retry)) }
                            }
                        } else {
                            val grid = when (destination) {
                                Destination.Browse -> feedGrid
                                Destination.Popular -> popularGrid
                                Destination.Bookmarks -> bookmarksGrid
                                else -> favoritesGrid
                            }
                            PostGrid(
                                posts = visiblePosts, saved = savedIds, state = grid,
                                loading = when {
                                    popular -> board.needsLoad || board.loading
                                    browse -> feed.loading
                                    remote -> account.favoritesLoading
                                    else -> false
                                },
                                page = if (browse) feed.page else account.favoritesPage,
                                ranked = popular || browse && feed.sort == SortMode.TOP_SCORE,
                                hasMore = when { browse -> !feed.endReached; remote -> !account.favoritesEndReached; else -> false },
                                error = when { popular -> board.error; browse -> feed.error; remote -> account.error; else -> null },
                                empty = when {
                                    popular -> R.string.popular_empty
                                    browse -> R.string.empty_search
                                    remote -> R.string.empty_favorites
                                    else -> R.string.empty_bookmarks
                                },
                                more = { if (!preview) { if (browse) model.loadMore() else model.loadMoreFavorites() } },
                                retry = {
                                    when {
                                        popular -> model.loadPopular(board.period)
                                        browse -> model.refresh()
                                        remote -> model.refreshFavorites()
                                    }
                                },
                                open = { opened = it.id }, bookmark = model::toggleBookmark,
                                actions = actions,
                                pendingFavorites = account.pendingFavoriteIds,
                                showStats = prefs.showStats,
                                filtered = posts.isEmpty() && source.isNotEmpty(),
                                favorite = { if (account.signedIn) model.toggleFavorite(it) else navigate(Destination.Login) },
                            )
                        }
                    }
                }
            }
        }
    }
    key(destination, about, searching, post?.id) {
        PredictivePage(
            enabled = !drawer.isOpen && (overlay || !browse || feed.query.isNotBlank()),
            back = ::goBack,
            preview = { if (overlay || destination != previous) shell(previous, true) },
        ) {
            when {
                about -> PageEntrance(destination) { AboutScreen { about = false } }
                searching -> PageEntrance(destination) { SearchScreen(model, feed.query, ::closeSearch, ::search) }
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
                        query = if (browse) feed.query else "",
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
    query: String,
    hint: Int,
    openDrawer: () -> Unit,
    clearSearch: () -> Unit,
    openSearch: () -> Unit,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
) {
    val browse = destination == Destination.Browse
    TopAppBar(
        title = {
            PageTitle(if (browse && query.isNotBlank()) query else stringResource(destination.label), hint)
        },
        navigationIcon = {
            IconButton(openDrawer) { Icon(Icons.Default.Menu, stringResource(R.string.open_menu)) }
        },
        actions = {
            if (browse && query.isNotBlank()) IconButton(clearSearch) {
                Icon(Icons.Default.Close, stringResource(R.string.clear_search))
            }
            if (today != null) TextButton(today) { Text(stringResource(R.string.popular_today)) }
            if (browse) IconButton(openSearch) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
            if (refresh != null) IconButton(refresh) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        },
    )
}
