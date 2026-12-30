package net.exyz.app.ui.post

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.downloadKey
import net.exyz.app.data.passesContentFilter
import net.exyz.app.data.toArtworkPool
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.passesContentFilter
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PostBrowsingSequences
import net.exyz.app.state.PostDetailViewModel
import net.exyz.app.state.PostVisitJournal
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.ui.account.isActionableAccountError
import net.exyz.app.ui.account.retryWaitText
import net.exyz.app.ui.cachedFilterNotice
import net.exyz.app.ui.gallery.BookmarkPickerState
import net.exyz.app.ui.gallery.PostLists
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.navigation.RouteFallbackScreen
import net.exyz.app.ui.pools.poolPosts
import net.exyz.app.ui.pools.rememberOfflineNotesResolver
import net.exyz.app.ui.savedPoolIds
import net.exyz.app.ui.savedPostIds

@Composable
internal fun PostDetailRoute(
    route: AppRoute.PostDetail,
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    libraryVm: LibraryViewModel,
    subscriptionsVm: SubscriptionsViewModel,
    navigator: AppNavigator,
    visits: PostVisitJournal,
    postLists: PostLists,
    sequences: PostBrowsingSequences,
    profileOrigin: ProfileUploadsViewModel?,
    bookmarkPicker: BookmarkPickerState,
    snacks: SnackbarHostState,
    wideLayout: Boolean,
    loginReturn: Boolean,
    finishLoginReturn: () -> Unit,
) {
    val site = session.site
    val siteSession = session.session
    val sessionEpoch = siteSession.sessionEpoch.collectAsStateWithLifecycle().value
    val offlineNotesResolver = rememberOfflineNotesResolver(session, downloads)
    val uploadOwner = navigator.uploadOwner(route)
    val detailVm: PostDetailViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PostDetailViewModel(
                    siteSession = siteSession,
                    postId = route.postId,
                    fromDownload = route.source == PostDetailSource.DOWNLOADS,
                    uploadOwner = uploadOwner,
                    revalidateOnOpen = loginReturn,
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
    LaunchedEffect(profileOrigin, detailState.post, detailState.error) {
        if (detailState.post != null || detailState.error == R.string.denied ||
            detailState.error == R.string.not_found) {
            profileOrigin?.applyDetail(route.postId, detailState.post)
        }
    }

    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by siteSession.safeOnly.collectAsStateWithLifecycle()
    val waiting = !prefState.filterReady
    val safe = prefState.effectiveSafe(safeOnly)
    val prefs = prefState.value
    val rules = prefs.rules
    val revokedIds by siteSession.postCache.revokedIds.collectAsStateWithLifecycle()
    val deniedIds by siteSession.poolCoordinator.deniedIds.collectAsStateWithLifecycle()
    val downloadRecords by downloads.records.collectAsStateWithLifecycle()
    val targetPost = detailState.post?.takeIf {
        !waiting && it.site == site && it.id !in revokedIds &&
            it.passesContentFilter(safe, rules, prefs.blockAuthors, uploadOwner) &&
            (route.source != PostDetailSource.DOWNLOADS || it.id !in deniedIds &&
                downloadRecords[downloadKey(it)]?.passesContentFilter(safe, rules, prefs.blockAuthors) == true)
    }
    var presented by rememberSaveable { mutableStateOf(loginReturn) }
    val accessError = if (waiting) prefState.error else detailState.error
    LaunchedEffect(route, targetPost, navigator.current, accessError, detailState.vote.checking, loginReturn, waiting) {
        synchronized(siteSession) {
            if (navigator.current != route || sessionEpoch != siteSession.epoch.get()) return@synchronized
            if (loginReturn) {
                if (accessError.isActionableAccountError() || accessError == R.string.filtered_post ||
                    accessError == R.string.not_found || (!waiting && detailState.post != null && targetPost == null)
                ) {
                    finishLoginReturn()
                    navigator.rejectLoginReturn()
                    return@synchronized
                }
            }
            val post = targetPost?.takeIf {
                detailVm.comments != null && detailVm.isPostPermitted(it) &&
                    it.id !in siteSession.postCache.revokedIds.value &&
                    (route.source != PostDetailSource.DOWNLOADS ||
                        downloads.localRecord(it.id, site)?.let(siteSession::canReadOffline) == true)
            }
            if (post != null) {
                if (loginReturn) finishLoginReturn()
                presented = true
                visits.take(route, post)?.let { visit ->
                    try {
                        libraryVm.recordBrowsingHistory(visit.post)
                    } finally {
                        subscriptionsVm.onPostVisit(visit)
                    }
                }
            } else if (!waiting && !detailState.vote.checking && (detailState.error != null || targetPost != null)) {
                visits.retain(null)
            }
        }
    }
    val commentsThread = detailVm.comments
    if (targetPost != null && commentsThread != null) {
        val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
        val account by siteSession.account.collectAsStateWithLifecycle()
        val subscribedArtists by subscriptionsVm.subscribedArtistTags.collectAsStateWithLifecycle()
        val poolPolicy = remember(safe, rules, prefs.blockAuthors, waiting, revokedIds, deniedIds) {
            prefState.poolReadingPolicy(safeOnly, revokedIds, deniedIds)
        }
        val traversal = postLists.traversal(route, profileOrigin, navigator.hasLiveOrigin(route))
        val (previousPost, nextPost) = traversal.neighbors
        PostDetailScreen(
            post = targetPost,
            openProfile = { id, name -> navigator.openUserProfile(id, name) },
            downloads = downloads,
            canReadOffline = siteSession::canReadOffline,
            defaultDownloadLocation = appSettings.downloadPreferences.location,
            playbackVolume = appSettings.playbackVolume,
            playbackLoop = appSettings.playbackLoop,
            wideLayout = wideLayout,
            saved = targetPost.id in libraryVm.savedPostIds(),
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
            chooseBookmarkFolder = { bookmarkPicker.open(targetPost, uploadOwner) },
            favorite = {
                if (account.signedIn) detailVm.toggleFavorite() else navigator.openLogin()
            },
            search = { navigator.openSearch(it) },
            query = if (route.source == PostDetailSource.SEARCH) navigator.activeSearchQuery() else "",
            tagDisplay = appSettings.contentFor(site).tagDisplay,
            mediaPreferences = appSettings.mediaPreferences,
            preferences = prefState.fullPreferences,
            policy = poolPolicy,
            cachedNotice = cachedFilterNotice(prefState, siteSession.preferences::refresh),
            updateTags = { display ->
                settingsStore.edit { s -> s.updateContent(site) { it.copy(tagDisplay = display) } }
            },
            loadCounts = siteSession::tagCounts,
            accountName = account.username,
            loadRelated = { q -> siteSession.poolPosts(if (safe) "$q rating:s" else q) },
            loadPool = { id -> siteSession.loadPool(id).toArtworkPool() },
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
                synchronized(siteSession) {
                    if (navigator.current != route || sessionEpoch != siteSession.epoch.get() ||
                        !detailVm.isPostPermitted(targetPost) || targetPost.id in siteSession.postCache.revokedIds.value ||
                        neighbor.id in siteSession.postCache.revokedIds.value) return@open
                    if (!navigator.hasLiveOrigin(route)) return@open
                    val listed = traversal.select(neighbor.id) ?: return@open
                    val post = sequences.permitted(listed) ?: return@open
                    siteSession.postCache.put(post)
                    navigator.replaceTopPost(post.id)
                }
            },
            subscribedArtists = subscribedArtists,
            onToggleArtistSubscription = { tag ->
                if (tag in subscribedArtists) subscriptionsVm.unsubscribeArtist(tag)
                else subscriptionsVm.subscribeArtist(tag)
            },
            bookmarkedPoolIds = libraryVm.savedPoolIds(),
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
                retryAfter > 0 -> retryWaitText(retryAfter)
                waiting -> stringResource(prefState.error ?: R.string.network_error)
                else -> stringResource(detailState.error ?: R.string.download_details_failed)
            },
            onBack = { navigator.pop() },
            onRetry = when {
                retryAfter > 0 -> null
                waiting -> siteSession.preferences::refresh
                else -> ({
                    detailVm.retry()
                    if (!presented && !loginReturn) visits.open(route)
                })
            },
            onLogin = if (accessError.isActionableAccountError())
                navigator::openLogin else null,
        )
    }
}
