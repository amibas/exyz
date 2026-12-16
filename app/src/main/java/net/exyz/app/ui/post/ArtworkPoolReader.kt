package net.exyz.app.ui.post

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.DownloadState
import net.exyz.app.data.Downloads
import net.exyz.app.model.Blacklist
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.resolveImage
import net.exyz.app.model.resolveVideoSource
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.VideoPlayer
import net.exyz.app.ui.media.rememberVideoPlayer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtworkPoolReader(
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
    Scaffold(topBar = {
        TopAppBar(title = {
            val title = cache.pools[poolId]?.getOrNull()?.name?.replace('_', ' ')
                ?: stringResource(R.string.artwork_pool_id, poolId)
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, navigationIcon = {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
            LoadConnection(poolId, cache.pools, loadPool, wrap = { content ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
            }) { pool ->
                val ids = pool.postIds
                if (ids.isEmpty()) {
                    Text(stringResource(R.string.artwork_connections_empty))
                    return@LoadConnection
                }
                val pager = rememberPagerState(initialPage = ids.indexOf(currentPost).coerceAtLeast(0)) { ids.size }
                val scope = rememberCoroutineScope()
                Column(Modifier.fillMaxSize()) {
                    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                        val batchSize = 12
                        val start = page / batchSize * batchSize
                        val query = ids.subList(start, minOf(start + batchSize, ids.size)).joinToString(",", prefix = "id:")
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LoadConnection(query, cache.searches, loadRelated, wrap = { content ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
                            }) { posts ->
                                val post = posts.find { it.id == ids[page] && (!safe || it.rating == "s") && !rules.hides(it) }
                                if (post == null) {
                                    Text(stringResource(R.string.artwork_connections_empty), Modifier.padding(16.dp))
                                } else {
                                    PoolPageMedia(post, media, pager.settledPage == page)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                val previous = (pager.settledPage - 1).coerceAtLeast(0)
                                scope.launch { pager.animateScrollToPage(previous) }
                            },
                            enabled = !pager.isScrollInProgress && pager.settledPage > 0,
                        ) {
                            Text(stringResource(R.string.artwork_previous_page))
                        }
                        Text(stringResource(R.string.artwork_page_number, pager.currentPage + 1, ids.size),
                            style = MaterialTheme.typography.labelLarge)
                        TextButton(
                            onClick = {
                                val next = (pager.settledPage + 1).coerceAtMost(ids.lastIndex)
                                scope.launch { pager.animateScrollToPage(next) }
                            },
                            enabled = !pager.isScrollInProgress && pager.settledPage < ids.lastIndex,
                        ) {
                            Text(stringResource(R.string.artwork_next_page))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PoolPageMedia(post: Post, media: MediaPreferences, active: Boolean) {
    val downloads by Downloads.records.collectAsStateWithLifecycle()
    val localRecord = downloads[Downloads.key(post.id)]?.takeIf {
        it.state == DownloadState.DONE && !it.localUri.isNullOrBlank()
    }
    val localUri = localRecord?.localUri?.takeIf { it.isNotBlank() }
    val localVideo = localRecord?.isVideo == true
    if (localVideo && localUri != null) {
        if (active) {
            val player = rememberVideoPlayer(post.id, localUri, visible = true)
            VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = "")
        }
    } else if (localUri != null) {
        ArtworkImage(localUri, post.id, Modifier.fillMaxSize(), preview = null)
    } else {
        val video = post.resolveVideoSource(media.video)
        if (video != null && active) {
            val player = rememberVideoPlayer(post.id, video.url, visible = true)
            VideoPlayer(player, Modifier.fillMaxSize(), fullscreen = true, preview = post.preview)
        } else {
            val image = post.resolveImage(media.image).ifBlank { post.sample.ifBlank { post.preview } }
            ArtworkImage(image, post.id, Modifier.fillMaxSize(), preview = post.preview.takeIf { it != image })
        }
    }
}
