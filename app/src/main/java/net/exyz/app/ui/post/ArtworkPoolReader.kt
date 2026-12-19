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
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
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
    loadPool: suspend (Long) -> ArtworkPool,
    loadRelated: suspend (String) -> List<Post>,
    close: () -> Unit,
) {
    var zoomPost by remember { mutableStateOf<Post?>(null) }
    var zoomLocalUri by remember { mutableStateOf<String?>(null) }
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
            TopAppBar(title = {
                val title = cache.pools[poolId]?.getOrNull()?.name?.replace('_', ' ')
                    ?: localPool?.name?.takeIf { it.isNotBlank() }?.replace('_', ' ')
                    ?: stringResource(R.string.artwork_pool_id, poolId)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }, navigationIcon = {
                IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            })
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
                                        PoolPageMedia(post, media, pager.settledPage == page) { opened, localUri ->
                                            zoomPost = opened
                                            zoomLocalUri = localUri
                                        }
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { scope.launch { pager.scrollToPage(0) } },
                                enabled = !pager.isScrollInProgress && pager.settledPage > 0,
                            ) {
                                Text(stringResource(R.string.artwork_first_page))
                            }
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
                            ) {
                                Text(stringResource(R.string.artwork_last_page))
                            }
                        }
                    }
                }
            }
        }
        zoomPost?.let { post ->
            PredictivePage(enabled = true, back = { zoomPost = null }) {
                ImageViewer(post, quality = media.image, localUri = zoomLocalUri) { zoomPost = null }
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
    onOpenZoom: (Post, String?) -> Unit,
) {
    val context = LocalContext.current
    val downloads by Downloads.records.collectAsStateWithLifecycle()
    val localRecord = downloads[Downloads.key(post)]?.takeIf {
        it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
    }
    val localUri = localRecord?.let { Downloads.displayUri(context, it) }
    val localVideo = localRecord?.isVideo == true
    val localPreview = if (localVideo && localUri != null) rememberLocalVideoThumbnail(localUri) else null
    val openLabel = stringResource(R.string.open_image)
    if (localVideo && localUri != null) {
        if (active) {
            val player = rememberVideoPlayer(post.site.id to post.id, localUri)
            VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = post.preview, previewBitmap = localPreview)
        }
    } else if (localUri != null) {
        val urls = remember(post, media.image, localUri) {
            post.artworkLocalCandidates(localUri, media.image)
        }
        ArtworkImage(urls, post.id,
            Modifier.fillMaxSize().clickable(onClickLabel = openLabel) { onOpenZoom(post, localUri) },
            preview = null)
    } else {
        val video = post.resolveVideoSource(media.video)
        if (video != null && active) {
            val player = rememberVideoPlayer(post.site.id to post.id, video.url)
            VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = post.preview)
        } else {
            val urls = remember(post, media.image) { post.artworkRemoteCandidates(media.image) }
            val image = urls.firstOrNull()
            ArtworkImage(urls, post.id,
                Modifier.fillMaxSize().clickable(onClickLabel = openLabel) { onOpenZoom(post, null) },
                preview = post.preview.takeIf { it != image })
        }
    }
}
