package net.exyz.app.ui.gallery

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.model.CardActions
import net.exyz.app.model.Post
import net.exyz.app.ui.components.ContainedExpressiveLoadingIndicator
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.ExyzMotion

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostGrid(
    posts: List<Post>,
    saved: Set<Long>,
    state: LazyStaggeredGridState,
    loading: Boolean,
    page: Int,
    ranked: Boolean,
    hasMore: Boolean,
    @StringRes error: Int?,
    @StringRes empty: Int,
    more: () -> Unit,
    refresh: (() -> Unit)?,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    actions: CardActions,
    pendingFavorites: Set<Long>,
    showStats: Boolean,
    filtered: Boolean,
    favorite: (Post) -> Unit,
    toolbarBottomPadding: Dp = 24.dp,
) {
    val reveal = animateFloatAsState(if (loading) 0f else 1f,
        tween(180, easing = ExyzMotion.EmphasizedDecelerate), label = "gallery reveal")
    val content: @Composable ((() -> Unit)?) -> Unit = { retry ->
        if (posts.isEmpty()) {
            val modifier = Modifier.fillMaxSize()
            val surface = if (retry == null || loading) modifier else {
                modifier.scrollable(rememberScrollableState { 0f }, Orientation.Vertical)
            }
            Box(surface, contentAlignment = Alignment.Center) {
                when {
                    loading -> LoadingGrid()
                    error != null -> GridMessage(error, retry)
                    filtered && hasMore -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.filtered_page))
                        TextButton(more) { Text(stringResource(R.string.filtered_more)) }
                    }
                    else -> GridMessage(if (filtered) R.string.filtered_page else empty, null)
                }
            }
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Adaptive(152.dp),
                state = state,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value },
                contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp,
                    bottom = if (refresh == null) 12.dp else 112.dp),
                verticalItemSpacing = 12.dp,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(posts, key = { _, post -> post.id }) { index, post ->
                    PostCard(
                        post = post,
                        saved = post.id in saved,
                        rank = if (ranked) index + 1 else null,
                        actions = actions,
                        favoritePending = post.id in pendingFavorites,
                        showStats = showStats,
                        open = { open(post) },
                        bookmark = { bookmark(post) },
                        favorite = { favorite(post) },
                    )
                }
                if (hasMore) item(span = StaggeredGridItemSpan.FullLine) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        if (error != null) GridMessage(error, more)
                        else {
                            LaunchedEffect(page) { more() }
                            ExpressiveLoadingIndicator(Modifier.size(24.dp))
                        }
                    }
                }
            }
        }
    }
    if (refresh == null) content(null) else {
        var refreshRequested by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val threshold = with(LocalDensity.current) { 320.dp.roundToPx() }
        val pastTop by remember(state, threshold) {
            derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > threshold }
        }
        LaunchedEffect(loading) { if (!loading) refreshRequested = false }
        fun requestRefresh() {
            if (loading || refreshRequested) return
            refreshRequested = true
            refresh()
        }
        val refreshLabel = stringResource(R.string.refresh)
        PullToRefreshBox(
            isRefreshing = loading && refreshRequested,
            onRefresh = ::requestRefresh,
            indicator = {},
            modifier = Modifier.fillMaxSize().semantics {
                if (!loading) customActions = listOf(CustomAccessibilityAction(refreshLabel) {
                    requestRefresh()
                    true
                })
            },
        ) {
            content(::requestRefresh)
            AnimatedVisibility(
                visible = pastTop && posts.isNotEmpty() && !loading,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = toolbarBottomPadding),
                enter = fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)) +
                    scaleIn(tween(220, easing = ExyzMotion.EmphasizedDecelerate), initialScale = 0.9f),
                exit = fadeOut(tween(140, easing = ExyzMotion.EmphasizedAccelerate)) +
                    scaleOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate), targetScale = 0.9f),
            ) {
                GridActionToolbar(
                    backToTop = { scope.launch { state.animateScrollToItem(0) } },
                    refresh = {
                        scope.launch {
                            state.scrollToItem(0)
                            requestRefresh()
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun GridActionToolbar(backToTop: () -> Unit, refresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = expanded,
        modifier = Modifier.graphicsLayer {
            scaleX = 0.85f
            scaleY = 0.85f
            transformOrigin = TransformOrigin(1f, 1f)
        },
        floatingActionButton = {
            FloatingToolbarDefaults.VibrantFloatingActionButton(
                onClick = { expanded = !expanded },
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.Close else Icons.Default.MoreVert,
                    contentDescription = stringResource(
                        if (expanded) R.string.collapse_actions else R.string.more_actions
                    ),
                )
            }
        },
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
    ) {
        ToolbarIconButton(
            label = stringResource(R.string.back_to_top),
            icon = Icons.Default.KeyboardArrowUp,
            onClick = {
                expanded = false
                backToTop()
            },
        )
        ToolbarIconButton(
            label = stringResource(R.string.refresh),
            icon = Icons.Default.Refresh,
            onClick = {
                expanded = false
                refresh()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolbarIconButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    val tooltipState = rememberTooltipState()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = tooltipState,
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label)
        }
    }
}

@Composable
private fun LoadingGrid() {
    val description = stringResource(R.string.loading_art)
    val pulse = rememberInfiniteTransition(label = "loading artwork").animateFloat(
        initialValue = 0.78f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(1800, easing = ExyzMotion.Emphasized), RepeatMode.Reverse),
        label = "loading opacity",
    )
    Box(Modifier.fillMaxSize()) {
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Adaptive(152.dp),
            modifier = Modifier.fillMaxSize().semantics { contentDescription = description },
            contentPadding = PaddingValues(12.dp),
            verticalItemSpacing = 12.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            userScrollEnabled = false,
        ) {
            items(24) { index ->
                val ratio = when (index % 3) { 0 -> .85f; 1 -> 1.22f; else -> .72f }
                Spacer(Modifier.fillMaxWidth().aspectRatio(ratio).graphicsLayer { alpha = pulse.value }
                    .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium))
            }
        }
        ContainedExpressiveLoadingIndicator(Modifier.align(Alignment.Center).size(56.dp))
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
