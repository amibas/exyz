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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import net.exyz.app.model.confirmedEnd
import net.exyz.app.model.evaluatePage
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolPageRef
import net.exyz.app.model.PoolPageRequest
import net.exyz.app.model.resolveVideoSource
import net.exyz.app.model.normalizeNotes
import net.exyz.app.model.supportsNotes
import net.exyz.app.ui.account.CachedFilterNotice
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.ui.downloads.message
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.ImageViewer
import net.exyz.app.ui.media.artworkLocalCandidates
import net.exyz.app.ui.media.artworkRemoteCandidates
import net.exyz.app.ui.media.VideoPlayer
import net.exyz.app.ui.media.rememberVideoPlayer
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import net.exyz.app.ui.navigation.ImmersiveUi
import net.exyz.app.ui.pools.PoolBookmarkToggle
import net.exyz.app.ui.pools.downloadedPoolRecords
import net.exyz.app.data.poolPositions
import net.exyz.app.ui.pools.evaluateDownloadedPool
import net.exyz.app.ui.pools.resolvePoolBookmarkStart
import net.exyz.app.ui.pools.hasFullDownload
import net.exyz.app.data.allowsPoolFallback
import net.exyz.app.ui.pools.hasDownloadedPoolPage
import net.exyz.app.ui.pools.isReadablePoolPage
import net.exyz.app.ui.pools.toPoolLocalEvidence
import net.exyz.app.model.ReadingProgress
import net.exyz.app.state.PoolBatchFetchResult
import net.exyz.app.ui.pools.PoolStartRecoveryCard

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
    policy: PoolReadingPolicy,
    cachedFilter: Boolean = false,
    cachedFilterRefreshing: Boolean = false,
    cachedFilterError: Int? = null,
    cachedFilterRetryAfterMs: Long = 0L,
    onRefreshPreferences: (() -> Unit)? = null,
    media: MediaPreferences,
    cache: ArtworkConnectionsCache,
    noteCache: NotesCache,
    loadPool: suspend (Long) -> ArtworkPool,
    loadBatch: suspend (List<Long>) -> PoolBatchFetchResult,
    loadNotes: suspend (Post) -> List<Note>,
    loadOfflineNotes: suspend (Post) -> List<Note>? = { null },
    onRefreshNotes: suspend (Long) -> OfflineNotesRefreshResult = { OfflineNotesRefreshResult() },
    showNotes: Boolean,
    onToggleShowNotes: (Boolean) -> Unit,
    onPageSettled: suspend PoolPageRequest.(PoolPageSettlement) -> Unit = {},
    loadProgress: (suspend (Long) -> ReadingProgress?)? = null,
    close: () -> Unit,
    poolBookmarked: Boolean = false,
    onTogglePoolBookmark: ((PoolSummary) -> Unit)? = null,
    knownPoolPostCount: Long? = null,
    downloadRecords: StateFlow<Map<DownloadKey, DownloadRecord>> = MutableStateFlow(emptyMap()),
    resolveDisplayUri: (DownloadRecord) -> String? = { it.localUri },
    sessionEpoch: Long = 0L,
    orderVersion: Long = 0L,
    policyCurrent: () -> Boolean = { true },
    confirmSinglePost: (suspend (Long) -> PoolOnlineEvidence)? = null,
    entered: MutableState<Boolean> = rememberSaveable(site, poolId, currentPost) { mutableStateOf(false) },
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val safe = policy.safe
    val rules = policy.rules
    val offlineOnly = policy.offlineOnly
    var zoomTarget by remember(site, poolId, policy) { mutableStateOf<PoolZoomTarget?>(null) }
    var selectedNote by remember(site, poolId, policy) { mutableStateOf<Pair<Long, Note>?>(null) }
    var settledPostId by remember(site, poolId, currentPost, sessionEpoch) { mutableStateOf<Long?>(null) }
    // Restore from Room, never from a saved pager index or the interrupted navigation target.
    var restoring by remember(site, poolId, currentPost) { mutableStateOf(entered.value && loadProgress != null) }
    // Only a fresh open or a turn within the same pager can commit a media settlement.
    var pendingOpen by remember(site, poolId, currentPost, sessionEpoch, policy) {
        mutableStateOf(currentPost.takeUnless { entered.value })
    }
    var lastPosition by rememberSaveable(site, poolId, currentPost) { mutableIntStateOf(0) }
    var startPost by remember(site, poolId, currentPost) { mutableStateOf<Long?>(currentPost) }
    LaunchedEffect(entered) { entered.value = true }
    val pageNotes = remember(site, poolId, policy) { mutableStateMapOf<Long, PageNoteState>() }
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
    var localPending by remember(localRecords, policy) { mutableStateOf(true) }
    var allFiltered by remember(localRecords, policy) { mutableStateOf(false) }
    var localPages by remember(localRecords, policy) { mutableStateOf(emptyMap<Long, DownloadRecord>()) }
    LaunchedEffect(localRecords, policy, resolveDisplayUri) {
        val checked = withContext(Dispatchers.IO) {
            val decision = evaluateDownloadedPool(localRecords, null, policy) { resolveDisplayUri(it) != null }
            val readableIds = decision?.readable.orEmpty().mapTo(HashSet()) { it.postId }
            localRecords.filter { it.postId in readableIds }.associateBy { it.postId } to decision
        }
        localPages = checked.first
        allFiltered = checked.second?.decisions?.all {
            when (it.reason) {
                PoolPageReason.FILTERED_SAFE_MODE, PoolPageReason.FILTERED_BLACKLIST, PoolPageReason.FILTERED_AUTHOR -> true
                else -> false
            }
        } == true
        localPending = false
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
    val poolFallback = !offlineOnly && cache.pools[poolId]?.exceptionOrNull()?.allowsPoolFallback() == true
    val offlineConfirmed = offlineOnly || poolFallback
    val displayedPool = if (offlineConfirmed) localPool else cache.pools[poolId]?.getOrNull()
    val missingFiles = remember(downloads, site) { mutableStateMapOf<Long, Boolean>() }
    fun missingFile(id: Long) {
        missingFiles[id] = true
        localPages = localPages - id
    }
    fun readableRecord(id: Long): DownloadRecord? = if (offlineOnly) localPages[id] else downloads[downloadKey(id, site)]
        ?.takeIf { id !in missingFiles && !policy.siteAccessDenied && id !in policy.deniedIds && id !in policy.revokedIds && it.isReadablePoolPage(safe, rules, policy.blockAuthors) }
    ImmersiveUi {
        Box(Modifier.fillMaxSize()) {
            Scaffold(bottomBar = {
                if (cachedFilter) {
                    CachedFilterNotice(
                        modifier = Modifier.navigationBarsPadding(),
                        refreshing = cachedFilterRefreshing,
                        error = cachedFilterError,
                        retryAfterMs = cachedFilterRetryAfterMs,
                        onRefresh = onRefreshPreferences,
                    )
                }
            }, topBar = {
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
                                    postIds = if (offlineConfirmed) emptyList() else displayedPool?.postIds.orEmpty(),
                                    summaryOnly = offlineConfirmed,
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
                    var frozenOrder by remember(site, poolId, sessionEpoch, currentPost, offlineOnly) {
                        mutableStateOf<PoolOrderSnapshot?>(null)
                    }
                    val renderPool: @Composable (ArtworkPool) -> Unit = renderPool@{ pool ->
                        val offline = pool === localPool
                        val snapshot = if (offline) remember(pool, offlineCount, site, poolId, sessionEpoch) {
                            PoolOrderSnapshot(site, poolId, orderVersion, pool.postIds, declaredCount = offlineCount.toLong())
                        } else frozenOrder ?: PoolOrderSnapshot(
                            site, poolId, orderVersion, pool.postIds, pool.summary?.orderKnown ?: true, pool.summary?.postCount,
                        ).also { if (it.orderKnown) frozenOrder = it }
                        val ids = snapshot.orderedIds
                        if (!snapshot.orderKnown) {
                            Column {
                                Text(stringResource(R.string.artwork_connections_error))
                                TextButton({ cache.pools.load(poolId, loadPool, retry = true) }) { Text(stringResource(R.string.retry)) }
                            }
                            return@renderPool
                        }
                        if (ids.isEmpty()) {
                            Text(stringResource(R.string.artwork_connections_empty))
                            return@renderPool
                        }
                        if (restoring && loadProgress != null) {
                            LaunchedEffect(snapshot, policy, cache) {
                                val progress = loadProgress(poolId)
                                var unresolved: Long? = null
                                val start = resolvePoolBookmarkStart(
                                    pool = pool.summary.takeUnless { offline },
                                    snapshot = snapshot.takeUnless { offline },
                                    downloads = if (offline) localRecords else downloads.values.toList(),
                                    progress = progress,
                                    policy = policy,
                                    displayUri = resolveDisplayUri,
                                    onDecision = { unresolved = it.unresolvedTarget?.postId },
                                    loadBatch = { batch -> cache.poolBatches.await(batch, loadBatch).getOrThrow() },
                                )
                                startPost = start?.startPostId ?: unresolved
                                restoring = false
                            }
                            Text(stringResource(R.string.loading_art))
                            return@renderPool
                        }
                        val anchor = settledPostId ?: startPost
                        val target = anchor?.let(snapshot::denseIndexOf) ?: if (offline) {
                            val mark = ReadingProgress(site, poolId, anchor, localPositions[anchor] ?: lastPosition, offlineCount, false, 0)
                            evaluateDownloadedPool(localPages.values.toList(), mark, policy) { true }
                                ?.selected?.postId?.let(snapshot::denseIndexOf) ?: -1
                        } else -1
                        if (target < 0) {
                            Text(stringResource(R.string.pool_bookmarks_pages_unavailable))
                            return@renderPool
                        }
                        val pager = remember(snapshot, currentPost) {
                            androidx.compose.foundation.pager.PagerState(currentPage = target) { ids.size }
                        }
                        val scope = rememberCoroutineScope()
                        val total = if (offline) maxOf(ids.size, offlineCount) else maxOf(snapshot.rawIds.size, snapshot.declaredCount?.toInt() ?: 0)
                        val refusals = remember(snapshot) { mutableStateMapOf<Long, PoolOnlineEvidence>() }
                        val jump = remember(pager, pager.settledPage, pager.isScrollInProgress, policy, cache) { Any() }
                        val activeJump by rememberUpdatedState(jump)
                        var previousPage by remember(pager) { mutableIntStateOf(target) }
                        LaunchedEffect(pager, pager.settledPage) {
                            selectedNote = null
                            val page = pager.settledPage
                            if (page != previousPage) {
                                previousPage = page
                                pendingOpen = ids[page]
                            }
                        }
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                                val batchIds = ids.batchAt(page)
                                val pageId = ids[page]
                                val slot = if (offline) localPositions[pageId] ?: page else snapshot.entries[page].slot
                                val requested = PoolPageRef(pageId, slot)
                                val localRecord = if (offline) localPages[pageId] else readableRecord(pageId)
                                val result = if (offline) null else cache.poolBatches[batchIds]
                                if (!offline) {
                                    LaunchedEffect(cache, batchIds) { cache.poolBatches.load(batchIds, loadBatch) }
                                }
                                val batch = result?.getOrNull()
                                val failure = result?.exceptionOrNull() ?: batch?.error
                                val online = batch?.postsById?.get(pageId)?.takeIf { it.site == site }
                                val failed = failure != null && online == null && (batch == null || batch.failed(pageId))
                                val omitted = batch != null && !failed && online == null
                                var attempt by remember(pageId, batch) { mutableIntStateOf(0) }
                                var confirmation by remember(pageId, batch) { mutableStateOf(refusals[pageId]) }
                                val active = pager.settledPage == page && !pager.isScrollInProgress
                                if (omitted && active && confirmSinglePost != null && pageId !in policy.revokedIds && pageId !in refusals) {
                                    LaunchedEffect(pageId, batch, attempt) {
                                        val confirmed = confirmSinglePost(pageId)
                                        if (confirmed is PoolOnlineEvidence.Available && confirmed.post.id == pageId && confirmed.post.site == site) {
                                            cache.poolBatches.prime(batchIds, batch.withConfirmation(confirmed.post))
                                        } else {
                                            confirmation = confirmed
                                            if (confirmed is PoolOnlineEvidence.AccessDenied || confirmed == PoolOnlineEvidence.ConfirmedAbsent || confirmed == PoolOnlineEvidence.Deleted) {
                                                refusals[pageId] = confirmed
                                            }
                                        }
                                    }
                                }
                                val fallback = failed && pageId !in refusals && failure.allowsPoolFallback()
                                var available by remember(localRecord, fallback, policy, failure) { mutableStateOf(offline) }
                                LaunchedEffect(localRecord, fallback, policy, failure, resolveDisplayUri) {
                                    if (fallback && localRecord != null) {
                                        available = withContext(Dispatchers.IO) { resolveDisplayUri(localRecord) != null }
                                        if (!available) localPages = localPages - pageId
                                    }
                                }
                                val localFallback = offline || fallback
                                val candidate = if (localFallback) localRecord?.toLocalPost()?.copy(original = "") else online
                                val pagePolicy = if (offline == policy.offlineOnly) policy else policy.copy(offlineOnly = offline)
                                val pageEvidence = result.pageEvidence(
                                    pageId, site, refusals[pageId], localRecord?.takeIf { localFallback && available },
                                )
                                val pageDecision = evaluatePage(requested, pageEvidence, pagePolicy)
                                val post = candidate.takeIf { pageDecision.status == PoolPageStatus.READABLE && policyCurrent() }
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    when {
                                        !offline && result == null -> Text(stringResource(R.string.loading_art))
                                        post != null -> key(snapshot, sessionEpoch, requested, post, localRecord, pagePolicy, media, cache) {
                                            val openedRecords = downloads
                                            val sourceRecord = openedRecords[downloadKey(pageId, site)]
                                            fun current() = policyCurrent() && (offline || cache.poolBatches[batchIds] == result) &&
                                                (localRecord == null || downloadRecords.value[downloadKey(pageId, site)] == sourceRecord) &&
                                                evaluatePage(requested, pageEvidence, pagePolicy).status == PoolPageStatus.READABLE
                                            PoolPageMedia(
                                                post = post,
                                                media = media,
                                                active = active,
                                                stillCurrent = ::current,
                                                onMediaSettled = mediaSettled@{ openedUri ->
                                                    fun settled() = activeJump === jump && !pager.isScrollInProgress && pager.settledPage == page && current()
                                                    if (settled()) {
                                                        lastPosition = slot
                                                        settledPostId = requested.postId
                                                        if (pendingOpen != pageId) return@mediaSettled
                                                        pendingOpen = null
                                                        fun complete() = if (offline) {
                                                            localRecord?.poolPosition == offlineCount - 1 && page == ids.lastIndex &&
                                                                localRecords.hasFullDownload(offlineCount, ids.size) &&
                                                                openedRecords == downloadRecords.value
                                                        } else snapshot.completeAt(page, total, cache, refusals, pagePolicy)
                                                        val request = PoolPageRequest(snapshot, sessionEpoch, requested, ::complete) {
                                                            (openedUri == null || (localRecord != null && resolveDisplayUri(localRecord) == openedUri)) && settled()
                                                        }
                                                        settledCallback(request, PoolPageSettlement(pageId, slot, maxOf(total, slot + 1), complete()))
                                                    }
                                                },
                                                showNotes = showNotes,
                                                noteCache = noteCache,
                                                loadNotes = loadNotes,
                                                loadOfflineNotes = { target ->
                                                    val record = downloads[downloadKey(target)]
                                                    if (record == null || record.isReadablePoolPage(safe, rules, policy.blockAuthors)) {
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
                                                    missingFile(pageId)
                                                    if (!offline) available = false
                                                },
                                                onNotes = { opened, notes, error, _ ->
                                                    pageNotes[opened.id] = (pageNotes[opened.id] ?: PageNoteState()).copy(
                                                        notes = notes, loadError = error, online = !localFallback,
                                                    )
                                                },
                                                onOpenZoom = { opened, localUri, _, _, _ ->
                                                    zoomTarget = PoolZoomTarget(opened, localUri, localFallback)
                                                },
                                            )
                                        }
                                        !active -> Unit
                                        pageDecision.status == PoolPageStatus.UNKNOWN -> {
                                            val alternative = snapshot.knownAlternative(page, cache, policy, refusals, localPages)
                                            PoolStartRecoveryCard(
                                                message = if (omitted) stringResource(R.string.pool_detail_target_inconclusive, slot + 1)
                                                    else stringResource(R.string.artwork_connections_error),
                                                retryEnabled = !omitted || confirmation != null || confirmSinglePost == null,
                                                onRetry = {
                                                    pendingOpen = pageId
                                                    if (omitted && confirmSinglePost != null) {
                                                        confirmation = null
                                                        attempt++
                                                    } else cache.poolBatches.load(batchIds, loadBatch, retry = true)
                                                },
                                                alternativeLabel = alternative?.let { stringResource(R.string.pool_detail_open_alternative, snapshot.entries[it].slot + 1) },
                                                onOpenAlternative = alternative?.let { index -> { scope.launch { pager.scrollToPage(index) } } },
                                            )
                                        }
                                        pageDecision.confirmedIndividual -> Text(stringResource(R.string.pool_detail_refused), Modifier.padding(16.dp))
                                        failed -> Text(stringResource(R.string.artwork_connections_error), Modifier.padding(16.dp))
                                        else -> Text(stringResource(R.string.artwork_pool_hidden), Modifier.padding(16.dp))
                                    }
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
                                val position = if (offline) localPositions[ids[pager.currentPage]] else snapshot.entries[pager.currentPage].slot
                                val number = (position ?: pager.currentPage) + 1
                                Text(stringResource(R.string.artwork_page_number, number, maxOf(total, number)),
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
                    if (policy.siteAccessDenied) {
                        Text(stringResource(R.string.pool_bookmarks_pages_unavailable))
                    } else if (offlineConfirmed && localPending) {
                        Text(stringResource(R.string.loading_art))
                    } else if (offlineConfirmed && allFiltered) {
                        Text(stringResource(R.string.artwork_pool_hidden))
                    } else if (offlineOnly) {
                        if (localPool != null) renderPool(localPool)
                        else Text(stringResource(R.string.pool_bookmarks_pages_unavailable))
                    } else {
                        LoadConnection(poolId, cache.pools, loadPool, fallback = localPool.takeIf { poolFallback }, render = renderPool)
                    }
                }
            }
            zoomTarget?.takeIf { policyCurrent() }?.let { target ->
                val state = pageNotes[target.post.id] ?: PageNoteState()
                val zoomRecord = target.localUri?.let { readableRecord(target.post.id) }
                var zoomUri by remember(target, zoomRecord) { mutableStateOf<String?>(null) }
                LaunchedEffect(target, zoomRecord) {
                    if (target.localUri != null) {
                        val uri = zoomRecord?.let { withContext(Dispatchers.IO) { resolveDisplayUri(it) } }
                        if (uri == target.localUri && policyCurrent()) {
                            zoomUri = uri
                        } else {
                            if (uri == null) missingFile(target.post.id)
                            zoomTarget = null
                        }
                    }
                }
                if (target.localUri != null && zoomUri == null) return@let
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
                    localUri = zoomUri,
                    localOnly = target.offline,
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
    onNotes: (Post, List<Note>, Boolean, () -> Unit) -> Unit,
    stillCurrent: () -> Boolean,
    onMediaSettled: suspend (String?) -> Unit,
    onOpenZoom: (Post, String?, List<Note>, Boolean, () -> Unit) -> Unit,
) {
    val downloadedRecord = localRecord?.takeIf { it.hasDownloadedPoolPage() }
    var resolvedUri by remember(downloadedRecord) { mutableStateOf<String?>(null) }
    var resolving by remember(downloadedRecord) { mutableStateOf(downloadedRecord != null) }
    LaunchedEffect(downloadedRecord, resolveDisplayUri) {
        if (downloadedRecord != null) {
            resolvedUri = withContext(Dispatchers.IO) { resolveDisplayUri(downloadedRecord) }
            resolving = false
            if (preferOffline && resolvedUri == null) onMissingLocal()
        }
    }
    val localUri = resolvedUri
    if (resolving || (preferOffline && localUri == null) || !stillCurrent()) return
    val videoUrl = if (localUri != null) localUri.takeIf { downloadedRecord?.isVideo == true }
        else remember(post, media.video) { post.resolveVideoSource(media.video)?.url }
    val isVideo = videoUrl != null
    var loaded by remember(localUri, isVideo && active) { mutableStateOf<String?>(null) }
    var revealed by remember(localUri, active) { mutableStateOf(false) }
    val opened: (String) -> Unit = { loaded = it }
    LaunchedEffect(loaded, active) {
        val source = loaded ?: return@LaunchedEffect
        suspend fun eligible(): Boolean {
            if (source == localUri && downloadedRecord != null &&
                withContext(Dispatchers.IO) { resolveDisplayUri(downloadedRecord) } != source) {
                revealed = false
                onMissingLocal()
                return false
            }
            return stillCurrent()
        }
        if (!active || !eligible()) return@LaunchedEffect
        revealed = true
        androidx.compose.runtime.withFrameNanos { }
        if (eligible()) onMediaSettled(localUri?.takeIf { it == source })
    }
    var loadedNotes by remember(post.site, post.id, preferOffline) { mutableStateOf<List<Note>?>(null) }
    var noteLoadError by remember(post.site, post.id, preferOffline) { mutableStateOf(false) }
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
        if (active) onNotes(post, notes, noteLoadError) { retryNotes++ }
    }
    val openLabel = stringResource(R.string.open_image)
    val displayedLocal = localUri?.takeIf { it == loaded }
    val openImage = {
        if (stillCurrent()) onOpenZoom(post, displayedLocal, notes, noteLoadError) { retryNotes++ }
    }
    val imageModifier = Modifier.fillMaxSize().then(
        if (revealed && (!showNotes || notes.isEmpty())) Modifier.clickable(onClickLabel = openLabel, onClick = openImage)
        else Modifier
    )
    when {
        videoUrl != null -> if (active) {
            var failed by remember(videoUrl) { mutableStateOf(false) }
            if (failed) {
                Text(stringResource(if (localUri != null) R.string.download_open_failed else R.string.artwork_connections_error))
            } else {
                val player = rememberVideoPlayer(post.site.id to post.id, videoUrl, initialVolume = 1f, initialLoop = false)
                VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true,
                    onOpened = { opened(videoUrl) },
                    onOpenFailed = { loaded = null; revealed = false; failed = true })
                if (!revealed) Surface(Modifier.fillMaxSize()) {}
            }
        }
        else -> {
            val urls = remember(post, media.image, localUri, preferOffline) {
                if (localUri != null) post.artworkLocalCandidates(localUri, media.image, localOnly = preferOffline)
                else post.artworkRemoteCandidates(media.image).ifEmpty { listOf(post.original.ifBlank { post.sample }) }
            }
            Box(Modifier.fillMaxSize()) {
                ArtworkImage(urls, post.id, imageModifier,
                    preview = post.preview.takeIf { localUri == null && it != urls.firstOrNull() },
                    onOpened = opened, revealMedia = revealed)
                if (revealed && showNotes && notes.isNotEmpty()) {
                    NoteOverlay(
                        postWidth = post.width,
                        postHeight = post.height,
                        notes = notes,
                        selectedId = selectedNoteId,
                        onSelect = onSelectNote,
                        onOutside = { if (stillCurrent()) onOutsideNote(post, displayedLocal, notes, noteLoadError) { retryNotes++ } },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
    }
}

private fun List<Long>.batchAt(page: Int): List<Long> {
    val size = PoolMetadataLoader.BATCH_SIZE
    val start = page / size * size
    return subList(start, minOf(start + size, this.size))
}

private fun Result<PoolBatchFetchResult>?.pageEvidence(
    id: Long,
    site: Site,
    refusal: PoolOnlineEvidence?,
    local: DownloadRecord? = null,
): PoolPageEvidence {
    val batch = this?.getOrNull()
    val post = batch?.postsById?.get(id)?.takeIf { it.site == site }
    val failure = this?.exceptionOrNull() ?: batch?.error
    val online = when {
        post != null -> PoolOnlineEvidence.Available(post)
        refusal != null -> refusal
        this == null -> PoolOnlineEvidence.NotLoaded
        failure != null && (batch == null || batch.failed(id)) -> failure.toPoolOnlineErrorEvidence()
        else -> PoolOnlineEvidence.Omitted
    }
    return PoolPageEvidence(online, local?.toPoolLocalEvidence(true) ?: PoolLocalEvidence.None, refusal != null && post == null)
}

private fun PoolOrderSnapshot.completeAt(
    page: Int,
    total: Int,
    cache: ArtworkConnectionsCache,
    refusals: Map<Long, PoolOnlineEvidence>,
    policy: PoolReadingPolicy,
): Boolean = confirmedEnd(page, entries[page].slot, total) { index ->
    val next = entries[index]
    val result = cache.poolBatches[orderedIds.batchAt(index)]
    evaluatePage(next, result.pageEvidence(next.postId, site, refusals[next.postId]), policy)
}

private fun PoolOrderSnapshot.knownAlternative(
    page: Int,
    cache: ArtworkConnectionsCache,
    policy: PoolReadingPolicy,
    refusals: Map<Long, PoolOnlineEvidence>,
    localPages: Map<Long, DownloadRecord>,
): Int? {
    val evidence = HashMap<Long, PoolPageEvidence>()
    for (batchIds in orderedIds.chunked(PoolMetadataLoader.BATCH_SIZE)) {
        val result = cache.poolBatches[batchIds] ?: continue
        for (id in batchIds) evidence[id] = result.pageEvidence(id, site, refusals[id], localPages[id])
    }
    val target = ReadingProgress(site, poolId, orderedIds[page], entries[page].slot, orderedIds.size, false, 0)
    return evaluatePoolReading(this, evidence, policy, target).alternative?.postId?.let(::denseIndexOf)
}
