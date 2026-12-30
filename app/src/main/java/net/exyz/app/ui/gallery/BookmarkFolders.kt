package net.exyz.app.ui.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import net.exyz.app.R
import net.exyz.app.model.BookmarkFilter
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkFolderNameError
import net.exyz.app.model.BookmarkFolderResult
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.filterByBookmarkFolder
import net.exyz.app.model.passesContentFilter
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PreferenceState
import net.exyz.app.ui.theme.appFullShape

internal class BookmarkPickerState {
    var post by mutableStateOf<Post?>(null)
        private set

    var uploadOwner: Long? = null
        private set

    fun open(post: Post) = open(post, null)
    fun open(post: Post, uploadOwner: Long?) {
        this.post = post
        this.uploadOwner = uploadOwner
    }
    fun dismiss() { post = null; uploadOwner = null }
}

@Composable
internal fun rememberBookmarkPickerState(model: LibraryViewModel, epoch: Long): BookmarkPickerState =
    remember(model, epoch) { BookmarkPickerState() }

@Composable
internal fun BookmarkPickerOverlay(state: BookmarkPickerState, model: LibraryViewModel) {
    val picked = state.post ?: return
    val session = model.siteSession
    val prefs by session.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by session.safeOnly.collectAsStateWithLifecycle()
    val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
    val folders by model.bookmarkFolders.collectAsStateWithLifecycle()
    val bookmarks by model.bookmarks.collectAsStateWithLifecycle()
    fun permitted(current: PreferenceState, safe: Boolean, denied: Set<Long>): Boolean =
        current.filterReady && picked.site == session.site && picked.id !in denied &&
            picked.passesContentFilter(current.effectiveSafe(safe), current.value.rules, current.value.blockAuthors, state.uploadOwner)
    val allowed = permitted(prefs, safeOnly, revoked)
    if (!allowed) {
        SideEffect { if (state.post === picked) state.dismiss() }
    } else BookmarkFolderPicker(
        folders = folders.orEmpty(),
        title = stringResource(if (bookmarks.any { it.id == picked.id }) R.string.bookmark_move_to_folder else R.string.bookmark_choose_folder),
        dismiss = state::dismiss,
        createFolder = model::createBookmarkFolder,
        choose = {
            if (permitted(session.preferences.state.value, session.safeOnly.value, session.postCache.revokedIds.value))
                model.assignBookmarkToFolder(picked, it) else false
        },
    )
}

internal class BookmarkPostsState(initialFilter: BookmarkFilter = BookmarkFilter.All) {
    var filter by mutableStateOf(initialFilter)
    var selection by mutableStateOf<Set<Long>?>(null)
}

private val bookmarkPostsSaver = Saver<BookmarkPostsState, String>(
    save = { Json.encodeToString(BookmarkFilter.serializer(), it.filter) },
    restore = { BookmarkPostsState(Json.decodeFromString(BookmarkFilter.serializer(), it)) },
)

@Composable
internal fun rememberBookmarkPostsState(site: Site): BookmarkPostsState =
    rememberSaveable(site.id, saver = bookmarkPostsSaver) { BookmarkPostsState() }

@Composable
internal fun BookmarkPostsContent(
    state: BookmarkPostsState,
    folders: List<BookmarkFolder>?,
    assignments: Map<Long, String?>,
    posts: List<Post>,
    contentFiltered: Boolean,
    grid: PostGridScrollStates,
    display: GalleryDisplaySettings,
    showStats: Boolean,
    pendingFavorites: Set<Long>,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    favorite: (Post) -> Unit,
    chooseFolder: (Post) -> Unit,
    createFolder: suspend (String) -> BookmarkFolderResult,
    renameFolder: suspend (String, String) -> BookmarkFolderResult,
    deleteFolder: suspend (String) -> Boolean,
    moveBookmarks: suspend (Set<Long>, String?) -> Int,
    reserveBottomBar: Boolean = false,
    bottomBarHeight: Dp = 0.dp,
    interactive: Boolean = true,
) {
    if (folders == null) return
    val filter = state.filter
    val selectedFolder = (filter as? BookmarkFilter.Folder)?.let { selected ->
        folders.firstOrNull { it.folderId == selected.folderId }
    }
    val visible = remember(posts, assignments, filter, folders) { posts.filterByBookmarkFolder(assignments, filter, folders) }
    val visibleIds = remember(visible) { visible.mapTo(hashSetOf()) { it.id } }
    val selection = state.selection?.intersect(visibleIds)
    var create by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<BookmarkFolder?>(null) }
    var delete by remember { mutableStateOf<BookmarkFolder?>(null) }
    var move by remember { mutableStateOf<Set<Long>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(filter, selectedFolder, interactive) {
        if (interactive && filter is BookmarkFilter.Folder && selectedFolder == null) {
            state.filter = BookmarkFilter.All
            grid.reset()
        }
    }
    LaunchedEffect(visibleIds, selection, interactive) {
        if (interactive && state.selection != selection) state.selection = selection
    }
    BackHandler(interactive && selection != null) { state.selection = null }

    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            BookmarkFilterChip(stringResource(R.string.bookmark_all), filter == BookmarkFilter.All, interactive) {
                state.filter = BookmarkFilter.All
                grid.reset()
            }
        }
        item {
            BookmarkFilterChip(stringResource(R.string.bookmark_uncategorized), filter == BookmarkFilter.Uncategorized, interactive) {
                state.filter = BookmarkFilter.Uncategorized
                grid.reset()
            }
        }
        items(folders, key = { it.folderId }) { folder ->
            val target = BookmarkFilter.Folder(folder.folderId)
            BookmarkFilterChip(folder.name, filter == target, interactive) {
                state.filter = target
                grid.reset()
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selection == null) {
            AssistChip({ create = true }, { Text(stringResource(R.string.bookmark_new_folder)) }, enabled = interactive)
            AssistChip({ state.selection = emptySet() }, { Text(stringResource(R.string.bookmark_select)) }, enabled = interactive && visible.isNotEmpty())
            if (selectedFolder != null) {
                AssistChip({ rename = selectedFolder }, { Text(stringResource(R.string.bookmark_rename)) }, enabled = interactive)
                AssistChip({ delete = selectedFolder }, { Text(stringResource(R.string.bookmark_delete)) }, enabled = interactive)
            }
        } else {
            Text(pluralStringResource(R.plurals.bookmark_selected_count, selection.size, selection.size))
            TextButton({ state.selection = visibleIds }, enabled = interactive && visibleIds.isNotEmpty()) {
                Text(stringResource(R.string.bookmark_select_all))
            }
            Button({ move = selection }, enabled = interactive && selection.isNotEmpty(), shape = appFullShape()) {
                Text(stringResource(R.string.bookmark_move))
            }
            TextButton({ state.selection = null }, enabled = interactive) { Text(stringResource(R.string.cancel)) }
        }
    }
    PostGrid(
        posts = visible, saved = visibleIds, states = grid, display = display,
        loading = false, page = 0, ranked = false, hasMore = false, error = null,
        empty = if (filter == BookmarkFilter.All) R.string.empty_bookmarks else R.string.bookmark_folder_empty,
        more = {}, previousPage = null, pageChanging = false, refresh = null,
        open = { post ->
            if (interactive) {
                val current = state.selection
                if (current == null) open(post)
                else state.selection = if (post.id in current) current - post.id else current + post.id
            }
        },
        bookmark = { if (interactive) bookmark(it) }, favorite = { if (interactive) favorite(it) },
        chooseBookmarkFolder = chooseFolder.takeIf { interactive },
        moveBookmark = chooseFolder.takeIf { interactive }, selectedPostIds = selection,
        pendingFavorites = pendingFavorites, showStats = showStats, filtered = contentFiltered,
        reserveBottomBar = reserveBottomBar, bottomBarHeight = bottomBarHeight,
    )
    if (create) FolderNameDialog(
        stringResource(R.string.bookmark_create_folder), "", stringResource(R.string.bookmark_create),
        dismiss = { create = false }, save = createFolder, saved = { create = false },
    )
    rename?.let { folder ->
        FolderNameDialog(
            stringResource(R.string.bookmark_rename_folder), folder.name, stringResource(R.string.bookmark_rename),
            dismiss = { rename = null }, save = { renameFolder(folder.folderId, it) }, saved = { rename = null },
        )
    }
    delete?.let { folder ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text(stringResource(R.string.bookmark_delete_folder)) },
            text = { Text(stringResource(R.string.bookmark_folder_delete_hint, folder.name)) },
            confirmButton = {
                TextButton({
                    delete = null
                    scope.launch {
                        if (deleteFolder(folder.folderId) && state.filter == BookmarkFilter.Folder(folder.folderId)) {
                            state.filter = BookmarkFilter.All
                            grid.reset()
                        }
                    }
                }, Modifier.testTag("bookmark_delete_confirm")) { Text(stringResource(R.string.bookmark_delete)) }
            },
            dismissButton = { TextButton({ delete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    move?.let { ids ->
        if (!visibleIds.containsAll(ids)) {
            LaunchedEffect(ids, visibleIds) { if (move == ids) move = null }
        } else BookmarkFolderPicker(
            folders, title = stringResource(R.string.bookmark_move_to_folder), dismiss = { move = null },
            choose = { folderId ->
                if (moveBookmarks(ids, folderId) == 0) false else {
                    state.selection = null
                    true
                }
            },
        )
    }
}

@Composable
private fun BookmarkFilterChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, { Text(label) }, enabled = enabled, shape = appFullShape())
}

@Composable
internal fun BookmarkFolderPicker(
    folders: List<BookmarkFolder>,
    title: String,
    dismiss: () -> Unit,
    createFolder: (suspend (String) -> BookmarkFolderResult)? = null,
    choose: suspend (String?) -> Boolean,
) {
    var create by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun apply(folderId: String?) {
        try {
            error = null
            if (choose(folderId)) dismiss() else error = R.string.bookmark_folder_deleted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = R.string.generic_error
        }
    }
    fun pick(folderId: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                apply(folderId)
            } finally {
                busy = false
            }
        }
    }
    if (create && createFolder != null) {
        FolderNameDialog(
            stringResource(R.string.bookmark_create_folder), "", stringResource(R.string.bookmark_create),
            dismiss = { create = false }, save = createFolder,
            saved = { folder -> apply(folder.folderId); create = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                error?.let { message -> item { Text(stringResource(message)) } }
                item {
                    TextButton({ pick(null) }, Modifier.fillMaxWidth(), enabled = !busy) {
                        Text(stringResource(R.string.bookmark_uncategorized))
                    }
                }
                items(folders, key = { it.folderId }) { folder ->
                    TextButton({ pick(folder.folderId) }, Modifier.fillMaxWidth(), enabled = !busy) { Text(folder.name) }
                }
                if (createFolder != null) item {
                    TextButton({ create = true }, Modifier.fillMaxWidth(), enabled = !busy) {
                        Text(stringResource(R.string.bookmark_new_folder))
                    }
                }
            }
        },
        confirmButton = { TextButton(dismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FolderNameDialog(
    title: String,
    initialName: String,
    confirm: String,
    dismiss: () -> Unit,
    save: suspend (String) -> BookmarkFolderResult,
    saved: suspend (BookmarkFolder) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it; error = null }, Modifier.fillMaxWidth().testTag("bookmark_folder_name"),
                label = { Text(stringResource(R.string.bookmark_folder_name)) },
                enabled = !busy, singleLine = true, isError = error != null,
                supportingText = { error?.let { Text(stringResource(it)) } },
            )
        },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    try {
                        error = null
                        when (val result = save(name)) {
                            is BookmarkFolderResult.Created -> saved(result.folder)
                            is BookmarkFolderResult.Renamed -> saved(result.folder)
                            is BookmarkFolderResult.InvalidName -> error = when (result.error) {
                                BookmarkFolderNameError.BLANK -> R.string.bookmark_folder_blank
                                BookmarkFolderNameError.DUPLICATE -> R.string.bookmark_folder_duplicate
                            }
                            BookmarkFolderResult.NotFound -> error = R.string.bookmark_folder_deleted
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = R.string.generic_error
                    } finally {
                        busy = false
                    }
                }
            }, Modifier.testTag("bookmark_folder_submit"), enabled = !busy) { Text(confirm) }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}
