package net.exyz.app.ui.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.DownloadState
import net.exyz.app.model.Site
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.DownloadGrouping
import net.exyz.app.state.DownloadMedia
import net.exyz.app.state.FavoriteFilter
import net.exyz.app.state.metatagValues
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun DownloadSearch(filter: DownloadFilter, update: (DownloadFilter) -> Unit) {
    LibrarySearch(
        filter.query, stringResource(R.string.search_downloads), filter.active,
        onQuery = { update(filter.copy(query = it)) }, reset = { update(DownloadFilter()) },
    ) {
        Choice(stringResource(R.string.download_status), filter.state, listOf(null) + DownloadState.entries,
            label = { stringResource(when (it) {
                null -> R.string.advanced_any
                DownloadState.QUEUED -> R.string.download_queued
                DownloadState.DOWNLOADING -> R.string.download_section_active
                DownloadState.DONE -> R.string.download_section_done
                DownloadState.FAILED -> R.string.download_section_failed
            }) },
        ) { update(filter.copy(state = it)) }
        Choice(stringResource(R.string.library_media), filter.media, DownloadMedia.entries,
            label = { stringResource(when (it) {
                DownloadMedia.ANY -> R.string.advanced_any
                DownloadMedia.IMAGE -> R.string.library_images
                DownloadMedia.GIF -> R.string.advanced_type_gif
                DownloadMedia.VIDEO -> R.string.library_videos
            }) },
        ) { update(filter.copy(media = it)) }
        Choice(stringResource(R.string.library_grouping), filter.grouping, DownloadGrouping.entries,
            label = { stringResource(when (it) {
                DownloadGrouping.ANY -> R.string.advanced_any
                DownloadGrouping.SINGLE -> R.string.library_singles
                DownloadGrouping.POOL -> R.string.download_pools
            }) },
        ) { update(filter.copy(grouping = it)) }
    }
}

@Composable
internal fun FavoriteSearch(site: Site, safeOnly: Boolean, filter: FavoriteFilter, update: (FavoriteFilter) -> Unit) {
    LibrarySearch(
        filter.query, stringResource(R.string.search_favorites), filter.active,
        onQuery = { update(filter.copy(query = it)) }, reset = { update(FavoriteFilter()) },
    ) {
        Choice(stringResource(R.string.advanced_type), filter.type, listOf("") + metatagValues("type", site = site),
            label = { filterLabel("type", it) },
        ) { update(filter.copy(type = it)) }
        if (!safeOnly) {
            Choice(stringResource(R.string.advanced_rating), filter.rating, listOf("", "s", "q", "e"),
                label = { filterLabel("rating", it) },
            ) { update(filter.copy(rating = it)) }
        }
        Choice(stringResource(R.string.advanced_order), filter.order,
            listOf("", "created", "created_asc", "score", "favcount"),
            label = { if (it.isEmpty()) stringResource(R.string.library_default_order) else filterLabel("order", it) },
        ) { update(filter.copy(order = it)) }
    }
}

@Composable
private fun LibrarySearch(
    query: String,
    hint: String,
    active: Boolean,
    onQuery: (String) -> Unit,
    reset: () -> Unit,
    choices: @Composable RowScope.() -> Unit,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        singleLine = true,
        shape = appFullShape(),
        leadingIcon = { Icon(Icons.Default.Search, null) },
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = if (query.isNotEmpty()) ({
            IconButton({ onQuery("") }) { Icon(Icons.Default.Close, stringResource(R.string.clear_search)) }
        }) else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), content = choices)
        if (active) TextButton(onClick = { focus.clearFocus(); reset() }) {
            Text(stringResource(R.string.library_reset))
        }
    }
}

@Composable
private fun <T> Choice(
    title: String,
    value: T,
    options: List<T>,
    label: @Composable (T) -> String,
    update: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = value != options.first()
    Box {
        FilterChip(
            selected = active,
            onClick = { expanded = true },
            label = { Text(if (active) label(value) else title) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    modifier = Modifier.semantics { selected = value == option },
                    trailingIcon = if (value == option) ({ Icon(Icons.Default.Check, null) }) else null,
                    onClick = { expanded = false; update(option) },
                )
            }
        }
    }
}
