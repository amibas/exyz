package net.exyz.app.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.state.GalleryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreen(model: GalleryViewModel, initial: String, back: () -> Unit, search: (String) -> Unit) {
    val recent by model.recentSearches.collectAsStateWithLifecycle()
    val suggestions by model.suggestions.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    fun update(text: String) {
        draft = text
        model.onQueryChange(text)
    }
    SearchBar(
        inputField = {
            SearchBarDefaults.InputField(
                query = draft,
                onQueryChange = ::update,
                onSearch = search,
                expanded = true,
                onExpandedChange = {},
                modifier = Modifier.focusRequester(focus),
                placeholder = { Text(stringResource(R.string.search)) },
                leadingIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                trailingIcon = {
                    Row {
                        if (draft.isNotEmpty()) IconButton({ update("") }) {
                            Icon(Icons.Default.Close, stringResource(R.string.clear_search))
                        }
                        IconButton({ search(draft) }) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
                    }
                },
            )
        },
        expanded = true,
        onExpandedChange = { if (!it) back() },
        // Let SearchBar measure its input at the intrinsic height before expanding.
        modifier = Modifier.wrapContentHeight(Alignment.Top).imePadding(),
    ) {
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
            item {
                Text(stringResource(R.string.hint), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(suggestions, key = { "tag:$it" }) { tag ->
                ListItem(
                    headlineContent = { Text(tag) },
                    modifier = Modifier.clickable {
                        val start = draft.indexOfLast { it.isWhitespace() } + 1
                        val operator = draft.drop(start).takeWhile { it == '-' || it == '~' }
                        search(draft.take(start) + operator + tag)
                    },
                    leadingContent = { Icon(Icons.Default.Search, null) },
                )
            }
            if (recent.isNotEmpty()) {
                item {
                    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.recent), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(model::clearRecentSearches) { Text(stringResource(R.string.clear_history)) }
                    }
                }
                items(recent, key = { "recent:$it" }) { query ->
                    ListItem(
                        headlineContent = { Text(query) },
                        modifier = Modifier.clickable { search(query) },
                        trailingContent = {
                            IconButton({ model.removeRecentSearch(query) }) { Icon(Icons.Default.Close, stringResource(R.string.remove)) }
                        },
                    )
                }
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
