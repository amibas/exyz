package net.exyz.app.ui.gallery

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.CardActions
import net.exyz.app.model.Post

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
    retry: () -> Unit,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    actions: CardActions,
    pendingFavorites: Set<Long>,
    showStats: Boolean,
    filtered: Boolean,
    favorite: (Post) -> Unit,
) {
    val reveal = animateFloatAsState(if (loading) 0f else 1f, tween(160), label = "gallery reveal")
    if (posts.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
        return
    }
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Adaptive(152.dp),
        state = state,
        modifier = Modifier.graphicsLayer { alpha = reveal.value },
        contentPadding = PaddingValues(12.dp),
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
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun LoadingGrid() {
    val description = stringResource(R.string.loading_art)
    val pulse = rememberInfiniteTransition(label = "loading artwork").animateFloat(
        initialValue = 0.78f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(2000), RepeatMode.Reverse), label = "loading opacity",
    )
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
