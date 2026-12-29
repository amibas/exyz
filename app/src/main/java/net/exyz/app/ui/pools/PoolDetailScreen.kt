package net.exyz.app.ui.pools

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.ui.post.ProfileLink
import net.exyz.app.data.ArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageEvidence
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.evaluatePoolReading
import net.exyz.app.state.PoolDetailController
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.gallery.PostCard
import net.exyz.app.ui.post.PoolDownloadAction
import net.exyz.app.ui.post.RichText
import net.exyz.app.ui.theme.appFullShape
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val EmptyBlacklist = Blacklist("")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PoolDetailScreen(
    pool: PoolSummary,
    site: Site,
    controller: PoolDetailController,
    downloadAction: PoolDownloadAction,
    saved: Set<Long> = emptySet(),
    display: GalleryDisplaySettings = GalleryDisplaySettings(),
    showStats: Boolean = true,
    safe: Boolean = false,
    rules: Blacklist = EmptyBlacklist,
    pendingFavorites: Set<Long> = emptySet(),
    readingProgress: ReadingProgress? = null,
    back: () -> Unit,
    openPost: (Post) -> Unit,
    onStartReading: (Long) -> Unit = {},
    bookmark: (Post) -> Unit = {},
    favorite: (Post) -> Unit = {},
    poolBookmarked: Boolean = false,
    onTogglePoolBookmark: (() -> Unit)? = null,
    localPosts: List<Post>? = null,
    loadingPool: Boolean = false,
    orderError: Int? = null,
    retryOrder: () -> Unit = controller::retry,
    localPagesFiltered: Boolean = false,
    localPositions: Map<Long, Int> = emptyMap(),
    localDisplayUris: Map<Long, String> = emptyMap(),
    chooseBookmarkFolder: ((Post) -> Unit)? = null,
    openProfile: ((Long, String) -> Unit)? = null,
    manageController: Boolean = true,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (manageController) {
        LaunchedEffect(controller, pool, site, localPosts) { controller.open(pool, site, localPosts) }
        LaunchedEffect(controller, safe, rules) { controller.setContentFilter(safe, rules) }
    }

    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val waitingForOpen = state.pool != pool
    val visiblePosts = if (waitingForOpen) emptyList() else state.visiblePosts
    val nearEnd by remember(gridState, visiblePosts.size) {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            visiblePosts.isNotEmpty() && info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, visiblePosts.size, state.loading, state.loadingMore, state.endReached, state.error) {
        if (nearEnd && !state.loading && !state.loadingMore && !state.endReached && state.error == null) {
            controller.loadMore()
        }
    }

    val poolEmpty = !waitingForOpen && state.poolEmpty
    val localPagesUnavailable = localPosts?.isEmpty() == true && pool.postCount > 0
    val resumePostId = remember(pool, state, readingProgress, localPositions) {
        if (waitingForOpen) null else resolvePoolResumeTarget(pool, state, readingProgress, localPositions)
    }
    val progressPostId = resumePostId.takeIf { readingProgress != null && !readingProgress.completed }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        pool.displayName.ifBlank { stringResource(R.string.artwork_pool_id, pool.id) },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = if (display.columns == GalleryDisplaySettings.AUTO_COLUMNS) {
                GridCells.Adaptive(152.dp)
            } else {
                GridCells.Fixed(display.columns.coerceAtLeast(1))
            },
            state = gridState,
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "pool_header", span = { GridItemSpan(maxLineSpan) }) {
                PoolHeaderCard(
                    pool = pool,
                    downloadEnabled = localPosts == null && pool.postIds.isNotEmpty(),
                    downloadAction = downloadAction,
                    onStartReading = {
                        scope.launch {
                            controller.resolveStart(readingProgress, localPositions)?.let(onStartReading)
                        }
                    },
                    readingEnabled = !waitingForOpen && !state.resolvingStart && (
                        resumePostId != null || (!state.loading && state.hasMore &&
                            (state.error == null || state.decision?.readable?.isNotEmpty() == true))
                    ),
                    resolvingStart = state.resolvingStart,
                    continuePage = readingProgress?.takeUnless { it.completed }?.let { progress ->
                        val index = if (localPosts != null) localPositions[resumePostId]
                        else resumePostId?.let(pool.postIds::indexOf)?.takeIf { it >= 0 }
                        ((index ?: progress.lastPageIndex).toLong() + 1).coerceIn(1L, maxOf(1L, pool.postCount))
                    },
                    poolBookmarked = poolBookmarked,
                    onTogglePoolBookmark = onTogglePoolBookmark,
                    openProfile = openProfile.takeIf { site.capabilities.userProfiles },
                )
            }
            if (pool.description.isNotBlank()) {
                item(key = "pool_description", span = { GridItemSpan(maxLineSpan) }) {
                    PoolDescriptionCard(pool, site)
                }
            }
            val startRecovery = state.startDecision?.takeIf { !waitingForOpen && it.unresolvedTarget != null }
            val unresolvedTarget = startRecovery?.unresolvedTarget
            if (startRecovery != null && unresolvedTarget != null) {
                val targetPage = unresolvedTarget.slot + 1
                val inconclusive = startRecovery.decisionFor(unresolvedTarget.postId)?.reason == PoolPageReason.OMITTED_IN_BATCH
                val alternative = startRecovery.alternative
                val alternativePage = alternative?.let { it.slot + 1 }
                item(key = "pool_start_recovery", span = { GridItemSpan(maxLineSpan) }) {
                    PoolStartRecoveryCard(
                        message = stringResource(
                            if (inconclusive) R.string.pool_detail_target_inconclusive else R.string.pool_detail_target_failed,
                            targetPage,
                        ),
                        retryEnabled = !state.resolvingStart,
                        onRetry = {
                            scope.launch {
                                controller.resolveStart(readingProgress, localPositions, retryUnresolved = true)?.let(onStartReading)
                            }
                        },
                        alternativeLabel = alternativePage?.let { stringResource(R.string.pool_detail_open_alternative, it) },
                        onOpenAlternative = alternative?.let { alt ->
                            {
                                controller.clearStartRecovery()
                                onStartReading(alt.postId)
                            }
                        },
                    )
                }
            }
            when {
                !pool.orderKnown && orderError != null && localPosts == null -> item(key = "order_error", span = { GridItemSpan(maxLineSpan) }) {
                    PoolDetailError(orderError, retryOrder)
                }
                (!pool.orderKnown && localPosts == null) || ((poolEmpty || localPagesUnavailable) && loadingPool) -> item(key = "pool_loading", span = { GridItemSpan(maxLineSpan) }) {
                    PoolDetailLoading(stringResource(R.string.pool_detail_loading))
                }
                poolEmpty || localPagesUnavailable -> item(key = "pool_empty", span = { GridItemSpan(maxLineSpan) }) {
                    PoolDetailEmptyState(
                        message = stringResource(
                            when {
                                localPagesFiltered -> R.string.pool_detail_filtered_all
                                localPagesUnavailable -> R.string.pool_bookmarks_pages_unavailable
                                else -> R.string.pool_detail_empty
                            },
                        ),
                        showLoadMore = false,
                        onLoadMore = {},
                    )
                }
                waitingForOpen || (state.loading && visiblePosts.isEmpty()) -> item(
                    key = "pool_loading",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    PoolDetailLoading(stringResource(R.string.pool_detail_loading))
                }
                else -> {
                    items(visiblePosts, key = { it.id }) { post ->
                        val current = post.id == progressPostId
                        Box(
                            Modifier
                                .then(
                                    if (current) Modifier.semantics { selected = true }.border(
                                        2.dp,
                                        MaterialTheme.colorScheme.primary,
                                        MaterialTheme.shapes.large,
                                    ) else Modifier,
                                )
                                .padding(if (current) 2.dp else 0.dp),
                        ) {
                            PostCard(
                                post = localDisplayUris[post.id]?.let { post.copy(preview = it) } ?: post,
                                saved = post.id in saved,
                                rank = null,
                                display = display,
                                previewSize = null,
                                favoritePending = post.id in pendingFavorites,
                                showStats = showStats && display.showScore,
                                enabled = true,
                                open = {
                                    controller.clearStartRecovery()
                                    openPost(post)
                                },
                                bookmark = { bookmark(post) },
                                chooseBookmarkFolder = chooseBookmarkFolder?.let { choose -> { choose(post) } },
                                favorite = { favorite(post) },
                            )
                        }
                    }
                    if (state.loadingMore) {
                        item(key = "pool_loading_more", span = { GridItemSpan(maxLineSpan) }) {
                            PoolDetailLoading(stringResource(R.string.pool_detail_loading_more))
                        }
                    }
                    if (state.error != null) {
                        item(key = "pool_error", span = { GridItemSpan(maxLineSpan) }) {
                            PoolDetailError(state.error!!, controller::retry)
                        }
                    }
                    if (!state.loading && !state.loadingMore && state.error == null && visiblePosts.isEmpty()) {
                        val messageRes = when {
                            state.filteredEmpty && !state.endReached -> R.string.pool_detail_filtered_partial
                            state.filteredEmpty -> R.string.pool_detail_filtered_all
                            else -> R.string.pool_detail_empty
                        }
                        item(key = "pool_empty_state", span = { GridItemSpan(maxLineSpan) }) {
                            PoolDetailEmptyState(
                                message = stringResource(messageRes),
                                showLoadMore = state.hasMore,
                                onLoadMore = controller::loadMore,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PoolHeaderCard(
    pool: PoolSummary,
    downloadEnabled: Boolean,
    downloadAction: PoolDownloadAction,
    onStartReading: () -> Unit,
    readingEnabled: Boolean,
    resolvingStart: Boolean,
    continuePage: Long? = null,
    poolBookmarked: Boolean,
    onTogglePoolBookmark: (() -> Unit)?,
    openProfile: ((Long, String) -> Unit)?,
) {
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pool.displayName.ifBlank { stringResource(R.string.artwork_pool_id, pool.id) },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (onTogglePoolBookmark != null) PoolBookmarkToggle(poolBookmarked, onTogglePoolBookmark)
            }
            ProfileLink(R.string.user_profile_creator, pool.creatorId, pool.creatorName, openProfile)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                pool.categoryKind.labelRes()?.let { label ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            stringResource(label),
                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        poolPostCountLabel(pool.postCount),
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            pool.updatedAt?.takeIf { it.isNotBlank() }?.let { updatedAt ->
                Text(
                    stringResource(R.string.pool_detail_updated, formatPoolUpdatedAt(updatedAt, locale)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onStartReading,
                    enabled = readingEnabled,
                    shape = appFullShape(),
                ) {
                    if (resolvingStart) {
                        ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp), color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (continuePage != null) {
                            stringResource(
                                R.string.pool_detail_continue_reading,
                                continuePage,
                                maxOf(1L, pool.postCount),
                            )
                        } else {
                            stringResource(R.string.pool_detail_start_reading)
                        },
                    )
                }
                val downloading = downloadAction.loading
                FilledTonalButton(
                    onClick = { downloadAction.download(pool.id, ArtworkPool(pool.name, pool.postIds)) },
                    enabled = downloadEnabled && !downloading,
                    shape = appFullShape(),
                ) {
                    if (downloading) {
                        ExpressiveLoadingIndicator(
                            modifier = Modifier.size(18.dp),
                            color = LocalContentColor.current,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        stringResource(
                            if (downloading) R.string.pool_detail_downloading_pool
                            else R.string.pool_detail_download_pool,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun PoolDescriptionCard(pool: PoolSummary, site: Site) {
    var expanded by rememberSaveable(pool.id, site.id) { mutableStateOf(true) }
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.description_title),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(if (expanded) R.string.tag_collapse else R.string.tag_expand),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                RichText(pool.description, site)
            }
        }
    }
}

@Composable
private fun PoolDetailLoading(label: String) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator()
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PoolStartRecoveryCard(
    message: String,
    retryEnabled: Boolean,
    onRetry: () -> Unit,
    alternativeLabel: String? = null,
    onOpenAlternative: (() -> Unit)? = null,
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                message,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onRetry, enabled = retryEnabled, shape = appFullShape()) {
                    Text(stringResource(R.string.retry))
                }
                if (alternativeLabel != null && onOpenAlternative != null) {
                    OutlinedButton(onClick = onOpenAlternative, shape = appFullShape()) {
                        Text(alternativeLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun PoolDetailError(errorRes: Int, onRetry: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(errorRes),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onRetry, shape = appFullShape()) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun PoolDetailEmptyState(message: String, showLoadMore: Boolean, onLoadMore: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (showLoadMore) {
            OutlinedButton(onClick = onLoadMore, shape = appFullShape()) {
                Text(stringResource(R.string.pool_detail_load_more))
            }
        }
    }
}

internal fun resolvePoolResumeTarget(
    pool: PoolSummary,
    state: net.exyz.app.state.PoolDetailUiState,
    progress: ReadingProgress?,
    localPositions: Map<Long, Int> = emptyMap(),
): Long? {
    if (state.visiblePosts.isEmpty()) return null
    if (progress == null || progress.completed) return state.visiblePosts.first().id
    val site = state.site ?: progress.site
    val snapshot = if (!pool.orderKnown && localPositions.isNotEmpty()) {
        PoolOrderSnapshot(site, pool.id, state.orderVersion, state.loadedPosts.map(Post::id), declaredCount = pool.postCount)
    } else {
        PoolOrderSnapshot.from(pool, site, state.orderVersion)
    }
    val visibleIds = state.visiblePosts.mapTo(HashSet()) { it.id }
    val loadedById = state.loadedPosts.associateBy { it.id }
    val evidence = HashMap<Long, PoolPageEvidence>(snapshot.orderedIds.size)
    for (id in snapshot.orderedIds) {
        val online = when {
            id in visibleIds -> PoolOnlineEvidence.Available(loadedById.getValue(id))
            id in loadedById -> PoolOnlineEvidence.Deleted
            state.endReached -> PoolOnlineEvidence.ConfirmedAbsent
            id in state.omittedIds -> PoolOnlineEvidence.Omitted
            id in state.failedIds -> PoolOnlineEvidence.TransientError()
            else -> PoolOnlineEvidence.NotLoaded
        }
        evidence[id] = PoolPageEvidence(online = online)
    }
    val policy = PoolReadingPolicy(safe = false, rules = Blacklist(""))
    val decision = evaluatePoolReading(snapshot, evidence, policy, progress, localPositions)
    return decision.preferredTarget?.postId
}

internal fun formatPoolUpdatedAt(value: String, locale: Locale): String = try {
    val instant = try {
        OffsetDateTime.parse(value).toInstant()
    } catch (ignored: DateTimeException) {
        Instant.parse(value)
    }
    val formatter = if (locale.language == "zh") {
        DateTimeFormatter.ofPattern("yyyy年M月d日", locale)
    } else {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    }
    formatter.withZone(ZoneId.systemDefault()).format(instant)
} catch (ignored: DateTimeException) {
    value
}
