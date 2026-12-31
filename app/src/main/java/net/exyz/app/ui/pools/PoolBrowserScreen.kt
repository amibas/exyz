package net.exyz.app.ui.pools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolKind
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSortOrder
import net.exyz.app.model.PoolSummary
import net.exyz.app.state.PoolBrowserController
import net.exyz.app.ui.components.AppendFooter
import net.exyz.app.ui.gallery.BookmarkIcon
import net.exyz.app.ui.gallery.IconActionToggle
import net.exyz.app.ui.gallery.SavedStarColor
import net.exyz.app.ui.components.PageLoading
import net.exyz.app.ui.media.rememberMediaRequest
import net.exyz.app.ui.theme.appFullShape

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PoolBrowserScreen(
    controller: PoolBrowserController,
    policy: PoolReadingPolicy = remember { PoolReadingPolicy(false, Blacklist("")) },
    bookmarkedIds: Set<Long> = emptySet(),
    onToggleBookmark: ((PoolSummary, String?, String) -> Unit)? = null,
    onOpenPool: (PoolSummary) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val filterKey = remember(policy) { policy.coverFilterKey() }
    val covers = if (state.coverFilterKey == filterKey) state.covers else emptyMap()
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val nearEnd by remember(listState, state.pools.size) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            state.pools.isNotEmpty() && last >= state.pools.lastIndex - 2
        }
    }
    LaunchedEffect(controller, policy) { controller.setCoverFilter(policy) }
    LaunchedEffect(Unit) { controller.load() }
    LaunchedEffect(nearEnd, state.loadingMore, state.endReached, state.error) {
        if (nearEnd && !state.loadingMore && !state.endReached && state.error == null) controller.loadMore()
    }
    Column(Modifier.fillMaxSize()) {
        PoolBrowserControls(state.query, controller)
        PullToRefreshBox(
            isRefreshing = state.loading && state.pools.isNotEmpty(),
            onRefresh = { if (!controller.state.value.loading) controller.refresh() },
            indicator = {
                if (state.loading && state.pools.isNotEmpty()) {
                    PageLoading(R.string.pools_loading, Modifier.align(Alignment.TopCenter).padding(top = 12.dp), refreshing = true)
                } else if (!state.loading) {
                    Box(Modifier.align(Alignment.TopCenter).clearAndSetSemantics {}) {
                        PullToRefreshDefaults.LoadingIndicator(state = pullState, isRefreshing = false)
                    }
                }
            },
            state = pullState,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            when {
                state.page == 0 && state.error == null -> PageLoading(R.string.pools_loading, Modifier.fillMaxSize())
                state.error != null && state.pools.isEmpty() -> PoolMessage(state.error!!, controller::retry)
                state.pools.isEmpty() -> PoolMessage(R.string.pools_empty, null)
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.pools, key = { it.id }) { pool ->
                        val cover = covers[pool.id]
                        PoolCard(
                            pool = pool,
                            coverUrl = cover,
                            onOpenPool = { onOpenPool(pool) },
                            titleAction = onToggleBookmark?.let { toggle ->
                                { PoolBookmarkToggle(pool.id in bookmarkedIds) { toggle(pool, cover, filterKey) } }
                            },
                        )
                    }
                    if (state.loadingMore || state.appendFailed) {
                        item(key = "append_${state.page}") { AppendFooter(state.error, controller::retry) }
                    } else if (state.error != null) {
                        item(key = "error") { PoolMessage(state.error!!, controller::retry) }
                    }
                    if (state.endReached) item(key = "end") { Text(stringResource(R.string.pools_end), Modifier.fillMaxWidth().padding(16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun PoolBrowserControls(query: PoolBrowserQuery, controller: PoolBrowserController) {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query.searchText,
            onValueChange = controller::setSearchText,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("pool_search_field"),
            singleLine = true,
            shape = appFullShape(),
            leadingIcon = {
                IconButton(onClick = {
                    focus.clearFocus()
                    controller.submitSearch()
                }) {
                    Icon(Icons.Default.Search, stringResource(R.string.pools_search_submit))
                }
            },
            placeholder = { Text(stringResource(R.string.pools_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = if (query.searchText.isNotEmpty()) ({
                IconButton(onClick = controller::clearSearch) {
                    Icon(Icons.Default.Close, stringResource(R.string.pools_search_clear))
                }
            }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                controller.submitSearch()
            }),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchTargetChip(
                label = stringResource(R.string.pools_search_name),
                selected = query.searchTarget == PoolSearchTarget.NAME,
                tag = "pool_search_name",
                onClick = { controller.setSearchTarget(PoolSearchTarget.NAME) },
            )
            SearchTargetChip(
                label = stringResource(R.string.pools_search_description),
                selected = query.searchTarget == PoolSearchTarget.DESCRIPTION,
                tag = "pool_search_description",
                onClick = { controller.setSearchTarget(PoolSearchTarget.DESCRIPTION) },
            )
            PoolSortSelector(query.sortOrder, controller::setSortOrder)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PoolCategoryFilter.entries.forEach { category ->
                FilterChip(
                    selected = query.category == category,
                    onClick = { controller.setCategory(category) },
                    label = { Text(categoryLabel(category)) },
                    modifier = Modifier.testTag("pool_category_${category.name}"),
                )
            }
        }
    }
}

@Composable
private fun SearchTargetChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun PoolSortSelector(order: PoolSortOrder, onSelect: (PoolSortOrder) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { expanded = true },
            label = {
                Text(
                    stringResource(R.string.pools_sort_label, sortLabel(order)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) },
            modifier = Modifier.testTag("pool_sort_selector"),
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PoolSortOrder.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(sortLabel(option)) },
                    modifier = Modifier.testTag("pool_sort_${option.name}").semantics { selected = order == option },
                    trailingIcon = if (order == option) ({ Icon(Icons.Default.Check, null) }) else null,
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun categoryLabel(category: PoolCategoryFilter): String = stringResource(
    when (category) {
        PoolCategoryFilter.ALL -> R.string.pools_category_all
        PoolCategoryFilter.SERIES -> R.string.pools_series
        PoolCategoryFilter.COLLECTION -> R.string.pools_collection
    },
)

@Composable
private fun sortLabel(order: PoolSortOrder): String = stringResource(
    when (order) {
        PoolSortOrder.UPDATED_AT -> R.string.pools_sort_updated
        PoolSortOrder.POST_COUNT -> R.string.pools_sort_post_count
        PoolSortOrder.CREATED_AT -> R.string.pools_sort_created
        PoolSortOrder.NAME -> R.string.pools_sort_name
    },
)

internal fun PoolKind.labelRes(): Int? = when (this) {
    PoolKind.SERIES -> R.string.pools_series
    PoolKind.COLLECTION -> R.string.pools_collection
    PoolKind.OTHER -> null
}

@Composable
internal fun PoolCard(
    pool: PoolSummary,
    coverUrl: String?,
    onOpenPool: () -> Unit,
    titleAction: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val title = pool.displayName.ifBlank { stringResource(R.string.artwork_pool_id, pool.id) }
    Card(onClick = onOpenPool, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.fillMaxWidth().height(120.dp).clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val request = coverUrl?.let { rememberMediaRequest(it) }
                var coverLoaded by remember(request) { mutableStateOf(false) }
                if (!coverLoaded) {
                    Text(stringResource(R.string.pools_cover_placeholder), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (request != null) {
                    AsyncImage(
                        model = request,
                        contentDescription = stringResource(R.string.pools_cover_description, title),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { coverLoaded = true },
                        onError = { coverLoaded = false },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                titleAction?.invoke()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                pool.categoryKind.labelRes()?.let { label ->
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                        Text(
                            stringResource(label),
                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                Text(poolPostCountLabel(pool.postCount), style = MaterialTheme.typography.bodyMedium)
            }
            if (pool.description.isNotBlank()) {
                Text(pool.description.replace('\n', ' '), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            footer?.invoke()
        }
    }
}

@Composable
internal fun poolPostCountLabel(count: Long): String {
    val quantity = count.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    return pluralStringResource(R.plurals.pools_post_count, quantity, count)
}

@Composable
internal fun PoolBookmarkToggle(bookmarked: Boolean, onToggle: () -> Unit) {
    IconActionToggle(
        checked = bookmarked,
        onCheckedChange = onToggle,
        activeColor = SavedStarColor,
    ) { checked, tint, modifier ->
        BookmarkIcon(
            saved = checked,
            modifier = modifier,
            tint = tint,
            description = stringResource(if (checked) R.string.pool_bookmarks_remove else R.string.pool_bookmarks_save),
        )
    }
}

@Composable
private fun PoolMessage(messageRes: Int, retry: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(stringResource(messageRes), style = MaterialTheme.typography.bodyLarge)
        if (retry != null) Button(onClick = retry, shape = appFullShape(), modifier = Modifier.padding(top = 12.dp)) {
            Text(stringResource(R.string.retry))
        }
    }
}
