package net.exyz.app.ui.pools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PoolDetailViewModel
import net.exyz.app.state.PoolsViewModel
import net.exyz.app.state.SiteSession
import net.exyz.app.state.parsePoolIdBatchQuery
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.cachedFilterNotice
import net.exyz.app.ui.gallery.BookmarkPickerState
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.RouteFallbackScreen
import net.exyz.app.ui.post.ArtworkConnectionsCache
import net.exyz.app.ui.post.ArtworkPoolReader
import net.exyz.app.ui.post.PoolDownloadAction
import net.exyz.app.ui.post.rememberPoolDownloadAction
import net.exyz.app.ui.rememberPoolPolicy
import net.exyz.app.ui.savedPoolIds
import net.exyz.app.ui.savedPostIds

internal suspend fun SiteSession.poolPosts(query: String): List<Post> {
    val requestSession = epoch.get()
    val ids = parsePoolIdBatchQuery(query)
    if (ids != null) {
        val batch = poolCoordinator.loadPosts(ids, requestSession = requestSession)
        batch.error?.let { throw it }
        return ids.mapNotNull(batch.postsById::get)
    }
    return galleryGateway.search(
        query,
        1,
        GalleryDisplaySettings.DEFAULT_PAGE_SIZE,
        credentials.get(),
    ) { requestSession == epoch.get() }.filter { it.site == site }
}

@Composable
internal fun rememberOfflineNotesResolver(
    session: SiteSessionContainer,
    downloads: DownloadCoordinator,
): OfflineNotesResolver = remember(session, session.site) {
    OfflineNotesResolver(
        repository = session.offlineNotesRepository,
        site = session.site,
        shouldPersist = { post -> downloads.localRecord(post) != null },
    )
}

@Composable
internal fun rememberSitePoolDownloadAction(
    session: SiteSessionContainer,
    downloads: DownloadCoordinator,
    sessionEpoch: Long,
): PoolDownloadAction {
    val siteSession = session.session
    val policy = siteSession.rememberPoolPolicy()
    return key(sessionEpoch) {
        rememberPoolDownloadAction(
            loadPool = { id -> siteSession.loadPool(id).toArtworkPool() },
            loadRelated = siteSession::poolPosts,
            policy = policy,
            downloads = downloads,
        )
    }
}

@Composable
internal fun PoolBrowserRoute(
    poolsVm: PoolsViewModel,
    libraryVm: LibraryViewModel,
    session: SiteSessionContainer,
    navigator: AppNavigator,
) {
    val siteSession = session.session
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    ReaderPreferenceGate(prefState, siteSession.preferences::refresh, login = navigator::openLogin) {
        PoolBrowserScreen(
            poolsVm.controller,
            policy = siteSession.rememberPoolPolicy(),
            bookmarkedIds = libraryVm.savedPoolIds(),
            onToggleBookmark = libraryVm::togglePoolBookmark,
            onOpenPool = { pool ->
                siteSession.poolCache.put(pool)
                navigator.openPoolDetail(pool.id, fromBookmark = false)
            },
        )
    }
}

@Composable
internal fun PoolDetailRoute(
    route: AppRoute.PoolDetail,
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    downloadsReady: Boolean,
    libraryVm: LibraryViewModel,
    navigator: AppNavigator,
    bookmarkPicker: BookmarkPickerState,
    poolDownloadAction: PoolDownloadAction,
) {
    val site = session.site
    val siteSession = session.session
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    val waiting = !prefState.filterReady
    if (waiting) {
        ReaderPreferenceGate(prefState, siteSession.preferences::refresh, login = navigator::openLogin) {}
        return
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
    val detail = poolDetailState.pool
    if (detail == null) {
        RouteFallbackScreen(
            loading = poolDetailState.loading || poolDetailState.error == null,
            errorText = stringResource(poolDetailState.error ?: R.string.network_error),
            onBack = { navigator.pop() },
        )
        return
    }
    val policy = siteSession.rememberPoolPolicy()
    val orderRefreshFailed by poolDetailVm.orderRefreshFailed.collectAsStateWithLifecycle()
    val downloadRecords by downloads.records.collectAsStateWithLifecycle()
    val fallback = !detail.orderKnown && orderRefreshFailed && downloadsReady
    val localRecords = remember(fallback, detail.id, downloadRecords, site) {
        if (fallback) downloadedPoolRecords(downloadRecords.values, site, detail.id).takeIf { it.isNotEmpty() } else null
    }
    val useLocal = localRecords != null
    val local = rememberOfflinePoolPages(localRecords, policy, downloads::displayUri)
    LaunchedEffect(local.posts, site, detail) {
        if (useLocal && !local.loading && poolDetailVm.detailController.state.value.pool == detail) {
            poolDetailVm.detailController.open(detail, site, localPosts = local.posts)
        }
    }
    LaunchedEffect(detail, policy.safe, policy.rules, waiting, useLocal) {
        if (!useLocal && !waiting && detail.orderKnown) {
            session.libraries.poolBookmarks.refresh(detail, null, null, updateCover = false)
        }
    }
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val account by siteSession.account.collectAsStateWithLifecycle()
    val progressItems by libraryVm.readingProgress.collectAsStateWithLifecycle(libraryVm.readingProgress.replayCache.lastOrNull())
    val readingProgress = remember(progressItems, detail.id) { progressItems?.lastOrNull { it.poolId == detail.id } }
    PoolDetailScreen(
        pool = detail,
        site = site,
        openProfile = { id, name -> navigator.openUserProfile(id, name) },
        controller = poolDetailVm.detailController,
        downloadAction = poolDownloadAction,
        saved = libraryVm.savedPostIds(),
        display = appSettings.galleryDisplay,
        showStats = prefState.fullPreferences?.showStats == true,
        policy = policy,
        pendingFavorites = account.pendingFavoriteIds,
        back = { navigator.pop() },
        openPost = { tapped -> navigator.openPoolReader(detail.id, tapped.id, offlineOnly = useLocal) },
        onStartReading = { startPostId -> navigator.openPoolReader(detail.id, startPostId, offlineOnly = useLocal) },
        poolBookmarked = detail.id in libraryVm.savedPoolIds(),
        onTogglePoolBookmark = { libraryVm.togglePoolBookmark(detail) },
        localPosts = local.posts,
        localPagesFiltered = local.allFiltered,
        localPositions = local.positions,
        localDisplayUris = local.displayUris,
        loadingPool = poolDetailState.loading || local.loading,
        orderError = poolDetailState.error,
        retryOrder = poolDetailVm::retry,
        readingProgress = readingProgress,
        progressReady = progressItems != null,
        bookmark = libraryVm::toggleBookmark,
        chooseBookmarkFolder = bookmarkPicker::open,
        favorite = {
            if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin()
        },
        manageController = false,
    )
}

@Composable
internal fun PoolReaderRoute(
    route: AppRoute.PoolReader,
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    downloadsReady: Boolean,
    libraryVm: LibraryViewModel,
    navigator: AppNavigator,
) {
    val site = session.site
    val siteSession = session.session
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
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
        val policy = siteSession.rememberPoolPolicy().copy(offlineOnly = route.offlineOnly)
        val sessionEpoch by siteSession.sessionEpoch.collectAsStateWithLifecycle()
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
        val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
        val poolBookmarks by libraryVm.poolBookmarks.collectAsStateWithLifecycle()
        val offlineNotesResolver = rememberOfflineNotesResolver(session, downloads)
        ArtworkPoolReader(
            site = site,
            poolId = route.poolId,
            currentPost = route.startPostId,
            entered = entered,
            policy = policy,
            cachedNotice = cachedFilterNotice(prefState, siteSession.preferences::refresh),
            media = appSettings.mediaPreferences,
            cache = cache,
            noteCache = siteSession.notesCache,
            loadPool = { id ->
                val pool = siteSession.loadPool(id, epoch)
                if (pool.orderKnown) version = coordinator.freezeOrderSnapshot(pool, forceRefresh = true).orderVersion
                pool.toArtworkPool()
            },
            loadNotes = { post -> siteSession.galleryGateway.notes(post.id, siteSession.credentials.get()) },
            loadOfflineNotes = offlineNotesResolver::loadOffline,
            onRefreshNotes = { postId -> downloads.refreshOfflineNotesSingle(site, postId) },
            showNotes = appSettings.showNotes,
            onToggleShowNotes = settingsStore::setShowNotes,
            sessionEpoch = epoch,
            orderVersion = version ?: 0L,
            policyCurrent = {
                navigator.current === route && siteSession.isPolicyCurrent(epoch, policy) &&
                    (version == null || coordinator.currentOrderVersion(route.poolId) == version)
            },
            loadBatch = { ids -> coordinator.loadPosts(ids, route.poolId, version, epoch) },
            confirmSinglePost = { id -> coordinator.confirmSinglePost(id, epoch, route.poolId, version) },
            onPageSettled = libraryVm::recordPoolReadingProgress,
            loadProgress = session.libraries.readingProgress::load,
            knownPoolPostCount = poolBookmarks.firstOrNull { it.poolId == route.poolId }?.postCount,
            close = { navigator.pop() },
            poolBookmarked = route.poolId in libraryVm.savedPoolIds(),
            onTogglePoolBookmark = { libraryVm.togglePoolBookmark(it) },
            downloadRecords = downloads.records,
            resolveDisplayUri = downloads::displayUri,
        )
    }
}
