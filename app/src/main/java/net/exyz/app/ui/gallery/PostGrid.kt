package net.exyz.app.ui.gallery

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import net.exyz.app.R
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.components.ContainedExpressiveLoadingIndicator
import net.exyz.app.ui.components.AppendFooter
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.components.rememberDelayedLoading
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape

internal class PostGridScrollStates(
    val masonry: LazyStaggeredGridState,
    val grid: LazyGridState,
    val list: LazyListState,
) {
    fun position(mode: GalleryLayoutMode): Pair<Int, Int> = when (mode) {
        GalleryLayoutMode.MASONRY -> masonry.firstVisibleItemIndex to masonry.firstVisibleItemScrollOffset
        GalleryLayoutMode.GRID -> grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
        GalleryLayoutMode.LIST -> list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
    }

    suspend fun animateScrollToTop(mode: GalleryLayoutMode) {
        when (mode) {
            GalleryLayoutMode.MASONRY -> masonry.animateScrollToItem(0)
            GalleryLayoutMode.GRID -> grid.animateScrollToItem(0)
            GalleryLayoutMode.LIST -> list.animateScrollToItem(0)
        }
    }

    fun restorePosition(mode: GalleryLayoutMode, index: Int, offset: Int) {
        when (mode) {
            GalleryLayoutMode.MASONRY -> masonry.requestScrollToItem(index, offset)
            GalleryLayoutMode.GRID -> grid.requestScrollToItem(index, offset)
            GalleryLayoutMode.LIST -> list.requestScrollToItem(index, offset)
        }
    }

    fun reset() {
        masonry.requestScrollToItem(0)
        grid.requestScrollToItem(0)
        list.requestScrollToItem(0)
    }
}

@Composable
internal fun rememberPostGridScrollStates(): PostGridScrollStates {
    val masonry = rememberLazyStaggeredGridState()
    val grid = rememberLazyGridState()
    val list = rememberLazyListState()
    return remember(masonry, grid, list) { PostGridScrollStates(masonry, grid, list) }
}

// A visible card may overlap the lazy layout's reserved bottom padding. Returning keyboard
// focus to it must not move the restored viewport to clear that padding.
@OptIn(ExperimentalFoundationApi::class)
private object KeepGalleryAnchor : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PostGrid(
    posts: List<Post>,
    saved: Set<Long>,
    states: PostGridScrollStates,
    display: GalleryDisplaySettings,
    loading: Boolean,
    page: Int,
    ranked: Boolean,
    discoverySort: SortMode? = null,
    rankingPeriod: RankingPeriod? = null,
    hasMore: Boolean,
    @StringRes error: Int?,
    refreshError: Boolean = false,
    @StringRes empty: Int,
    more: () -> Unit,
    previousPage: (() -> Unit)?,
    goToPage: ((Int) -> Unit)? = null,
    pageChanging: Boolean,
    refresh: (() -> Unit)?,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    pendingFavorites: Set<Long>,
    showStats: Boolean,
    filtered: Boolean,
    favorite: (Post) -> Unit,
    toolbarBottomPadding: Dp = 24.dp,
    reserveBottomBar: Boolean = false,
    bottomBarHeight: Dp = 0.dp,
    newPostIds: Set<Long> = emptySet(),
    chooseBookmarkFolder: ((Post) -> Unit)? = null,
    moveBookmark: ((Post) -> Unit)? = null,
    selectedPostIds: Set<Long>? = null,
    onRemoveHistory: ((Post) -> Unit)? = null,
    deferLoadMore: Boolean = false,
    focus: GalleryChrome? = null,
) {
    val showGallery = !loading || posts.isNotEmpty()
    val reveal = remember { Animatable(if (showGallery) 1f else 0f) }
    val order = remember(discoverySort, rankingPeriod) { discoverySort?.let { it to rankingPeriod } }
    var revealedOrder by remember { mutableStateOf(order) }
    val orderChanged = order != revealedOrder
    LaunchedEffect(order, showGallery) {
        if (orderChanged) {
            reveal.snapTo(0f)
            revealedOrder = order
        }
        val target = if (showGallery) 1f else 0f
        if (reveal.value != target) {
            reveal.animateTo(target, tween(140, easing = ExyzMotion.EmphasizedDecelerate))
        }
    }
    val revealFinished by remember { derivedStateOf { !reveal.isRunning && reveal.value == 1f } }
    val postActionsEnabled = order == null || (!orderChanged && revealFinished)
    val pending = focus?.keyboardPost
    val restoreTarget = if (focus != null && pending != null) {
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val visible by remember(states, display.layoutMode, pending) {
            derivedStateOf {
                when (display.layoutMode) {
                    GalleryLayoutMode.MASONRY -> states.masonry.layoutInfo.visibleItemsInfo.any { it.key == pending }
                    GalleryLayoutMode.GRID -> states.grid.layoutInfo.visibleItemsInfo.any { it.key == pending }
                    GalleryLayoutMode.LIST -> states.list.layoutInfo.visibleItemsInfo.any { it.key == pending }
                }
            }
        }
        val ready = lifecycle == Lifecycle.State.RESUMED && !loading && postActionsEnabled
        LaunchedEffect(pending, ready, visible) {
            if (ready && !visible) {
                // A restored Search can still be placing its saved anchor on the first frame.
                withFrameNanos { }
                if (!visible && focus.keyboardPost == pending) focus.rememberKeyboardPost(null)
            }
        }
        pending.takeIf { ready && visible }
    } else null
    val galleryModifier = Modifier.fillMaxSize().graphicsLayer {
        alpha = if (orderChanged) 0f else reveal.value
    }
    val showLoading = rememberDelayedLoading(loading || (pageChanging && posts.isEmpty()))
    var refreshRequested by remember { mutableStateOf(false) }
    val rankOffset = if (ranked && previousPage != null && display.paginated) {
        (page - 1).coerceAtLeast(0) * display.pageSize
    } else 0
    val showScore = showStats && display.showScore
    val card: @Composable (Int, DpSize?) -> Unit = { index, previewSize ->
        val post = posts[index]
        PostCard(
            post = post,
            focus = focus,
            restoreFocus = post.id == restoreTarget,
            saved = post.id in saved,
            rank = if (ranked) rankOffset + index + 1 else null,
            display = display,
            previewSize = previewSize,
            favoritePending = post.id in pendingFavorites,
            showStats = showScore,
            enabled = postActionsEnabled,
            open = { open(post) },
            bookmark = { bookmark(post) },
            favorite = { favorite(post) },
            isNew = post.id in newPostIds,
            chooseBookmarkFolder = chooseBookmarkFolder?.let { choose -> { choose(post) } },
            moveBookmark = moveBookmark?.let { move -> { move(post) } },
            selection = selectedPostIds?.contains(post.id),
            onRemoveHistory = onRemoveHistory?.let { remove -> { remove(post) } },
        )
    }
    val padding = galleryContentPadding(reserveBottomBar, bottomBarHeight)
    // Retained rows belong to the previous query until the refresh succeeds.
    val infiniteMore = previousPage == null && hasMore && !loading && !refreshError
    val waitForScroll = filtered || deferLoadMore
    val scrolling: ScrollableState = when (display.layoutMode) {
        GalleryLayoutMode.MASONRY -> states.masonry
        GalleryLayoutMode.GRID -> states.grid
        GalleryLayoutMode.LIST -> states.list
    }
    val append: @Composable () -> Unit = {
        LoadMoreFooter(page, pageChanging, error, more, waitForScroll, scrolling.isScrollInProgress,
            reserveActions = refresh != null)
    }
    val bottomPageVisible by remember(states, display.layoutMode) {
        derivedStateOf {
            when (display.layoutMode) {
                GalleryLayoutMode.MASONRY ->
                    states.masonry.layoutInfo.visibleItemsInfo.any { it.key == "page_controls_bottom" }
                GalleryLayoutMode.GRID ->
                    states.grid.layoutInfo.visibleItemsInfo.any { it.key == "page_controls_bottom" }
                GalleryLayoutMode.LIST ->
                    states.list.layoutInfo.visibleItemsInfo.any { it.key == "page_controls_bottom" }
            }
        }
    }
    val galleryContent: @Composable ((() -> Unit)?) -> Unit = { retry ->
        Column(Modifier.fillMaxSize()) {
            if (previousPage != null && page > 0 && !bottomPageVisible) {
                PageControlsSection(
                    page = page,
                    hasMore = hasMore,
                    changing = pageChanging,
                    previous = previousPage,
                    next = more,
                    goToPage = goToPage,
                    error = error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (posts.isEmpty()) {
                val modifier = Modifier.fillMaxWidth().weight(1f)
                val surface = if (retry == null || loading) modifier else {
                    modifier.scrollable(rememberScrollableState { 0f }, Orientation.Vertical)
                }
                Box(surface, contentAlignment = Alignment.Center) {
                    when {
                        loading || pageChanging -> LoadingGallery(display, showLoading)
                        error != null && (previousPage == null || page == 0) ->
                            GridMessage(error, if (page > 0 && infiniteMore) more else retry)
                        filtered && infiniteMore -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.filtered_page))
                            TextButton(more) { Text(stringResource(R.string.filtered_more)) }
                        }
                        else -> GridMessage(if (filtered) R.string.filtered_page else empty, null)
                    }
                }
            } else {
                if (error != null && previousPage == null && !infiniteMore) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        if (retry != null) {
                            TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
                        }
                    }
                }
                AnimatedContent(
                    targetState = display.layoutMode,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    transitionSpec = {
                        (fadeIn(tween(220, easing = ExyzMotion.EmphasizedDecelerate)) +
                            scaleIn(tween(220, easing = ExyzMotion.EmphasizedDecelerate), initialScale = 0.97f))
                            .togetherWith(fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate)) +
                                scaleOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate), targetScale = 0.97f))
                    },
                    label = "gallery layout transition",
                ) { mode ->
                    when (mode) {
                    GalleryLayoutMode.MASONRY -> BoxWithConstraints(galleryModifier) {
                      LazyVerticalStaggeredGrid(
                        columns = staggeredCells(display, maxWidth),
                        state = states.masonry,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = padding,
                        verticalItemSpacing = 12.dp,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(posts, key = { _, post -> post.id }) { index, _ -> card(index, null) }
                        if (infiniteMore) item(key = "load_more", span = StaggeredGridItemSpan.FullLine) { append() }
                        if (previousPage != null && page > 0) item(
                            key = "page_controls_bottom",
                            span = StaggeredGridItemSpan.FullLine,
                        ) {
                            PageControlsSection(
                                page = page,
                                hasMore = hasMore,
                                changing = pageChanging,
                                previous = previousPage,
                                next = more,
                                goToPage = goToPage,
                                error = error,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    }
                    GalleryLayoutMode.GRID -> AlignedGrid(
                        display = display,
                        state = states.grid,
                        modifier = galleryModifier,
                        padding = padding,
                    ) { previewSize ->
                        itemsIndexed(posts, key = { _, post -> post.id }) { index, _ -> card(index, previewSize) }
                        if (infiniteMore) item(key = "load_more", span = { GridItemSpan(maxLineSpan) }) { append() }
                        if (previousPage != null && page > 0) item(
                            key = "page_controls_bottom",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PageControlsSection(
                                page = page,
                                hasMore = hasMore,
                                changing = pageChanging,
                                previous = previousPage,
                                next = more,
                                goToPage = goToPage,
                                error = error,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    GalleryLayoutMode.LIST -> LazyColumn(
                        state = states.list,
                        modifier = galleryModifier,
                        contentPadding = padding,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        itemsIndexed(posts, key = { _, post -> post.id }) { index, post ->
                            PostListRow(
                                focus = focus,
                                restoreFocus = post.id == restoreTarget,
                                rank = if (ranked) rankOffset + index + 1 else null,
                                post = post,
                                saved = post.id in saved,
                                display = display,
                                favoritePending = post.id in pendingFavorites,
                                showStats = showScore,
                                enabled = postActionsEnabled,
                                open = { open(post) },
                                bookmark = { bookmark(post) },
                                favorite = { favorite(post) },
                                isNew = post.id in newPostIds,
                                chooseBookmarkFolder = chooseBookmarkFolder?.let { choose -> { choose(post) } },
                                moveBookmark = moveBookmark?.let { move -> { move(post) } },
                                selection = selectedPostIds?.contains(post.id),
                                onRemoveHistory = onRemoveHistory?.let { remove -> { remove(post) } },
                            )
                        }
                        if (infiniteMore) item(key = "load_more") { append() }
                        if (previousPage != null && page > 0) {
                            item(key = "page_controls_bottom") {
                                PageControlsSection(
                                    page = page,
                                    hasMore = hasMore,
                                    changing = pageChanging,
                                    previous = previousPage,
                                    next = more,
                                    goToPage = goToPage,
                                    error = error,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    }
                }
            }
        }
    }

    val content: @Composable ((() -> Unit)?) -> Unit = { retry ->
        val scrollSpec = if (restoreTarget != null) KeepGalleryAnchor else LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) { galleryContent(retry) }
    }
    if (refresh == null) content(null) else {
        val scope = rememberCoroutineScope()
        val threshold = with(LocalDensity.current) { 320.dp.roundToPx() }
        val pastTop by remember(states, display.layoutMode, threshold) {
            derivedStateOf {
                val (index, offset) = states.position(display.layoutMode)
                index > 0 || offset > threshold
            }
        }
        LaunchedEffect(loading, refreshRequested) { if (!loading) refreshRequested = false }
        fun requestRefresh() {
            if (loading || refreshRequested) return
            refreshRequested = true
            refresh()
        }
        val refreshLabel = stringResource(R.string.refresh)
        val pullState = rememberPullToRefreshState()
        val isRefreshing = loading && posts.isNotEmpty()
        val description = stringResource(R.string.loading_art)
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = ::requestRefresh,
            state = pullState,
            modifier = Modifier.fillMaxSize().semantics {
                if (!loading) customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                    requestRefresh()
                    true
                })
            },
            indicator = {
                if (isRefreshing && showLoading) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).semantics {
                        contentDescription = description
                        liveRegion = LiveRegionMode.Polite
                    }) {
                        ContainedExpressiveLoadingIndicator(Modifier.clearAndSetSemantics {})
                    }
                } else if (!loading) {
                    Box(Modifier.align(Alignment.TopCenter).clearAndSetSemantics {}.graphicsLayer {
                        val scale = LinearOutSlowInEasing.transform(pullState.distanceFraction).coerceIn(0f, 1f)
                        scaleX = scale
                        scaleY = scale
                        alpha = scale
                    }) {
                        PullToRefreshDefaults.LoadingIndicator(state = pullState, isRefreshing = false)
                    }
                }
            },
        ) {
            content(::requestRefresh)
            AnimatedVisibility(
                visible = pastTop && posts.isNotEmpty() && !loading,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = toolbarBottomPadding),
                enter = fadeIn(tween(160, easing = ExyzMotion.EmphasizedDecelerate)) +
                    scaleIn(tween(160, easing = ExyzMotion.EmphasizedDecelerate), initialScale = 0.9f),
                exit = fadeOut(tween(120, easing = ExyzMotion.EmphasizedAccelerate)) +
                    scaleOut(tween(120, easing = ExyzMotion.EmphasizedAccelerate), targetScale = 0.9f),
            ) {
                GridActionToolbar(
                    backToTop = { scope.launch { states.animateScrollToTop(display.layoutMode) } },
                    refresh = ::requestRefresh,
                )
            }
        }
    }
}

internal fun galleryColumnCount(display: GalleryDisplaySettings, width: Dp): Int {
    val available = (width - 24.dp).coerceAtLeast(0.dp)
    val minimumCellWidth = 68.dp // A 48 dp action, two 8 dp insets and the Pool selection border.
    val maxColumns = ((available + 8.dp) / (minimumCellWidth + 8.dp)).toInt().coerceAtLeast(1)
    return if (display.columns == GalleryDisplaySettings.AUTO_COLUMNS)
        ((available + 8.dp) / 160.dp).toInt().coerceAtLeast(1)
    else display.columns.coerceIn(1, maxColumns)
}

private fun staggeredCells(display: GalleryDisplaySettings, width: Dp): StaggeredGridCells =
    StaggeredGridCells.Fixed(galleryColumnCount(display, width))

@Composable
private fun AlignedGrid(
    display: GalleryDisplaySettings,
    state: LazyGridState,
    modifier: Modifier,
    padding: PaddingValues,
    userScrollEnabled: Boolean = true,
    content: LazyGridScope.(DpSize) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val (columns, previewSize) = with(density) {
            val width = (constraints.maxWidth - 2 * 12.dp.roundToPx()).coerceAtLeast(0)
            val spacing = 8.dp.roundToPx()
            val count = galleryColumnCount(display, maxWidth)
            val cellWidth = ((width - spacing * (count - 1)) / count).coerceAtLeast(1)
            count to DpSize(cellWidth.toDp(), (cellWidth * (display.imageHeightPercent / 100f)).toDp())
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            userScrollEnabled = userScrollEnabled,
        ) { content(previewSize) }
    }
}

private fun galleryContentPadding(reserveBottomBar: Boolean, bottomBarHeight: Dp) = PaddingValues(
    start = 12.dp,
    top = 12.dp,
    end = 12.dp,
    bottom = if (reserveBottomBar) bottomBarHeight + 12.dp else 12.dp,
)

@Composable
internal fun GalleryViewSelector(
    mode: GalleryLayoutMode,
    onSelect: (GalleryLayoutMode) -> Unit,
    modifier: Modifier = Modifier,
    alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    ToggleButtonGroup(
        options = listOf(
            GalleryLayoutMode.MASONRY to stringResource(R.string.gallery_view_masonry),
            GalleryLayoutMode.GRID to stringResource(R.string.gallery_view_grid),
            GalleryLayoutMode.LIST to stringResource(R.string.gallery_view_list),
        ),
        selected = mode,
        onSelect = onSelect,
        modifier = modifier,
        alignment = alignment,
    )
}

@Composable
private fun PageControlsSection(
    page: Int,
    hasMore: Boolean,
    changing: Boolean,
    previous: () -> Unit,
    next: () -> Unit,
    goToPage: ((Int) -> Unit)?,
    @StringRes error: Int?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        PageControls(
            page = page,
            hasMore = hasMore,
            changing = changing,
            previous = previous,
            next = next,
            goToPage = goToPage,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        )
        if (changing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != null) {
            Text(
                stringResource(error),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PageControls(
    page: Int,
    hasMore: Boolean,
    changing: Boolean,
    previous: () -> Unit,
    next: () -> Unit,
    goToPage: ((Int) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var showJump by remember { mutableStateOf(false) }
    var jumpInput by remember(page, showJump) { mutableStateOf(page.toString()) }
    if (showJump && goToPage != null) {
        val target = jumpInput.toIntOrNull()
        AlertDialog(
            onDismissRequest = { showJump = false },
            title = { Text(stringResource(R.string.gallery_jump_page)) },
            text = {
                OutlinedTextField(
                    value = jumpInput,
                    onValueChange = { value ->
                        if (value.length <= 6 && value.all { it.isDigit() }) jumpInput = value
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.gallery_page_input)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (target != null && target >= 1) {
                            showJump = false
                            goToPage(target)
                        }
                    },
                    enabled = target != null && target >= 1,
                ) { Text(stringResource(R.string.gallery_jump)) }
            },
            dismissButton = {
                TextButton({ showJump = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = previous,
            enabled = !changing && page > 1,
            shape = appFullShape(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.gallery_previous_page),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
        if (goToPage != null) {
            Button(
                onClick = { showJump = true },
                enabled = !changing,
                shape = appFullShape(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                Text(
                    stringResource(R.string.gallery_page_number, page),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        } else {
            Surface(
                shape = appFullShape(),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                Box(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.gallery_page_number, page),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }
        }
        FilledTonalButton(
            onClick = next,
            enabled = !changing && hasMore,
            shape = appFullShape(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.gallery_next_page),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LoadMoreFooter(
    page: Int,
    changing: Boolean,
    @StringRes error: Int?,
    more: () -> Unit,
    waitForScroll: Boolean,
    scrolling: Boolean,
    reserveActions: Boolean,
) {
    // Filtering and restoring a position can bring the footer into view without a scroll.
    val manual = remember(page, waitForScroll) { waitForScroll && !scrolling }
    LaunchedEffect(page, manual) {
        if (!manual && !changing && error == null) more()
    }
    if (manual && !changing && error == null) {
        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            TextButton(more) { Text(stringResource(R.string.filtered_more)) }
        }
    } else {
        // Leave the end lane clear for the floating action button, including while scrolling.
        key(page) {
            AppendFooter(error, more, Modifier.padding(end = if (reserveActions) 64.dp else 0.dp))
        }
    }
}

@Composable
private fun LoadingGallery(display: GalleryDisplaySettings, showIndicator: Boolean) {
    val pulse = rememberInfiniteTransition(label = "loading artwork").animateFloat(
        initialValue = 0.78f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(1800, easing = ExyzMotion.Emphasized), RepeatMode.Reverse),
        label = "loading opacity",
    )
    val uniformRatio = 100f / display.imageHeightPercent
    val description = stringResource(R.string.loading_art)
    Box(Modifier.fillMaxSize().clearAndSetSemantics {
        if (showIndicator) {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        }
    }) {
        when (display.layoutMode) {
            GalleryLayoutMode.MASONRY -> BoxWithConstraints(Modifier.fillMaxSize()) {
              LazyVerticalStaggeredGrid(
                columns = staggeredCells(display, maxWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalItemSpacing = 12.dp,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                userScrollEnabled = false,
            ) {
                items(24) { index ->
                    val ratio = if (display.uniformImageHeight) uniformRatio else when (index % 3) {
                        0 -> .85f
                        1 -> 1.22f
                        else -> .72f
                    }
                    LoadingTile(Modifier.fillMaxWidth().aspectRatio(ratio), pulse)
                }
            }
            }
            GalleryLayoutMode.GRID -> AlignedGrid(
                display = display,
                state = rememberLazyGridState(),
                modifier = Modifier.fillMaxSize(),
                padding = PaddingValues(12.dp),
                userScrollEnabled = false,
            ) { size ->
                items(24) { LoadingTile(Modifier.fillMaxWidth().height(size.height), pulse) }
            }
            GalleryLayoutMode.LIST -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                userScrollEnabled = false,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(8) {
                    Row(Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LoadingTile(Modifier.size(112.dp), pulse)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LoadingTile(Modifier.fillMaxWidth().height(18.dp), pulse)
                            LoadingTile(Modifier.fillMaxWidth(.72f).height(14.dp), pulse)
                        }
                    }
                }
            }
        }
        if (showIndicator) ContainedExpressiveLoadingIndicator(Modifier.align(Alignment.Center).size(56.dp))
    }
}

@Composable
private fun LoadingTile(modifier: Modifier, pulse: State<Float>) {
    Spacer(
        modifier.graphicsLayer { alpha = pulse.value }
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun GridActionToolbar(backToTop: () -> Unit, refresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    FloatingActionButtonMenu(
        expanded = expanded,
        modifier = Modifier.graphicsLayer {
            scaleX = 0.8f
            scaleY = 0.8f
            transformOrigin = TransformOrigin(1f, 1f)
        },
        button = {
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = { expanded = it },
            ) {
                Icon(
                    imageVector = if (checkedProgress > 0.5f) Icons.Default.Close else Icons.Default.MoreVert,
                    contentDescription = stringResource(
                        if (expanded) R.string.collapse_actions else R.string.more_actions
                    ),
                )
            }
        },
    ) {
        FloatingActionButtonMenuItem(
            onClick = {
                expanded = false
                backToTop()
            },
            icon = { Icon(Icons.Default.KeyboardArrowUp, null) },
            text = { Text(stringResource(R.string.back_to_top)) },
        )
        FloatingActionButtonMenuItem(
            onClick = {
                expanded = false
                refresh()
            },
            icon = { Icon(Icons.Default.Refresh, null) },
            text = { Text(stringResource(R.string.refresh)) },
        )
    }
}

@Composable
private fun GridMessage(@StringRes message: Int, retry: (() -> Unit)?) {
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(message),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (retry != null) TextButton(retry) { Text(stringResource(R.string.retry)) }
    }
}
