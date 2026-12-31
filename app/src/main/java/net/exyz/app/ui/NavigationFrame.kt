package net.exyz.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.NavigationBackHandler
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadState
import net.exyz.app.model.AppSettings
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Site
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.SiteSession
import net.exyz.app.ui.gallery.PostGridScrollStates
import net.exyz.app.ui.media.LocalMediaCacheScope
import net.exyz.app.ui.media.MediaCacheScope
import net.exyz.app.ui.navigation.AppNavigationBar
import net.exyz.app.ui.navigation.AppNavigationRail
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.BackdropBlurBox
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.FloatingBottomBarVisibility
import net.exyz.app.ui.navigation.ImmersiveUiState
import net.exyz.app.ui.navigation.LibraryDrawer
import net.exyz.app.ui.navigation.LocalImmersiveUiState
import net.exyz.app.ui.navigation.appBottomBarHeight
import net.exyz.app.ui.navigation.backdropBlurSupported
import net.exyz.app.ui.navigation.isTopLevel
import net.exyz.app.ui.navigation.mainDestinations
import net.exyz.app.ui.theme.ExyzMotion

private const val DestinationMetadataKey = "exyz.destination"

internal fun destinationMetadata(destination: Destination): Map<String, Any> =
    mapOf(DestinationMetadataKey to destination)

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

internal class GalleryEntryState {
    // Search routes include their entry ID, even when two entries have the same query.
    val keyboardPosts = mutableStateMapOf<AppRoute, Long>()
    val hidden = mutableStateMapOf<AppRoute, Pair<GalleryLayoutMode, Boolean>>()
}

internal class GalleryChrome(
    val drawer: DrawerState,
    val layout: AdaptiveLayout,
    val snacks: SnackbarHostState,
    val bottomBarHeight: Dp,
    val reserveBottomBar: Boolean,
    private val barVisible: Boolean,
    val openMenu: () -> Unit,
    private val route: AppRoute,
    private val navigator: AppNavigator,
    private val bars: GalleryEntryState,
    val savedDrawerChanged: (Boolean) -> Unit,
) {
    val keyboardPost get() = bars.keyboardPosts[route]
    fun rememberKeyboardPost(id: Long?) {
        if (id == null) bars.keyboardPosts.remove(route)
        else if ((navigator.current as? AppRoute.PostDetail)?.postId == id) bars.keyboardPosts[route] = id
    }

    val bottomBarHidden get() = route in bars.hidden
    val showBottomBar get() = barVisible && !bottomBarHidden

    @Composable
    fun TrackScroll(active: Boolean, grid: PostGridScrollStates?, display: GalleryDisplaySettings) {
        if (!active) return
        val mode = display.layoutMode
        LaunchedEffect(bars, route, grid, mode, display.autoHideHeader) {
            val layoutKey = mode to display.autoHideHeader
            if (grid == null || bars.hidden[route] != layoutKey) bars.hidden.remove(route)
            if (grid == null) return@LaunchedEffect

            // A restored Search requests its anchor before the first populated layout. That
            // layout establishes a baseline, not a scroll in either direction.
            var previous: Pair<Int, Int>? = null
            snapshotFlow {
                val populated = when (mode) {
                    GalleryLayoutMode.MASONRY -> grid.masonry.layoutInfo.visibleItemsInfo.isNotEmpty()
                    GalleryLayoutMode.GRID -> grid.grid.layoutInfo.visibleItemsInfo.isNotEmpty()
                    GalleryLayoutMode.LIST -> grid.list.layoutInfo.visibleItemsInfo.isNotEmpty()
                }
                if (populated) grid.position(mode) else null
            }.collect { position ->
                val before = previous
                previous = position
                if (before != null && position == null) bars.hidden.remove(route)
                if (before != null && position != null) {
                    val forward = if (position.first != before.first) position.first > before.first
                        else position.second > before.second
                    if (forward) bars.hidden[route] = layoutKey else bars.hidden.remove(route)
                }
            }
        }
    }
}

@Composable
internal fun rememberGalleryEntryDecorators(): List<NavEntryDecorator<AppRoute>> {
    val siteViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "GalleryApp requires a per-Site ViewModelStoreOwner"
    }
    val saveableDecorator = rememberSaveableStateHolderNavEntryDecorator<AppRoute>()
    val viewModelDecorator = rememberViewModelStoreNavEntryDecorator<AppRoute>(siteViewModelStoreOwner)
    return remember(saveableDecorator, viewModelDecorator) {
        listOf(saveableDecorator, viewModelDecorator)
    }
}

// Gesture seeking bypasses timed animations and may have no MotionDurationScale in its host.
@Composable
private fun systemAnimationsEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    val key = Settings.Global.ANIMATOR_DURATION_SCALE
    fun enabled() = Settings.Global.getFloat(resolver, key, 1f) != 0f
    var animationsEnabled by remember(resolver) { mutableStateOf(enabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                animationsEnabled = enabled()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        animationsEnabled = enabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return animationsEnabled
}

@Composable
internal fun NavigationFrame(
    session: SiteSession,
    navigator: AppNavigator,
    backStack: NavBackStack<AppRoute>,
    entryDecorators: List<NavEntryDecorator<AppRoute>>,
    library: LibraryViewModel,
    downloads: DownloadCoordinator,
    settings: AppSettings,
    snacks: SnackbarHostState,
    selectSite: (Site) -> Unit,
    onNavigate: (Destination) -> Unit,
    onBack: () -> Unit,
    routes: (GalleryChrome) -> (AppRoute) -> NavEntry<AppRoute>,
) {
    val site = session.site
    val currentRoute = navigator.current
    val activeDestination = navigator.activeDestination()
    val account by session.account.collectAsStateWithLifecycle()
    val sessionEpoch by session.sessionEpoch.collectAsStateWithLifecycle()
    val drawer = key(sessionEpoch) { rememberDrawerState(DrawerValue.Closed) }
    val scope = rememberCoroutineScope()
    val systemMotionEnabled = systemAnimationsEnabled()
    val windowSize = LocalWindowInfo.current.containerDpSize
    val layout = remember(windowSize) { AdaptiveLayout(windowSize) }
    val useRail = layout.useNavigationRail
    val isTopLevel = currentRoute.isTopLevel
    var searchDrawerOpen by remember { mutableStateOf(false) }
    val bars = remember(session, sessionEpoch, windowSize) { GalleryEntryState() }
    LaunchedEffect(bars, currentRoute) {
        bars.hidden.keys.toList().filterNot { it in backStack }.forEach { bars.hidden.remove(it) }
        bars.keyboardPosts.keys.toList().filterNot { it in backStack }.forEach { bars.keyboardPosts.remove(it) }
    }
    val bottomBarHidden = currentRoute in bars.hidden
    val reserve = !useRail && settings.showBottomBar
    val barVisible = reserve && isTopLevel && !searchDrawerOpen &&
        activeDestination != Destination.Account && activeDestination != Destination.Downloads &&
        activeDestination != Destination.Login
    val openMenu: () -> Unit = { scope.launch { drawer.open() } }
    fun closeMenu() {
        if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) scope.launch { drawer.close() }
    }
    fun navigate(target: Destination) {
        onNavigate(target)
        if (navigator.current != currentRoute) {
            bars.hidden.remove(navigator.current)
            bars.keyboardPosts.remove(navigator.current)
        }
        closeMenu()
    }
    val chrome = GalleryChrome(
        drawer, layout, snacks, appBottomBarHeight(settings.bottomBarShowLabels), reserve,
        barVisible, openMenu, currentRoute, navigator, bars, { searchDrawerOpen = it },
    )
    val bottomBarBlur = settings.bottomBarBlur && backdropBlurSupported
    val immersiveUi = remember { ImmersiveUiState() }
    val mediaScope = remember(session, sessionEpoch) { MediaCacheScope(site, session.credentials.get()) }

    CompositionLocalProvider(LocalImmersiveUiState provides immersiveUi, LocalMediaCacheScope provides mediaScope) {
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = isTopLevel && !searchDrawerOpen,
            drawerContent = {
                val saved by library.bookmarks.collectAsStateWithLifecycle()
                val poolBookmarks by library.poolBookmarks.collectAsStateWithLifecycle()
                val downloadRecords by downloads.records.collectAsStateWithLifecycle()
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
                    blurEnabled = bottomBarBlur && chrome.showBottomBar && !useRail,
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
                                showLabels = settings.bottomBarShowLabels,
                            )
                        }
                    },
                ) {
                    val entries = rememberDecoratedNavEntries(
                        backStack = backStack,
                        entryDecorators = entryDecorators,
                        entryProvider = routes(chrome),
                    )
                    val scenes = rememberSceneState(
                        entries, sceneStrategies = listOf(SinglePaneSceneStrategy()), onBack = onBack,
                    )
                    val backEvents = rememberNavigationEventState(scenes)
                    NavigationBackHandler(scenes, backEvents, onBackCompleted = onBack)
                    // An idle state keeps NavDisplay from seeking to the previous scene before a committed back.
                    NavDisplay(
                        sceneState = scenes,
                        navigationEventState = if (settings.predictiveBackAnimation && systemMotionEnabled) backEvents
                            else rememberNavigationEventState(scenes),
                        transitionSpec = {
                            val fromDest = initialState.entries.lastOrNull()?.metadata?.get(DestinationMetadataKey) as? Destination
                            val toDest = targetState.entries.lastOrNull()?.metadata?.get(DestinationMetadataKey) as? Destination
                            val mainSwitch = fromDest != null && toDest != null && fromDest != toDest &&
                                fromDest in mainDestinations && toDest in mainDestinations
                            if (useRail && mainSwitch) {
                                val forward = toDest.ordinal > fromDest.ordinal
                                slideInVertically(tween(260, easing = ExyzMotion.Emphasized)) {
                                    if (forward) it else -it
                                } togetherWith slideOutVertically(tween(260, easing = ExyzMotion.Emphasized)) {
                                    if (forward) -it else it
                                }
                            } else {
                                slideInHorizontally(tween(260, easing = ExyzMotion.Emphasized)) { it } togetherWith
                                    slideOutHorizontally(tween(260, easing = ExyzMotion.Emphasized)) { -it }
                            }
                        },
                        popTransitionSpec = {
                            slideInHorizontally(tween(220, easing = ExyzMotion.Emphasized)) { -it } togetherWith
                                slideOutHorizontally(tween(220, easing = ExyzMotion.Emphasized)) { it }
                        },
                        predictivePopTransitionSpec = { _ ->
                            slideInHorizontally(tween(220, easing = LinearEasing)) { -it } togetherWith
                                slideOutHorizontally(tween(220, easing = LinearEasing)) { it }
                        },
                    )
                }
            }
        }
    }
    BackHandler(enabled = drawer.isOpen || drawer.targetValue == DrawerValue.Open) { closeMenu() }
}
