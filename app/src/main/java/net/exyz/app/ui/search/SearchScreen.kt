package net.exyz.app.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Site
import net.exyz.app.state.GalleryUiState
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.isMetatagPrefix
import net.exyz.app.state.normalizeSearchQuery
import net.exyz.app.ui.AdaptiveLayout
import net.exyz.app.ui.navigation.GalleryQuickSettingsDialog
import net.exyz.app.ui.navigation.EndModalDrawer
import net.exyz.app.ui.navigation.rememberEndDrawerState
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullShape

private enum class SearchInput { Submitted, Editing, RetainedDraft }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreen(
    model: FeedViewModel,
    searchState: GalleryUiState,
    adaptiveLayout: AdaptiveLayout,
    safeOnly: Boolean,
    openMenu: () -> Unit,
    showMenu: Boolean = true,
    display: GalleryDisplaySettings,
    useGlobal: Boolean,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    updateUseGlobal: (Boolean) -> Unit,
    sidePaneVisible: Boolean,
    onSidePaneVisibleChange: (Boolean) -> Unit,
    gesturesEnabled: Boolean,
    snackbarHost: @Composable () -> Unit,
    results: @Composable () -> Unit,
    onSavedDrawerOpen: (Boolean) -> Unit,
    onSearchSubmit: (String, Map<String, String>) -> Boolean = { terms, filters ->
        model.submit(terms, filters)
        true
    },
) {
    val searches by model.savedSearches.collectAsStateWithLifecycle()
    val site = model.siteSession.site
    val query = searchState.query
    val sessionEpoch by model.siteSession.sessionEpoch.collectAsStateWithLifecycle()
    var showAdvanced by key(sessionEpoch) { rememberSaveable { mutableStateOf(false) } }
    var quickSettings by remember(sessionEpoch) { mutableStateOf(false) }
    var twoPane by remember { mutableStateOf(false) }
    val textFieldState = rememberTextFieldState(query)
    var input by rememberSaveable { mutableStateOf(SearchInput.Submitted) }
    var lastObservedText by remember {
        mutableStateOf(if (input == SearchInput.RetainedDraft) textFieldState.text.toString() else query)
    }
    val focus = LocalFocusManager.current
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val direction = LocalLayoutDirection.current
    val drawer = key(sessionEpoch) { rememberEndDrawerState() }
    val scope = rememberCoroutineScope()
    val draftText = textFieldState.text.toString()
    val currentQuery = remember(draftText) { normalizeSearchQuery(draftText) }

    LaunchedEffect(query) {
        if (input == SearchInput.Submitted && textFieldState.text.toString() != query) {
            lastObservedText = query
            textFieldState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { text ->
            if (text != lastObservedText) {
                lastObservedText = text
                input = SearchInput.Editing
                model.onQueryChange(text)
            }
        }
    }

    fun closeDrawer() {
        drawer.close(scope)
    }

    fun search(text: String, filters: Map<String, String> = searchState.filters) {
        val submitted = normalizeSearchQuery(text)
        val inPlace = onSearchSubmit(submitted, filters)
        focus.clearFocus()
        if (inPlace) {
            onSidePaneVisibleChange(submitted.isEmpty() && filters.isEmpty())
            input = SearchInput.Submitted
            lastObservedText = submitted
            if (textFieldState.text.toString() != submitted) {
                textFieldState.setTextAndPlaceCursorAtEnd(submitted)
            }
        } else {
            // Back should show this entry's results alongside the draft left in its field.
            input = SearchInput.RetainedDraft
            lastObservedText = textFieldState.text.toString()
        }
    }

    fun complete(tag: String) {
        val text = textFieldState.text.toString()
        val start = text.indexOfLast { it.isWhitespace() } + 1
        val operator = text.drop(start).takeWhile { it == '-' || it == '~' }
        val completed = text.take(start) + operator + tag
        if (isMetatagPrefix(tag, site)) {
            lastObservedText = completed
            textFieldState.setTextAndPlaceCursorAtEnd(completed)
            input = SearchInput.Editing
            model.onQueryChange(completed)
            inputFocus.requestFocus()
            keyboard?.show()
        } else search(completed)
    }

    LaunchedEffect(drawer.isOpen) {
        onSavedDrawerOpen(drawer.isOpen)
        if (drawer.isOpen) focus.clearFocus()
    }
    DisposableEffect(Unit) {
        onDispose { onSavedDrawerOpen(false) }
    }
    if (showAdvanced) AdvancedSearchSheet(searchState.filters, safeOnly, site, dismiss = { showAdvanced = false }) { filters ->
        showAdvanced = false
        search(textFieldState.text.toString(), filters)
    }
    if (quickSettings) GalleryQuickSettingsDialog(
        page = GalleryPage.SEARCH,
        useGlobal = useGlobal,
        display = display,
        setUseGlobal = updateUseGlobal,
        updateDisplay = updateDisplay,
        dismiss = { quickSettings = false },
    )

    EndModalDrawer(
        modifier = Modifier.fillMaxSize(),
        drawerState = drawer,
        gesturesEnabled = gesturesEnabled,
        closeContentDescription = stringResource(R.string.close_saved_searches),
        drawerContent = {
            SavedSearches(
                searches = searches,
                retry = model::loadScopedSearches,
                currentQuery = currentQuery,
                save = { model.saveSearch(currentQuery) },
                remove = model::removeSavedSearch,
                close = ::closeDrawer,
                search = {
                    search(it)
                    closeDrawer()
                },
            )
        },
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.search_page)) },
                    navigationIcon = {
                        if (showMenu) IconButton(openMenu) {
                            Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
                        }
                    },
                    actions = {
                        if (twoPane && !sidePaneVisible) IconButton({ onSidePaneVisibleChange(true) }) {
                            Icon(Icons.Default.Search, stringResource(R.string.show_search_pane))
                        }
                        IconButton({ quickSettings = true }) {
                            Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
                        }
                        IconButton({ drawer.open(scope) }) {
                            Icon(Icons.Outlined.Star, stringResource(R.string.open_saved_searches))
                        }
                    },
                )
            },
            snackbarHost = snackbarHost,
        ) { padding ->
                    val contentModifier = Modifier.fillMaxSize().padding(
                        start = padding.calculateStartPadding(direction),
                        top = padding.calculateTopPadding(),
                        end = padding.calculateEndPadding(direction),
                    )
                    // The collapsed Material 3 SearchBar disables IME input in its content.
                    val searchContainerColor = SearchBarDefaults.colors().containerColor
                    val searchInput: @Composable (Modifier) -> Unit = { modifier ->
                        TextField(
                            state = textFieldState,
                            modifier = modifier.focusRequester(inputFocus),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = { search(textFieldState.text.toString()) },
                            shape = appFullShape(),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = searchContainerColor,
                                unfocusedContainerColor = searchContainerColor,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            placeholder = { Text(stringResource(R.string.search)) },
                            leadingIcon = {
                                IconButton(
                                    onClick = { search(textFieldState.text.toString()) },
                                    enabled = currentQuery.isNotEmpty(),
                                ) {
                                    Icon(Icons.Default.Search, stringResource(R.string.search))
                                }
                            },
                            trailingIcon = {
                                if (textFieldState.text.isNotEmpty()) {
                                    IconButton({ search("") }) {
                                        Icon(Icons.Default.Close, stringResource(R.string.clear_search))
                                    }
                                }
                            },
                        )
                    }
                    val advancedButton: @Composable () -> Unit = {
                        TextButton(
                            onClick = {
                                focus.clearFocus()
                                showAdvanced = true
                            },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            val count = searchState.filters.size
                            Text(if (count == 0) stringResource(R.string.advanced_search)
                                else stringResource(R.string.advanced_search_count, count))
                        }
                    }
                    val suggestions: @Composable () -> Unit = {
                        SearchSuggestions(model, site, ::complete) { search(it) }
                    }
                    BoxWithConstraints(contentModifier.consumeWindowInsets(padding)) {
                        val useTwoPaneLayout = adaptiveLayout.usesTwoPaneLayout(maxWidth)
                        SideEffect { twoPane = useTwoPaneLayout }
                        if (useTwoPaneLayout) {
                            val leftWidth = (maxWidth * 0.32f).coerceIn(300.dp, 380.dp)
                            Row(Modifier.fillMaxSize()) {
                                AnimatedVisibility(
                                    visible = sidePaneVisible,
                                    modifier = Modifier.fillMaxHeight(),
                                    enter = expandHorizontally(
                                        tween(260, easing = ExyzMotion.EmphasizedDecelerate),
                                        expandFrom = Alignment.Start,
                                    ) + fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
                                    exit = shrinkHorizontally(
                                        tween(220, easing = ExyzMotion.EmphasizedAccelerate),
                                        shrinkTowards = Alignment.Start,
                                    ) + fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate)),
                                    label = "search side pane",
                                ) {
                                    Row(Modifier.fillMaxHeight()) {
                                        Column(Modifier.width(leftWidth).fillMaxHeight()) {
                                            searchInput(
                                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                                            )
                                            advancedButton()
                                            Box(Modifier.weight(1f).fillMaxWidth()) { suggestions() }
                                        }
                                        VerticalDivider(Modifier.fillMaxHeight())
                                    }
                                }
                                val hidePaneOnResultTouch = if (sidePaneVisible) {
                                    Modifier.pointerInput(sidePaneVisible) {
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed = false)
                                            onSidePaneVisibleChange(false)
                                        }
                                    }
                                } else Modifier
                                Box(Modifier.weight(1f).fillMaxHeight().then(hidePaneOnResultTouch)) { results() }
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                searchInput(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                                advancedButton()
                                if (input == SearchInput.Editing || !searchState.hasSearch) {
                                    Box(Modifier.weight(1f).fillMaxWidth()) { suggestions() }
                                } else {
                                    Box(Modifier.weight(1f).fillMaxWidth()) { results() }
                                }
                            }
                        }
                    }
        }
    }
}

@Composable
private fun SearchSuggestions(
    model: FeedViewModel,
    site: Site,
    complete: (String) -> Unit,
    search: (String) -> Unit,
) {
    val recent by model.recentSearches.collectAsStateWithLifecycle()
    val suggestions by model.suggestions.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        if (suggestions.isEmpty() && recent.isEmpty()) item {
            Text(stringResource(R.string.hint), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(suggestions, key = { "tag:$it" }) { tag ->
            ListItem(
                content = { Text(tag) },
                supportingContent = if (isMetatagPrefix(tag, site)) {
                    { Text(stringResource(R.string.search_enter_filter_value)) }
                } else null,
                modifier = Modifier.clickable { complete(tag) },
                leadingContent = { Icon(Icons.Default.Search, null) },
            )
        }
        if (recent.isNotEmpty()) {
            item {
                Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.recent), Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(model::clearRecentSearches) { Text(stringResource(R.string.clear_history)) }
                }
            }
            item(key = "recent_chips") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recent.forEach { query ->
                        RecentSearchChip(
                            query = query,
                            search = { search(query) },
                            remove = { model.removeRecentSearch(query) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentSearchChip(
    query: String,
    search: () -> Unit,
    remove: () -> Unit,
) {
    Row(
        Modifier
            .clip(appFullShape())
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .clip(appFullShape())
                .clickable(onClick = search)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                query,
                modifier = Modifier.widthIn(max = 220.dp),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = remove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = stringResource(R.string.remove),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun SavedSearches(
    searches: List<String>?,
    retry: () -> Unit,
    currentQuery: String,
    save: () -> Unit,
    remove: (String) -> Unit,
    close: () -> Unit,
    search: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.saved_searches), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            IconButton(close) { Icon(Icons.Default.Close, stringResource(R.string.close_saved_searches)) }
        }
        if (searches == null) {
            Text(stringResource(R.string.saved_searches_unavailable), Modifier.padding(20.dp))
            FilledTonalButton(retry, Modifier.padding(horizontal = 20.dp), shape = appFullShape()) {
                Text(stringResource(R.string.retry))
            }
            return@Column
        }
        val saved = searches.any { it.equals(currentQuery, ignoreCase = true) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (currentQuery.isNotEmpty()) item {
                FilledTonalButton(save, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), enabled = !saved, shape = appFullShape()) {
                    Icon(if (saved) Icons.Default.Check else Icons.Outlined.Star, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (saved) R.string.search_already_saved else R.string.save_current_search))
                }
                HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            if (searches.isEmpty()) item {
                Text(stringResource(R.string.empty_saved_searches), Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            items(searches, key = { it }) { query ->
                ListItem(
                    content = { Text(query) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { search(query) },
                    leadingContent = { Icon(Icons.Default.Search, null) },
                    trailingContent = {
                        IconButton({ remove(query) }) {
                            Icon(Icons.Default.Close, stringResource(R.string.remove_saved_search, query))
                        }
                    },
                )
            }
        }
    }
}
