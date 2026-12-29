package net.exyz.app.ui.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.downloadKey
import kotlinx.coroutines.flow.MutableStateFlow
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.runOfflineNotesRefresh
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import net.exyz.app.data.toPoolOnlineErrorEvidence
import net.exyz.app.model.PoolLocalEvidence
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageEvidence
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.PoolPageStatus
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.evaluatePoolReading
import net.exyz.app.model.passesContentFilter
import net.exyz.app.model.resolveVideoSource
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.supportsNotes
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.ui.downloads.message
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.ImageViewer
import net.exyz.app.ui.media.artworkLocalCandidates
import net.exyz.app.ui.media.artworkRemoteCandidates
import net.exyz.app.ui.media.VideoPlayer
import net.exyz.app.ui.media.rememberLocalVideoThumbnail
import net.exyz.app.ui.media.rememberVideoPlayer
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import net.exyz.app.ui.navigation.ImmersiveUi
import net.exyz.app.ui.pools.PoolBookmarkToggle
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.data.poolPositions
import net.exyz.app.ui.pools.evaluateDownloadedPool
import net.exyz.app.ui.pools.hasFullDownload
import net.exyz.app.data.isPermanentBridgeError
import net.exyz.app.ui.pools.hasDownloadedPoolPage
import net.exyz.app.ui.pools.isReadablePoolPage
import net.exyz.app.ui.pools.toPoolLocalEvidence

private data class PageNoteState(
    val notes: List<Note> = emptyList(),
    val loadError: Boolean = false,
    val retryVersion: Int = 0,
    val online: Boolean = false,
)

private data class PoolZoomTarget(val post: Post, val localUri: String?, val offline: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtworkPoolReader(
    site: Site,
    poolId: Long,
    currentPost: Long,
    safe: Boolean,
    rules: Blacklist,
    media: MediaPreferences,
    cache: ArtworkConnectionsCache,
    noteCache: NotesCache,
    loadPool: suspend (Long) -> ArtworkPool,
    loadRelated: suspend (String) -> List<Post>,
    loadNotes: suspend (Post) -> List<Note>,
    loadOfflineNotes: suspend (Post) -> List<Note>? = { null },
    onRefreshNotes: suspend (Long) -> OfflineNotesRefreshResult = { OfflineNotesRefreshResult() },
    showNotes: Boolean,
    onToggleShowNotes: (Boolean) -> Unit,
    onPageSettled: (PoolPageSettlement) -> Unit = {},
    close: () -> Unit,
    poolBookmarked: Boolean = false,
    onTogglePoolBookmark: ((PoolSummary) -> Unit)? = null,
    knownPoolPostCount: Long? = null,
    downloadRecords: StateFlow<Map<DownloadKey, DownloadRecord>> = MutableStateFlow(emptyMap()),
    resolveDisplayUri: (DownloadRecord) -> String? = { it.localUri },
    offlineOnly: Boolean = false,
    blockAuthors: Boolean = false,
    revokedIds: Set<Long> = emptySet(),
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val policy = remember(safe, rules, blockAuthors, offlineOnly, revokedIds) {
        PoolReadingPolicy(
            safe = safe,
            rules = rules,
            blockAuthors = blockAuthors,
            offlineOnly = offlineOnly,
            revokedIds = revokedIds,
        )
    }
    var zoomTarget by remember(site, poolId, safe, rules, blockAuthors, revokedIds) { mutableStateOf<PoolZoomTarget?>(null) }
    var selectedNote by remember(site, poolId, safe, rules, blockAuthors, revokedIds) { mutableStateOf<Pair<Long, Note>?>(null) }
    var settledPostId by remember(site, poolId) { mutableStateOf<Long?>(null) }
    val pageNotes = remember(site, poolId, safe, rules, blockAuthors, revokedIds) { mutableStateMapOf<Long, PageNoteState>() }
    val refreshInFlight = remember(site, poolId) { mutableSetOf<Long>() }
    LaunchedEffect(showNotes) { if (!showNotes) selectedNote = null }
    val downloads by downloadRecords.collectAsStateWithLifecycle()
    val settledCallback by rememberUpdatedState(onPageSettled)
    val readerScope = rememberCoroutineScope()
    fun refreshNotes(postId: Long?) {
        if (offlineOnly) return
        val id = postId ?: return
        if (!refreshInFlight.add(id)) return
        readerScope.launch {
            val result = try {
                runOfflineNotesRefresh { onRefreshNotes(id) }
            } finally {
                refreshInFlight.remove(id)
            }
            val current = pageNotes[id] ?: PageNoteState()
            pageNotes[id] = if (result.failed > 0) {
                if (current.notes.isEmpty()) current.copy(loadError = true) else current
            } else {
                current.copy(loadError = false, retryVersion = current.retryVersion + 1)
            }
            snackbarHostState.showSnackbar(result.message(context))
        }
    }
    val localRecords = remember(downloads, site, poolId) {
        downloadedPoolRecords(downloads.values, site, poolId)
    }
    var localPages by remember(localRecords, policy) { mutableStateOf(emptyMap<Long, DownloadRecord>()) }
    LaunchedEffect(localRecords, policy, resolveDisplayUri) {
        localPages = withContext(Dispatchers.IO) {
            val decision = evaluateDownloadedPool(localRecords, null, policy) { resolveDisplayUri(it) != null }
            val readableIds = decision?.readable.orEmpty().mapTo(HashSet()) { it.postId }
            localRecords.filter { it.postId in readableIds }.associateBy { it.postId }
        }
    }
    val localPositions = remember(localRecords) {
        localRecords.poolPositions()
    }
    val localPool = remember(localPages) {
        if (localPages.isEmpty()) null else ArtworkPool(
            localPages.values.firstNotNullOfOrNull { it.poolName }.orEmpty(), localPages.keys.toList(),
        )
    }
    val offlineCount = remember(localRecords, knownPoolPostCount) {
        maxOf(localRecords.maxOfOrNull { it.poolPostCount ?: 0 } ?: 0, knownPoolPostCount?.toInt() ?: 0)
    }
    val poolFallback = !offlineOnly && cache.pools[poolId]?.exceptionOrNull()?.isPermanentBridgeError() == false
    val offlineConfirmed = offlineOnly || poolFallback
    val displayedPool = if (offlineConfirmed) localPool else cache.pools[poolId]?.getOrNull()
    fun readableRecord(id: Long): DownloadRecord? = if (offlineOnly) localPages[id] else downloads[downloadKey(id, site)]
        ?.takeIf { it.postId !in policy.revokedIds && it.isReadablePoolPage(safe, rules) }
    ImmersiveUi {
        Box(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                TopAppBar(
                    title = {
                        val title = displayedPool?.name?.takeIf { it.isNotBlank() }?.replace('_', ' ')
                            ?: stringResource(R.string.artwork_pool_id, poolId)
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    },
                    actions = {
                        if (onTogglePoolBookmark != null && (displayedPool != null || poolBookmarked)) {
                            PoolBookmarkToggle(poolBookmarked) {
                                onTogglePoolBookmark(displayedPool?.summary ?: PoolSummary(
                                    id = poolId,
                                    name = displayedPool?.name.orEmpty(),
                                    description = "",
                                    category = "",
                                    isActive = true,
                                    postCount = if (displayedPool === localPool && offlineCount > 0) offlineCount.toLong()
                                        else displayedPool?.postIds?.size?.toLong() ?: 0L,
                                    postIds = displayedPool?.postIds.orEmpty(),
                                ))
                            }
                        }
                        val settledState = settledPostId?.let { pageNotes[it] } ?: PageNoteState()
                        val settledLocal = settledPostId?.takeIf { settledState.online && !offlineConfirmed }?.let { id ->
                            readableRecord(id)?.takeUnless { it.isVideo }
                        }
                        if (settledState.notes.isNotEmpty() || settledState.loadError) {
                            FilledTonalButton(onClick = {
                                val enabled = !showNotes
                                selectedNote = null
                                onToggleShowNotes(enabled)
                            }, shape = appFullShape()) {
                                Text(stringResource(if (showNotes) R.string.hide_notes else R.string.show_notes))
                            }
                            if (settledState.loadError && settledState.online && !offlineConfirmed) {
                                FilledTonalButton(onClick = {
                                    val id = settledPostId ?: return@FilledTonalButton
                                    if (settledLocal != null) {
                                        refreshNotes(id)
                                    } else {
                                        pageNotes[id] = settledState.copy(retryVersion = settledState.retryVersion + 1)
                                    }
                                }, shape = appFullShape()) {
                                    Text(stringResource(R.string.retry_notes))
                                }
                            }
                        }
                        if (settledLocal != null) {
                            FilledTonalButton(onClick = { refreshNotes(settledPostId) }, shape = appFullShape()) {
                                Text(stringResource(R.string.download_refresh_notes))
                            }
                        }
                    },
                )
            }) { padding ->
                Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                    var frozenOnlineIds by remember(site, poolId, offlineOnly) { mutableStateOf<List<Long>?>(null) }
                    val renderPool: @Composable (ArtworkPool) -> Unit = renderPool@{ pool ->
                        val offline = pool === localPool
                        val ids = remember(pool, offline, frozenOnlineIds) {
                            if (offline) pool.postIds.distinct()
                            else frozenOnlineIds ?: pool.postIds.distinct().also { if (it.isNotEmpty()) frozenOnlineIds = it }
                        }
                        if (ids.isEmpty()) {
                            Text(stringResource(R.string.artwork_connections_empty))
                            return@renderPool
                        }
                        val target = ids.indexOf(settledPostId ?: currentPost)
                        if (offline && target < 0) {
                            Text(stringResource(R.string.pool_bookmarks_pages_unavailable))
                            return@renderPool
                        }
                        val initial = target.coerceAtLeast(0)
                        val pager = key(site, poolId, ids) { rememberPagerState(initialPage = initial) { ids.size } }
                        val scope = rememberCoroutineScope()
                        val page = pager.settledPage
                        val postId = ids[page]
                        val localPage = if (offline) localPages[postId] else readableRecord(postId)
                        val localPosition = localPositions[postId] ?: page
                        var openedLocal by remember(postId, localPage, policy) { mutableStateOf(false) }
                        LaunchedEffect(ids, page) {
                            selectedNote = null
                            settledPostId = postId
                        }
                        LaunchedEffect(cache, ids, page, offline, policy, localPage, localPosition, offlineConfirmed, offlineCount, openedLocal) {
                            if (offline) {
                                if (!offlineConfirmed || !openedLocal || localPage == null) return@LaunchedEffect
                                val confirmed = withContext(Dispatchers.IO) { resolveDisplayUri(localPage) != null }
                                if (!confirmed) {
                                    localPages = localPages - postId
                                    return@LaunchedEffect
                                }
                                settledCallback(PoolPageSettlement(
                                    postId, localPosition, maxOf(ids.size, offlineCount, localPosition + 1),
                                    offlineCount > 0 && localPage.poolPosition == offlineCount - 1 &&
                                        page == ids.lastIndex && (!offlineOnly || localRecords.hasFullDownload(offlineCount, ids.size)),
                                ))
                                return@LaunchedEffect
                            }
                            recordOnlinePoolPage(site, poolId, ids, page, policy, localPage.takeIf { openedLocal }, resolveDisplayUri, cache, loadRelated) {
                                settledCallback(it)
                            }
                        }
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                                val batchSize = PoolMetadataLoader.BATCH_SIZE
                                val start = page / batchSize * batchSize
                                val batchIds = ids.subList(start, minOf(start + batchSize, ids.size))
                                val query = batchIds.joinToString(",", prefix = "id:")
                                val pageId = ids[page]
                                val fallback = !offline && cache.searches[query]?.exceptionOrNull()?.isPermanentBridgeError() == false
                                val localRecord = if (offline) localPages[pageId] else readableRecord(pageId)
                                var available by remember(localRecord, fallback, policy) { mutableStateOf(offline) }
                                LaunchedEffect(localRecord, fallback, policy, resolveDisplayUri) {
                                    if (fallback && localRecord != null) {
                                        available = withContext(Dispatchers.IO) { resolveDisplayUri(localRecord) != null }
                                    }
                                }
                                val localBatch = remember(localRecord, available) {
                                    if (available && localRecord != null) listOf(localRecord.toLocalPost().copy(original = ""))
                                    else emptyList()
                                }
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    val render: @Composable (List<Post>, Boolean) -> Unit = { posts, localFallback ->
                                        val candidate = posts.find { it.id == pageId && it.site == site }
                                        val pageSnapshot = PoolOrderSnapshot(site, poolId, 0L, listOf(pageId))
                                        val pageEvidence = mapOf(
                                            pageId to if (localFallback && candidate != null) {
                                                PoolPageEvidence(
                                                    local = localRecord?.toPoolLocalEvidence(available) ?: PoolLocalEvidence.None,
                                                )
                                            } else if (candidate != null) {
                                                PoolPageEvidence(online = PoolOnlineEvidence.Available(candidate))
                                            } else {
                                                PoolPageEvidence(online = PoolOnlineEvidence.Omitted)
                                            },
                                        )
                                        val pageDecision = evaluatePoolReading(
                                            pageSnapshot,
                                            pageEvidence,
                                            policy.copy(offlineOnly = localFallback),
                                        ).decisionFor(pageId)
                                        val post = candidate.takeIf { pageDecision?.status == PoolPageStatus.READABLE }
                                        if (post == null) {
                                            Text(stringResource(R.string.artwork_pool_hidden), Modifier.padding(16.dp))
                                        } else {
                                            PoolPageMedia(
                                                post = post,
                                                media = media,
                                                active = pager.settledPage == page,
                                                showNotes = showNotes,
                                                noteCache = noteCache,
                                                loadNotes = loadNotes,
                                                loadOfflineNotes = { target ->
                                                    val record = downloads[downloadKey(target)]
                                                    if (record == null || record.isReadablePoolPage(safe, rules)) {
                                                        loadOfflineNotes(target)
                                                    } else null
                                                },
                                                preferOffline = localFallback,
                                                localRecord = localRecord,
                                                selectedNoteId = selectedNote?.takeIf { it.first == post.id }?.second?.id,
                                                retryVersion = pageNotes[post.id]?.retryVersion ?: 0,
                                                onSelectNote = { note -> selectedNote = post.id to note },
                                                onOutsideNote = { opened, localUri, notes, error, retry ->
                                                    if (selectedNote?.first == opened.id) {
                                                        selectedNote = null
                                                    } else {
                                                        selectedNote = null
                                                        zoomTarget = PoolZoomTarget(opened, localUri, localFallback)
                                                        pageNotes[opened.id] = (pageNotes[opened.id] ?: PageNoteState()).copy(notes = notes, loadError = error)
                                                    }
                                                },
                                                resolveDisplayUri = resolveDisplayUri,
                                                onMissingLocal = {
                                                    if (offline) localPages = localPages - pageId else available = false
                                                },
                                                onSettledPage = { opened, notes, error, retry ->
                                                    if (localFallback && opened.id == postId) openedLocal = true
                                                    settledPostId = opened.id
                                                    pageNotes[opened.id] = (pageNotes[opened.id] ?: PageNoteState()).copy(
                                                        notes = notes, loadError = error, online = !localFallback,
                                                    )
                                                },
                                                onOpenZoom = { opened, localUri, _, _, _ ->
                                                    zoomTarget = PoolZoomTarget(opened, localUri, localFallback)
                                                },
                                            )
                                        }
                                    }
                                    if (offline) render(localBatch, true) else LoadConnection(
                                        query, cache.searches, loadRelated,
                                        fallback = localBatch.takeIf { fallback && it.isNotEmpty() },
                                    ) { posts -> render(posts, posts === localBatch) }
                                }
                            }
                            val selected = selectedNote?.second
                            val settledState = settledPostId?.let { pageNotes[it] } ?: PageNoteState()
                            if (showNotes && selected != null) {
                                val index = settledState.notes.indexOfFirst { it.id == selected.id }
                                if (index >= 0) {
                                    NoteReadingCard(
                                        note = selected,
                                        index = index,
                                        count = settledState.notes.size,
                                        onPrevious = { if (index > 0) selectedNote = selectedNote?.first?.let { it to settledState.notes[index - 1] } },
                                        onNext = { if (index < settledState.notes.lastIndex) selectedNote = selectedNote?.first?.let { it to settledState.notes[index + 1] } },
                                        onClose = { selectedNote = null },
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                }
                            }
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { scope.launch { pager.scrollToPage(0) } },
                                    enabled = !pager.isScrollInProgress && pager.settledPage > 0,
                                ) { Text(stringResource(R.string.artwork_first_page)) }
                                IconButton(
                                    onClick = {
                                        val previous = (pager.settledPage - 1).coerceAtLeast(0)
                                        scope.launch { pager.animateScrollToPage(previous) }
                                    },
                                    enabled = !pager.isScrollInProgress && pager.settledPage > 0,
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.artwork_previous_page))
                                }
                                val position = if (offline) localPositions[ids[pager.currentPage]] else null
                                val number = (position ?: pager.currentPage) + 1
                                val total = if (offline) maxOf(ids.size, offlineCount, number) else ids.size
                                Text(stringResource(R.string.artwork_page_number, number, total),
                                    style = MaterialTheme.typography.labelLarge)
                                IconButton(
                                    onClick = {
                                        val next = (pager.settledPage + 1).coerceAtMost(ids.lastIndex)
                                        scope.launch { pager.animateScrollToPage(next) }
                                    },
                                    enabled = !pager.isScrollInProgress && pager.settledPage < ids.lastIndex,
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.artwork_next_page))
                                }
                                TextButton(
                                    onClick = { scope.launch { pager.scrollToPage(ids.lastIndex) } },
                                    enabled = !pager.isScrollInProgress && pager.settledPage < ids.lastIndex,
                                ) { Text(stringResource(R.string.artwork_last_page)) }
                            }
                        }
                    }
                    if (offlineOnly) {
                        if (localPool != null) renderPool(localPool)
                        else Text(stringResource(R.string.pool_bookmarks_pages_unavailable))
                    } else {
                        LoadConnection(poolId, cache.pools, loadPool, fallback = localPool.takeIf { poolFallback }, render = renderPool)
                    }
                }
            }
            zoomTarget?.takeIf { !offlineOnly || it.post.id in localPages }?.let { target ->
                val state = pageNotes[target.post.id] ?: PageNoteState()
                val targetLocal = readableRecord(target.post.id)?.takeUnless { it.isVideo }
                val zoomPost = remember(target.post, targetLocal) {
                    val local = targetLocal
                    if (local != null &&
                        (target.post.width <= 0 || target.post.height <= 0 || !target.post.hasNotes)
                    ) {
                        local.toLocalPost().copy(original = target.post.original)
                    } else {
                        target.post
                    }
                }
                NavigationBackHandler(
                    state = rememberNavigationEventState(NavigationEventInfo.None),
                    isBackEnabled = true,
                    onBackCompleted = { zoomTarget = null },
                )
                ImageViewer(
                    post = zoomPost,
                    quality = media.image,
                    localUri = target.localUri,
                    notes = state.notes,
                    showNotes = showNotes,
                    onToggleShowNotes = onToggleShowNotes,
                    noteLoadError = state.loadError && !target.offline,
                    onRetryNotes = {
                        if (targetLocal != null) {
                            refreshNotes(target.post.id)
                        } else {
                            pageNotes[target.post.id] = state.copy(retryVersion = state.retryVersion + 1)
                        }
                    },
                    onRefreshNotes = targetLocal?.takeUnless { target.offline }?.let { { refreshNotes(target.post.id) } },
                ) { zoomTarget = null }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
            )
        }
    }
}
@Composable
private fun PoolPageMedia(
    post: Post,
    media: MediaPreferences,
    active: Boolean,
    showNotes: Boolean,
    noteCache: NotesCache,
    loadNotes: suspend (Post) -> List<Note>,
    loadOfflineNotes: suspend (Post) -> List<Note>?,
    preferOffline: Boolean,
    localRecord: DownloadRecord?,
    selectedNoteId: Long?,
    retryVersion: Int,
    onSelectNote: (Note) -> Unit,
    onOutsideNote: (Post, String?, List<Note>, Boolean, () -> Unit) -> Unit,
    resolveDisplayUri: (DownloadRecord) -> String? = { it.localUri },
    onMissingLocal: () -> Unit,
    onSettledPage: (Post, List<Note>, Boolean, () -> Unit) -> Unit,
    onOpenZoom: (Post, String?, List<Note>, Boolean, () -> Unit) -> Unit,
) {
    val downloadedRecord = localRecord?.takeIf { it.hasDownloadedPoolPage() }
    var resolvedUri by remember(downloadedRecord) { mutableStateOf<String?>(null) }
    LaunchedEffect(downloadedRecord, preferOffline, active, resolveDisplayUri) {
        if (downloadedRecord != null) {
            resolvedUri = withContext(Dispatchers.IO) { resolveDisplayUri(downloadedRecord) }
            if (preferOffline && resolvedUri == null) onMissingLocal()
        }
    }
    val localUri = resolvedUri
    if (preferOffline && localUri == null) return
    val localVideo = downloadedRecord?.isVideo == true

    val video = remember(post, media.video) { post.resolveVideoSource(media.video) }
    val remoteVideo = post.video.isNotBlank() || post.videoSources.isNotEmpty() || video != null
    val isVideo = localVideo || remoteVideo
    var loadedNotes by remember(post.site, post.id) { mutableStateOf<List<Note>?>(null) }
    var noteLoadError by remember(post.site, post.id) { mutableStateOf(false) }
    var retryNotes by remember(post.site, post.id) { mutableIntStateOf(0) }
    val notes = remember(post.width, post.height, loadedNotes) {
        normalizeNotes(post.width, post.height, loadedNotes.orEmpty())
    }
    val supportsNotes = post.supportsNotes && !isVideo
    LaunchedEffect(
        active, post.site, post.id, retryNotes, retryVersion, supportsNotes,
        post.width, post.height, preferOffline, downloadedRecord,
    ) {
        if (!active) return@LaunchedEffect
        if (preferOffline) {
            loadedNotes = try {
                if (downloadedRecord != null && !isVideo) loadOfflineNotes(post).orEmpty() else emptyList()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            noteLoadError = false
        } else if (!supportsNotes) {
            loadedNotes = emptyList()
            noteLoadError = false
        } else {
            try {
                loadedNotes = noteCache.getWithFallback(
                    post,
                    load = { loadNotes(post) },
                    fallback = { loadOfflineNotes(post) },
                )
                noteLoadError = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                loadedNotes = emptyList()
                noteLoadError = true
            }
        }
    }
    LaunchedEffect(active, post.site, post.id, notes, noteLoadError, preferOffline) {
        if (active) onSettledPage(post, notes, noteLoadError) { retryNotes++ }
    }
    val openLabel = stringResource(R.string.open_image)
    val openImage = {
        onOpenZoom(post, localUri, notes, noteLoadError) { retryNotes++ }
    }
    val imageModifier = Modifier.fillMaxSize().then(
        if (!showNotes || notes.isEmpty()) Modifier.clickable(onClickLabel = openLabel, onClick = openImage)
        else Modifier
    )
    val localPreview = if (localVideo && localUri != null) rememberLocalVideoThumbnail(localUri) else null
    when {
        localVideo && localUri != null -> {
            if (active) {
                val player = rememberVideoPlayer(post.site.id to post.id, localUri, initialVolume = 1f, initialLoop = false)
                VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = post.preview, previewBitmap = localPreview)
            }
        }
        localUri != null -> {
            val urls = remember(post, media.image, localUri) { post.artworkLocalCandidates(localUri, media.image) }
            Box(Modifier.fillMaxSize()) {
                ArtworkImage(urls, post.id, imageModifier, preview = null)
                if (showNotes && notes.isNotEmpty()) {
                    NoteOverlay(
                        postWidth = post.width,
                        postHeight = post.height,
                        notes = notes,
                        selectedId = selectedNoteId,
                        onSelect = onSelectNote,
                        onOutside = { onOutsideNote(post, localUri, notes, noteLoadError) { retryNotes++ } },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        video != null -> {
            if (active) {
                val player = rememberVideoPlayer(post.site.id to post.id, video.url, initialVolume = 1f, initialLoop = false)
                VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = post.preview)
            }
        }
        else -> {
            val urls = remember(post, media.image) { post.artworkRemoteCandidates(media.image) }
            val image = urls.firstOrNull()
            Box(Modifier.fillMaxSize()) {
                ArtworkImage(urls, post.id, imageModifier, preview = post.preview.takeIf { it != image })
                if (showNotes && notes.isNotEmpty()) {
                    NoteOverlay(
                        postWidth = post.width,
                        postHeight = post.height,
                        notes = notes,
                        selectedId = selectedNoteId,
                        onSelect = onSelectNote,
                        onOutside = { onOutsideNote(post, localUri, notes, noteLoadError) { retryNotes++ } },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }
}

private suspend fun recordOnlinePoolPage(
    site: Site,
    poolId: Long,
    ids: List<Long>,
    page: Int,
    policy: PoolReadingPolicy,
    localRecord: DownloadRecord?,
    resolveDisplayUri: (DownloadRecord) -> String?,
    cache: ArtworkConnectionsCache,
    load: suspend (String) -> List<Post>,
    record: (PoolPageSettlement) -> Unit,
) {
    val postId = ids[page]
    val batchSize = PoolMetadataLoader.BATCH_SIZE
    val firstBatch = page / batchSize * batchSize
    val snapshot = PoolOrderSnapshot(site, poolId, 0L, ids)
    val evidence = HashMap<Long, PoolPageEvidence>(ids.size)
    suspend fun loadBatch(start: Int): Result<List<Post>> {
        val batchIds = ids.subList(start, minOf(start + batchSize, ids.size))
        val requested = batchIds.toHashSet()
        val query = batchIds.joinToString(",", prefix = "id:")
        val result = cache.searches.await(query, load)
        (result.exceptionOrNull() as? CancellationException)?.let { throw it }
        if (result.isSuccess) {
            val found = LinkedHashMap<Long, Post>()
            for (item in result.getOrThrow()) {
                if (item.id in requested && item.site == site) found.putIfAbsent(item.id, item)
            }
            for (id in batchIds) {
                val post = found[id]
                evidence[id] = PoolPageEvidence(
                    online = if (post != null) PoolOnlineEvidence.Available(post) else PoolOnlineEvidence.Omitted,
                )
            }
        } else {
            val failure = result.exceptionOrNull() ?: return result
            if (failure.isPermanentBridgeError()) return result
            val err = failure.toPoolOnlineErrorEvidence(singlePost = requested.size == 1)
            val readable = localRecord != null && postId in requested &&
                withContext(Dispatchers.IO) { resolveDisplayUri(localRecord) != null }
            for (id in batchIds) {
                evidence[id] = PoolPageEvidence(
                    online = err,
                    local = if (id == postId) localRecord?.toPoolLocalEvidence(readable) ?: PoolLocalEvidence.None else PoolLocalEvidence.None,
                )
            }
        }
        return result
    }
    val batchResult = loadBatch(firstBatch)
    val currentDecision = evaluatePoolReading(snapshot, evidence, policy).decisionFor(postId)
    if (currentDecision?.status != PoolPageStatus.READABLE) return
    val settlement = PoolPageSettlement(postId, page, ids.size, completed = false)
    if (batchResult.isFailure) {
        record(settlement)
        return
    }
    // Check already-loaded tail in the current batch; any readable or unknown later page prevents completion.
    val laterInBatch = ids.subList(page + 1, minOf(firstBatch + batchSize, ids.size))
    val currentEval = evaluatePoolReading(snapshot, evidence, policy)
    if (laterInBatch.any { id -> currentEval.decisionFor(id)?.status != PoolPageStatus.CONFIRMED_UNREADABLE }) {
        record(settlement)
        return
    }
    if (firstBatch + batchSize < ids.size) record(settlement)
    for (start in firstBatch + batchSize until ids.size step batchSize) {
        val later = loadBatch(start)
        if (later.isFailure) return
        val tailEval = evaluatePoolReading(snapshot, evidence, policy)
        val batchIds = ids.subList(start, minOf(start + batchSize, ids.size))
        if (batchIds.any { id -> tailEval.decisionFor(id)?.status != PoolPageStatus.CONFIRMED_UNREADABLE }) return
    }
    record(settlement.copy(completed = true))
}