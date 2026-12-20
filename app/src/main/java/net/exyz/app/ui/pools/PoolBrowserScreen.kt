package net.exyz.app.ui.pools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.model.PoolSummary
import net.exyz.app.state.PoolBrowserController
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun PoolBrowserScreen(
    controller: PoolBrowserController,
    onOpenPool: (PoolSummary) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val nearEnd by remember(listState, state.pools.size) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            state.pools.isNotEmpty() && last >= state.pools.lastIndex - 2
        }
    }
    LaunchedEffect(nearEnd, state.loadingMore, state.endReached, state.error) {
        if (nearEnd && !state.loadingMore && !state.endReached && state.error == null) controller.loadMore()
    }
    LaunchedEffect(Unit) { controller.load() }
    PullToRefreshBox(
        isRefreshing = state.loading && state.pools.isNotEmpty(),
        onRefresh = controller::refresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
    ) {
        when {
            state.loading && state.pools.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.error != null && state.pools.isEmpty() -> PoolMessage(state.error!!, controller::retry)
            state.pools.isEmpty() -> PoolMessage(stringResource(R.string.pools_empty), null)
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.pools, key = { it.id }) { pool -> PoolCard(pool, onOpenPool) }
                if (state.loadingMore) item(key = "loading") { LoadingFooter() }
                if (state.error != null) item(key = "error") { PoolMessage(state.error!!, controller::retry) }
                if (state.endReached) item(key = "end") { Text(stringResource(R.string.pools_end), Modifier.fillMaxWidth().padding(16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
    }
}

@Composable
private fun PoolCard(pool: PoolSummary, onOpenPool: (PoolSummary) -> Unit) {
    Card(onClick = { onOpenPool(pool) }, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().height(120.dp).background(MaterialTheme.colorScheme.surfaceVariant, appFullShape()), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.pools_cover_placeholder), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(pool.displayName, style = MaterialTheme.typography.titleMedium)
            Text(
                if (pool.category.equals("series", true)) stringResource(R.string.pools_series)
                else stringResource(R.string.pools_collection),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelMedium,
            )
            Text(stringResource(R.string.pools_post_count, pool.postCount), style = MaterialTheme.typography.bodyMedium)
            if (pool.description.isNotBlank()) {
                Text(pool.description.replace("\n", " "), maxLines = 2, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PoolMessage(message: String, retry: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        if (retry != null) Button(onClick = retry, shape = appFullShape(), modifier = Modifier.padding(top = 12.dp)) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
private fun LoadingFooter() {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}
