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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.data.NotesCache
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.resolveVideoSource
import net.exyz.app.ui.downloads.passesContentFilter
import net.exyz.app.ui.downloads.toLocalPost
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.ImageViewer
import net.exyz.app.ui.media.artworkLocalCandidates
import net.exyz.app.ui.media.artworkRemoteCandidates
import net.exyz.app.ui.media.VideoPlayer
import net.exyz.app.ui.media.rememberLocalVideoThumbnail
import net.exyz.app.ui.media.rememberVideoPlayer
import net.exyz.app.ui.navigation.ImmersiveUi
import net.exyz.app.ui.navigation.PredictivePage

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
    showNotes: Boolean,
    onToggleShowNotes: (Boolean) -> Unit,
    close: () -> Unit,
) {
    var zoomPost by remember { mutableStateOf<Post?>(null) }
    var zoomLocalUri by remember { mutableStateOf<String?>(null) }
    var zoomNotes by remember { mutableStateOf<List<Note>>(emptyList()) }
    var zoomNoteLoadError by remember { mutableStateOf(false) }
    var zoomRetryNotes by remember { mutableStateOf<(() -> Unit)?>(null) }
    var settledNotes by remember { mutableStateOf<List<Note>>(emptyList()) }
    var settledNoteLoadError by remember { mutableStateOf(false) }
    var settledRetryNotes by remember { mutableStateOf<(() -> Unit)?>(null) }
    var selectedNote by remember { mutableStateOf<Pair<Long, Note>?>(null) }
    val downloads by Downloads.records.collectAsStateWithLifecycle()
    val localPool = remember(downloads, site, poolId, currentPost) {
        val poolRecords = downloads.values
            .filter {
                it.siteValue == site && it.poolId == poolId &&
                    it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
            }
            .sortedWith(
                compareBy<DownloadRecord> { it.poolPosition ?: Int.MAX_VALUE }.thenBy { it.createdAt },
            )
            .toMutableList()
        if (poolRecords.none { it.postId == currentPost }) {
            downloads[Downloads.key(currentPost, site)]
                ?.takeIf { it.state == DownloadState.DONE && !it.localUri.isNullOrBlank() }
                ?.let { poolRecords += it }
        }
        if (poolRecords.isEmpty()) null
        else ArtworkPool(
            name = poolRecords.firstNotNullOfOrNull { it.poolName?.takeIf(String::isNotBlank) }.orEmpty(),
            postIds = poolRecords.map { it.postId },
        )
    }
    ImmersiveUi {
        Box(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                TopAppBar(
                    title = {
                        val title = cache.pools[poolId]?.getOrNull()?.name?.replace('_', ' ')
                            ?: localPool?.name?.takeIf { it.isNotBlank() }?.replace('_', ' ')
                            ?: stringResource(R.string.artwork_pool_id, poolId)
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    },
                    actions = {
                        if (settledNotes.isNotEmpty() || settledNoteLoadError) {
                            FilledTonalButton(onClick = {
                                val enabled = !showNotes
                                selectedNote = null
                                onToggleShowNotes(enabled)
                            }) {
                                Text(stringResource(if (showNotes) R.string.hide_notes else R.string.show_notes))
                            }
                            if (settledNoteLoadError) {
                                FilledTonalButton(onClick = { settledRetryNotes?.invoke() }) {
                                    Text(stringResource(R.string.retry_notes))
                                }
                            }
                        }
                    },
                )
            }) { padding ->
                Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadConnection(poolId, cache.pools, loadPool, fallback = localPool, wrap = { content ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
                    }) { pool ->
                        val ids = pool.postIds
                        if (ids.isEmpty()) {
                            Text(stringResource(R.string.artwork_connections_empty))
                            return@LoadConnection
                        }
                        val initial = ids.indexOf(currentPost).takeIf { it >= 0 } ?: 0
                        val pager = key(ids) { rememberPagerState(initialPage = initial) { ids.size } }
                        val scope = rememberCoroutineScope()
                        LaunchedEffect(pager.settledPage) { selectedNote = null }
                        Column(Modifier.fillMaxSize()) {
                            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                                val batchSize = 12
                                val start = page / batchSize * batchSize
                                val batchIds = ids.subList(start, minOf(start + batchSize, ids.size))
                                val query = batchIds.joinToString(",", prefix = "id:")
                                val (localBatch, hasLocalBatch) = remember(downloads, site, safe, rules, batchIds) {
                                    val records = batchIds.mapNotNull { id -> downloads[Downloads.key(id, site)] }
                                        .filter {
                                            it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
                                        }
                                    records.filter { it.passesContentFilter(safe, rules) }.map { it.toLocalPost() } to
                                        records.isNotEmpty()
                                }
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    LoadConnection(
                                        query,
                                        cache.searches,
                                        loadRelated,
                                        fallback = if (hasLocalBatch) localBatch else null,
                                        wrap = { content ->
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
                                        },
                                    ) { posts ->
                                        val localFallback = posts === localBatch
                                        val post = posts.find {
                                            it.id == ids[page] && (localFallback || (!safe || it.rating == "s") && !rules.hides(it))
                                        }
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
                                                selectedNoteId = selectedNote?.takeIf { it.first == post.id }?.second?.id,
                                                onSelectNote = { note -> selectedNote = post.id to note },
                                                onOutsideNote = { opened, localUri, notes, error, retry ->
                                                    if (selectedNote?.first == opened.id) {
                                                        selectedNote = null
                                                    } else {
                                                        selectedNote = null
                                                        zoomPost = opened
                                                        zoomLocalUri = localUri
                                                        zoomNotes = notes
                                                        zoomNoteLoadError = error
                                                        zoomRetryNotes = retry
                                                    }
                                                },
                                                onSettledPage = { _, notes, error, retry ->
                                                    settledNotes = notes
                                                    settledNoteLoadError = error
                                                    settledRetryNotes = retry
                                                },
                                                onOpenZoom = { opened, localUri, notes, error, retry ->
                                                    zoomPost = opened
                                                    zoomLocalUri = localUri
                                                    zoomNotes = notes
                                                    zoomNoteLoadError = error
                                                    zoomRetryNotes = retry
                                                },
                                            )
                                        }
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
                                Text(stringResource(R.string.artwork_page_number, pager.currentPage + 1, ids.size),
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
                }
            }
            val selected = selectedNote?.second
            if (showNotes && selected != null) {
                val index = settledNotes.indexOfFirst { it.id == selected.id }
                if (index >= 0) {
                    NoteReadingCard(
                        note = selected,
                        index = index,
                        count = settledNotes.size,
                        onPrevious = { if (index > 0) selectedNote = selectedNote?.first?.let { it to settledNotes[index - 1] } },
                        onNext = { if (index < settledNotes.lastIndex) selectedNote = selectedNote?.first?.let { it to settledNotes[index + 1] } },
                        onClose = { selectedNote = null },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
            zoomPost?.let { post ->
                PredictivePage(enabled = true, back = { zoomPost = null }) {
                    ImageViewer(
                        post = post,
                        quality = media.image,
                        localUri = zoomLocalUri,
                        notes = zoomNotes,
                        showNotes = showNotes,
                        onToggleShowNotes = onToggleShowNotes,
                        noteLoadError = zoomNoteLoadError,
                        onRetryNotes = { zoomRetryNotes?.invoke() },
                    ) { zoomPost = null }
                }
            }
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
    selectedNoteId: Long?,
    onSelectNote: (Note) -> Unit,
    onOutsideNote: (Post, String?, List<Note>, Boolean, () -> Unit) -> Unit,
    onSettledPage: (Post, List<Note>, Boolean, () -> Unit) -> Unit,
    onOpenZoom: (Post, String?, List<Note>, Boolean, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val downloads by Downloads.records.collectAsStateWithLifecycle()
    val localRecord = downloads[Downloads.key(post)]?.takeIf {
        it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
    }
    val localUri = localRecord?.let { Downloads.displayUri(context, it) }
    val localVideo = localRecord?.isVideo == true
    val remoteVideo = remember(post, media.video) {
        post.video.isNotBlank() || post.videoSources.isNotEmpty() || post.resolveVideoSource(media.video) != null
    }
    val video = remember(post, media.video) { post.resolveVideoSource(media.video) }
    val isVideo = localVideo || remoteVideo
    var loadedNotes by remember(post.site, post.id) { mutableStateOf<List<Note>?>(null) }
    var noteLoadError by remember(post.site, post.id) { mutableStateOf(false) }
    var retryNotes by remember(post.site, post.id) { mutableStateOf(0) }
    val notes = loadedNotes.orEmpty()
    val supportsNotes = !isVideo && post.hasNotes
    LaunchedEffect(post.site, post.id, retryNotes, supportsNotes) {
        if (!supportsNotes) {
            loadedNotes = emptyList()
            noteLoadError = false
        } else {
            try {
                loadedNotes = noteCache.get(post) { loadNotes(post) }
                noteLoadError = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                loadedNotes = emptyList()
                noteLoadError = true
            }
        }
    }
    LaunchedEffect(active, post.site, post.id, notes, noteLoadError) {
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
                val player = rememberVideoPlayer(post.site.id to post.id, localUri)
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
                val player = rememberVideoPlayer(post.site.id to post.id, video.url)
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

private fun Pair<Long, Note>? .letNote(index: Int): Pair<Long, Note>? = this
