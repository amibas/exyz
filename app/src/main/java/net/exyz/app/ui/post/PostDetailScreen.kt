package net.exyz.app.ui.post

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.filled.KeyboardArrowUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import net.exyz.app.ui.navigation.PageTitle
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.downloadKey
import net.exyz.app.model.DownloadLocation
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.runOfflineNotesRefresh
import net.exyz.app.ui.downloads.message
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.model.displayArtists
import net.exyz.app.model.Note
import net.exyz.app.model.supportsNotes
import net.exyz.app.model.Post
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.VideoSource
import net.exyz.app.model.displayVideoSources
import net.exyz.app.model.resolveVideoSource
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.PoolPageRequest
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.TagDisplay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.state.CommentThread
import net.exyz.app.model.VoteDirection
import net.exyz.app.state.VoteState
import net.exyz.app.ui.gallery.BookmarkIcon
import net.exyz.app.ui.gallery.FavoriteHeartColor
import net.exyz.app.ui.gallery.FavoriteIcon
import net.exyz.app.ui.gallery.IconActionToggle
import net.exyz.app.ui.gallery.SavedStarColor
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.ImageViewer
import net.exyz.app.ui.media.artworkLocalCandidates
import net.exyz.app.ui.media.VideoPlayer
import net.exyz.app.ui.media.rememberLocalVideoThumbnail
import net.exyz.app.ui.media.rememberVideoPlayer
import net.exyz.app.ui.media.PlaybackActions
import net.exyz.app.ui.media.FullscreenVideo
import net.exyz.app.ui.account.CachedFilterNotice

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PostDetailScreen(
    post: Post,
    downloads: DownloadCoordinator,
    canReadOffline: (DownloadRecord) -> Boolean,
    defaultDownloadLocation: DownloadLocation,
    playbackVolume: Float,
    playbackLoop: Boolean,
    wideLayout: Boolean,
    saved: Boolean,
    favoritePending: Boolean,
    thread: CommentThread,
    signedIn: Boolean,
    vote: VoteState,
    onVote: (VoteDirection) -> Unit,
    retryVote: () -> Unit,
    login: () -> Unit,
    snacks: SnackbarHostState,
    back: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
    search: (String) -> Unit,
    query: String,
    tagDisplay: TagDisplay,
    mediaPreferences: MediaPreferences,
    preferences: SitePreferences?,
    blockAuthors: Boolean = false,
    cachedFilter: Boolean = false,
    cachedFilterRefreshing: Boolean = false,
    cachedFilterError: Int? = null,
    cachedFilterRetryAfterMs: Long = 0L,
    onRefreshPreferences: (() -> Unit)? = null,
    rules: Blacklist,
    updateTags: (TagDisplay) -> Unit,
    loadCounts: suspend (List<String>) -> Map<String, Long>,
    safe: Boolean,
    accountName: String,
    loadRelated: suspend (String) -> List<Post>,
    loadPool: suspend (Long) -> net.exyz.app.data.ArtworkPool,
    noteCache: NotesCache,
    loadNotes: suspend (Post) -> List<Note>,
    loadOfflineNotes: suspend (Post) -> List<Note>? = { null },
    onRefreshNotes: suspend (Long) -> OfflineNotesRefreshResult = { OfflineNotesRefreshResult() },
    showNotes: Boolean,
    setShowNotes: (Boolean) -> Unit,
    onPoolPageSettled: suspend PoolPageRequest.(PoolPageSettlement) -> Unit = {},
    openRelated: (Post) -> Unit,
    previousPost: Post?,
    nextPost: Post?,
    openPost: (Post) -> Unit,
    subscribedArtists: Set<String> = emptySet(),
    onToggleArtistSubscription: (String) -> Unit = {},
    bookmarkedPoolIds: Set<Long> = emptySet(),
    onTogglePoolBookmark: ((PoolSummary) -> Unit)? = null,
    onDownloadStarted: (List<Post>) -> Unit = {},
    chooseBookmarkFolder: (() -> Unit)? = null,
    onOpenPoolReader: ((poolId: Long, startPostId: Long) -> Unit)? = null,
    openProfile: (Long, String) -> Unit,
) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val link = post.site.postUrl(post.id)
    val showStats = preferences?.showStats == true
    val hideComments = preferences == null || preferences.hideComments
    val commentThreshold = preferences?.threshold
    val collapseDescription = preferences?.collapseDescription ?: true
    val voting = signedIn && post.site.capabilities.postVoting && post.id > 0
    if (showStats && voting) VoteSnackbar(vote.problem, snacks, login)
    var menuOpen by remember(post.site, post.id) { mutableStateOf(false) }
    val downloadRecords by downloads.records.collectAsStateWithLifecycle()
    val localRecord = downloadRecords[downloadKey(post)]?.takeIf(canReadOffline)
    val localUri = localRecord?.let { downloads.displayUri(it) }
    val localVideo = localRecord?.isVideo == true
    val localImageUri = localUri?.takeIf { !localVideo }
    val imageUrls = remember(post, mediaPreferences.image, localImageUri) {
        post.artworkLocalCandidates(localImageUri, mediaPreferences.image)
    }
    val mediaRatio = (if (post.height > 0) post.width.toFloat() / post.height else 1f).coerceIn(.65f, 2f)
    val tags = rememberPostTags(post, tagDisplay, loadCounts)
    val artworkConnectionsScope = rememberCoroutineScope()
    val scope = rememberCoroutineScope()
    val artworkConnectionsCache = remember(post.site, post.id, safe, accountName) {
        ArtworkConnectionsCache(artworkConnectionsScope)
    }
    var loadedNotes by remember(post.site, post.id, localRecord != null) { mutableStateOf<List<Note>?>(null) }
    var noteError by remember(post.site, post.id) { mutableStateOf(false) }
    var retryNotes by remember(post.site, post.id) { mutableIntStateOf(0) }
    var selectedNoteId by remember(post.site, post.id, localRecord != null) { mutableStateOf<Long?>(null) }
    LaunchedEffect(post.site, post.id, retryNotes, localRecord != null) {
        selectedNoteId = null
        noteError = false
        if (localVideo || !post.supportsNotes) {
            loadedNotes = emptyList()
        } else {
            try {
                loadedNotes = noteCache.getWithFallback(
                    post,
                    load = { loadNotes(post) },
                    fallback = { if (localRecord != null) loadOfflineNotes(post) else null },
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                loadedNotes = emptyList()
                noteError = true
            }
        }
    }
    LaunchedEffect(showNotes) { if (!showNotes) selectedNoteId = null }
    val notes = loadedNotes.orEmpty()
    val notesAvailable = notes.isNotEmpty() || noteError
    val selectedNote = notes.firstOrNull { it.id == selectedNoteId }
    val selectedNoteIndex = notes.indexOfFirst { it.id == selectedNoteId }
    val list = rememberLazyListState()
    var readingPool by rememberSaveable(post.site, post.id, safe, accountName) { mutableStateOf<Long?>(null) }
    readingPool?.let { poolId ->
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = { readingPool = null },
        )
        ArtworkPoolReader(
            site = post.site,
            poolId = poolId,
            currentPost = post.id,
            policy = net.exyz.app.model.PoolReadingPolicy(safe, rules, blockAuthors),
            cachedFilter = cachedFilter,
            cachedFilterRefreshing = cachedFilterRefreshing,
            cachedFilterError = cachedFilterError,
            cachedFilterRetryAfterMs = cachedFilterRetryAfterMs,
            onRefreshPreferences = onRefreshPreferences,
            media = mediaPreferences,
            cache = artworkConnectionsCache,
            noteCache = noteCache,
            loadPool = loadPool,
            loadBatch = { ids ->
                val posts = loadRelated(ids.joinToString(",", prefix = "id:"))
                net.exyz.app.state.PoolBatchFetchResult.from(ids, posts, post.site)
            },
            loadNotes = loadNotes,
            loadOfflineNotes = loadOfflineNotes,
            onRefreshNotes = onRefreshNotes,
            showNotes = showNotes,
            onToggleShowNotes = setShowNotes,
            onPageSettled = onPoolPageSettled,
            close = { readingPool = null },
            poolBookmarked = poolId in bookmarkedPoolIds,
            onTogglePoolBookmark = onTogglePoolBookmark,
            downloadRecords = downloads.records,
            resolveDisplayUri = downloads::displayUri,
        )
        return
    }
    var zoom by rememberSaveable(post.site, post.id, localImageUri) { mutableStateOf(false) }
    var zoomOriginal by rememberSaveable(post.site, post.id) { mutableStateOf(false) }
    var discussion by rememberSaveable(post.site, post.id) { mutableStateOf(false) }
    if (discussion && !hideComments && commentThreshold != null) {
        val state by thread.state.collectAsStateWithLifecycle()
        val visible = remember(state.comments, commentThreshold, blockAuthors, rules, post.site) {
            state.comments.filter { comment ->
                comment.score >= commentThreshold &&
                    (!blockAuthors || !rules.hidesAuthor(comment.authorId, comment.author))
            }
        }
        if (state.postId == post.id) CommentSheet(
            state = state.copy(comments = visible),
            site = post.site,
            signedIn = signedIn,
            close = { discussion = false },
            login = login,
            thread = thread,
            openProfile = openProfile,
        )
    }
    if (zoom) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = { zoom = false },
        )
        ImageViewer(
            post,
            quality = if (zoomOriginal) ImageQuality.ORIGINAL else mediaPreferences.image,
            localUri = localImageUri,
            notes = notes,
            showNotes = showNotes,
            onToggleShowNotes = setShowNotes,
            noteLoadError = noteError,
            onRetryNotes = { retryNotes++ },
            onRefreshNotes = localRecord?.let {
                {
                    scope.launch {
                        val result = runOfflineNotesRefresh { onRefreshNotes(post.id) }
                        noteCache.remove(post.site, post.id)
                        retryNotes++
                        snacks.showSnackbar(result.message(context))
                    }
                }
            },
        ) { zoom = false }
        return
    }
    val pastMedia by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    var fullscreen by rememberSaveable(post.site, post.id, localVideo) { mutableStateOf(false) }
    var selectedVideo by remember(post.site, post.id) { mutableStateOf<VideoSource?>(null) }
    val videoSources = remember(post.site, post.id, post.video, post.videoSources) { post.displayVideoSources() }
    val defaultVideoSource = remember(post.site, post.id, post.video, post.videoSources, mediaPreferences.video) {
        post.resolveVideoSource(mediaPreferences.video)?.let { resolved ->
            videoSources.firstOrNull { it.url == resolved.url } ?: resolved
        }
    }
    val videoSource = selectedVideo?.takeIf { selected ->
        videoSources.any { it.kind == selected.kind && it.url == selected.url }
    } ?: defaultVideoSource
    val localVideoUri = localUri?.takeIf { localVideo }
    val localVideoPreview = if (localVideoUri != null) rememberLocalVideoThumbnail(localVideoUri) else null
    val playbackUrl = localVideoUri ?: videoSource?.url
    val player = if (!playbackUrl.isNullOrBlank()) {
        rememberVideoPlayer(
            post.site.id to post.id,
            playbackUrl,
            initialVolume = playbackVolume,
            initialLoop = playbackLoop,
        )
    } else null
    if (fullscreen && player != null) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = { fullscreen = false },
        )
        FullscreenVideo(
            player,
            mediaPreferences.fullscreenOrientation,
            preview = post.preview,
            previewBitmap = localVideoPreview,
            exit = { fullscreen = false },
        )
        return
    }
    val media: @Composable (Modifier) -> Unit = { modifier ->
        if (player != null) {
            VideoPlayer(player, modifier, fullscreen = false, preview = post.preview, previewBitmap = localVideoPreview) {
                fullscreen = it
            }
        } else {
            Box(modifier) {
                ArtworkImage(
                    imageUrls,
                    post.id,
                    Modifier.fillMaxSize().then(if (!showNotes || notes.isEmpty()) Modifier.clickable(onClickLabel = stringResource(R.string.open_image)) {
                        zoomOriginal = false
                        zoom = true
                    } else Modifier),
                    preview = if (localImageUri != null) null else post.preview,
                )
                if (showNotes && notes.isNotEmpty()) {
                    NoteOverlay(
                        postWidth = post.width,
                        postHeight = post.height,
                        notes = notes,
                        selectedId = selectedNoteId,
                        onSelect = { selectedNoteId = it.id },
                        onOutside = {
                            if (selectedNoteId != null) selectedNoteId = null else {
                                zoomOriginal = false
                                zoom = true
                            }
                        },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }
    val videoActions: @Composable () -> Unit = {
        if (player != null) {
            DetailCard {
                PlaybackActions(
                    player,
                    if (localVideo) emptyList() else videoSources,
                    if (localVideo) null else videoSource,
                    onSelect = { selectedVideo = it },
                )
            }
        }
    }
    val infoCard: @Composable () -> Unit = {
        DetailCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(displayArtists(post.artists).joinToString(", ").ifEmpty { stringResource(R.string.unknown) }, style = MaterialTheme.typography.headlineSmall)
                ProfileLink(
                    R.string.user_profile_uploader, post.uploaderId, post.uploaderName,
                    openProfile.takeIf { post.site.capabilities.userProfiles },
                )
                Text("${post.width} × ${post.height}   ${post.ext.uppercase()}   ${stringResource(R.string.rating, post.rating.uppercase())}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PostStatistics(post.id, post.score, post.favorites, showStats, voting, vote, onVote, retryVote)
                if (notesAvailable) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = {
                            setShowNotes(!showNotes)
                            if (showNotes) selectedNoteId = null
                        }, shape = appFullShape()) { Text(stringResource(if (showNotes) R.string.hide_notes else R.string.show_notes)) }
                        if (noteError) {
                            OutlinedButton(onClick = { retryNotes++ }, shape = appFullShape()) { Text(stringResource(R.string.retry_notes)) }
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hideComments) Button({ discussion = true }, shape = appFullShape()) { Text(stringResource(R.string.comments_title)) }
                DownloadButton(
                    post = post,
                    downloads = downloads,
                    defaultLocation = defaultDownloadLocation,
                    loadPool = loadPool,
                    loadRelated = loadRelated,
                    safe = safe,
                    rules = rules,
                    blockAuthors = blockAuthors,
                    canReadOffline = canReadOffline,
                    onDownloadStarted = onDownloadStarted,
                )
                if (post.video.isEmpty() && post.original.isNotEmpty()) FilledTonalButton({
                    zoomOriginal = true
                    zoom = true
                }, shape = appFullShape()) { Text(stringResource(R.string.view_original)) }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { previousPost?.let(openPost) },
                    enabled = previousPost != null,
                    shape = appFullShape(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.previous_artwork))
                }
                OutlinedButton(
                    onClick = { nextPost?.let(openPost) },
                    enabled = nextPost != null,
                    shape = appFullShape(),
                ) {
                    Text(stringResource(R.string.next_artwork))
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
                }
            }
        }
    }
    val descriptionCard: @Composable () -> Unit = {
        DetailCard {
            var expanded by rememberSaveable(post.site, post.id) { mutableStateOf(!collapseDescription) }
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.description_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (expanded) R.string.tag_collapse else R.string.tag_expand),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (expanded) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                RichText(post.description, post.site)
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snacks) }, floatingActionButton = {
        AnimatedVisibility(
            visible = pastMedia && selectedNote == null,
            enter = fadeIn(tween(200, easing = ExyzMotion.EmphasizedDecelerate)),
            exit = fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate)),
        ) {
            FloatingActionButton(onClick = { scope.launch { list.animateScrollToItem(0) } }) {
                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.back_to_top))
            }
        }
    }, topBar = {
        TopAppBar(title = { PageTitle("#${post.id}", R.string.hint_post) }, navigationIcon = {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        }, actions = {
            IconActionToggle(
                checked = saved,
                onCheckedChange = { bookmark() },
                activeColor = SavedStarColor,
                onLongClick = chooseBookmarkFolder,
                onLongClickLabel = stringResource(R.string.bookmark_choose_folder),
                visualSize = 34.dp,
                iconSize = 20.dp,
            ) { checked, tint, modifier -> BookmarkIcon(checked, modifier, tint) }
            IconActionToggle(
                checked = post.favorited,
                onCheckedChange = { favorite() },
                activeColor = FavoriteHeartColor,
                pending = favoritePending,
                visualSize = 34.dp,
                iconSize = 20.dp,
            ) { checked, tint, modifier -> FavoriteIcon(checked, modifier, tint) }
            Box {
                IconButton({ menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.more_actions))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.view_web)) }, onClick = {
                        menuOpen = false
                        uri.openUri(link)
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.share)) }, onClick = {
                        menuOpen = false
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, link)
                        }
                        context.startActivity(Intent.createChooser(share, null))
                    })
                }
            }
        })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (wideLayout) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.weight(1.1f).fillMaxHeight().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BoxWithConstraints(
                        Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        val frame = if (maxWidth / mediaRatio <= maxHeight) {
                            Modifier.fillMaxWidth().aspectRatio(mediaRatio)
                        } else {
                            Modifier.fillMaxHeight().aspectRatio(mediaRatio)
                        }
                        media(frame)
                    }
                    videoActions()
                }
                VerticalDivider(Modifier.fillMaxHeight())
                LazyColumn(
                    modifier = Modifier.weight(0.9f).fillMaxHeight(),
                    state = list,
                    contentPadding = PaddingValues(top = 12.dp, bottom = 88.dp),
                ) {
                    if (cachedFilter) item(key = "cached-filter") {
                        CachedFilterNotice(
                            refreshing = cachedFilterRefreshing,
                            error = cachedFilterError,
                            retryAfterMs = cachedFilterRetryAfterMs,
                            onRefresh = onRefreshPreferences,
                        )
                    }
                    item(key = "info") { infoCard() }
                    if (post.description.isNotBlank()) item(key = "description") { descriptionCard() }
                    item(key = "related") {
                        key(post.site, post.id, safe, accountName) {
                            ArtworkConnections(
                                post, safe, rules, showStats, loadRelated,
                                { poolId -> onOpenPoolReader?.invoke(poolId, post.id) ?: run { readingPool = poolId } },
                                openRelated, search,
                                artworkConnectionsCache, subscribedArtists, onToggleArtistSubscription, blockAuthors,
                            )
                        }
                    }
                    postTags(tags, query, tagDisplay, updateTags, search, subscribedArtists, onToggleArtistSubscription)
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = list,
                contentPadding = PaddingValues(bottom = 88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                item {
                    media(Modifier.widthIn(max = 800.dp).fillMaxWidth().aspectRatio(mediaRatio))
                }
                if (player != null) item { videoActions() }
                if (cachedFilter) item {
                    CachedFilterNotice(
                        refreshing = cachedFilterRefreshing,
                        error = cachedFilterError,
                        retryAfterMs = cachedFilterRetryAfterMs,
                        onRefresh = onRefreshPreferences,
                    )
                }
                item { infoCard() }
                if (post.description.isNotBlank()) item(key = "description") { descriptionCard() }
                item(key = "related") {
                    key(post.site, post.id, safe, accountName) {
                        ArtworkConnections(
                            post, safe, rules, showStats, loadRelated,
                            { poolId -> onOpenPoolReader?.invoke(poolId, post.id) ?: run { readingPool = poolId } },
                            openRelated, search,
                            artworkConnectionsCache, subscribedArtists, onToggleArtistSubscription, blockAuthors,
                        )
                    }
                }
                postTags(tags, query, tagDisplay, updateTags, search, subscribedArtists, onToggleArtistSubscription)
            }
        }
        }
    }
    if (showNotes && !localVideo) selectedNote?.let { note ->
        NoteReadingCard(
            note = note,
            index = selectedNoteIndex,
            count = notes.size,
            onPrevious = { if (selectedNoteIndex > 0) selectedNoteId = notes[selectedNoteIndex - 1].id },
            onNext = { if (selectedNoteIndex < notes.lastIndex) selectedNoteId = notes[selectedNoteIndex + 1].id },
            onClose = { selectedNoteId = null },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
    }
}

