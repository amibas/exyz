package net.exyz.app.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.passesContentFilter
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.PostGridScrollStates

internal fun visibleHistoryPosts(
    entries: List<BrowsingHistoryEntry>,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean = false,
    revokedIds: Set<Long> = emptySet(),
): List<Post> = buildList {
    for (entry in entries) {
        if (entry.postId !in revokedIds && entry.post.passesContentFilter(safe, rules, blockAuthors)) add(entry.post)
    }
}

@Composable
internal fun HistoryScreen(
    posts: List<Post>,
    hasEntries: Boolean,
    recordingEnabled: Boolean,
    site: Site,
    saved: Set<Long>,
    states: PostGridScrollStates,
    display: GalleryDisplaySettings,
    showStats: Boolean,
    pendingFavorites: Set<Long>,
    onToggleRecording: (Boolean) -> Unit,
    onRemove: (Long) -> Unit,
    onClear: () -> Unit,
    onOpen: (Post) -> Unit,
    onBookmark: (Post) -> Unit,
    onFavorite: (Post) -> Unit,
    chooseBookmarkFolder: ((Post) -> Unit)? = null,
    reserveBottomBar: Boolean = false,
    bottomBarHeight: Dp = 0.dp,
    preferenceStatus: (@Composable () -> Unit)? = null,
) {
    var confirmClear by rememberSaveable(site.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HistoryRecordingSetting(recordingEnabled, onToggleRecording, Modifier.weight(1f))
            TextButton(onClick = { confirmClear = true }, enabled = hasEntries) {
                Text(stringResource(R.string.history_clear))
            }
        }
        if (preferenceStatus != null) {
            preferenceStatus()
        } else Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (posts.isEmpty()) {
                Text(
                    stringResource(if (hasEntries) R.string.history_filtered_empty else R.string.history_empty),
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            } else {
                PostGrid(
                    posts = posts,
                    saved = saved,
                    states = states,
                    display = display,
                    loading = false,
                    page = 0,
                    ranked = false,
                    hasMore = false,
                    error = null,
                    empty = R.string.history_empty,
                    more = {},
                    previousPage = null,
                    goToPage = null,
                    pageChanging = false,
                    refresh = null,
                    open = onOpen,
                    bookmark = onBookmark,
                    chooseBookmarkFolder = chooseBookmarkFolder,
                    pendingFavorites = pendingFavorites,
                    showStats = showStats,
                    filtered = false,
                    favorite = onFavorite,
                    reserveBottomBar = reserveBottomBar,
                    bottomBarHeight = bottomBarHeight,
                    onRemoveHistory = { onRemove(it.id) },
                )
            }
        }
    }
    if (confirmClear) ClearHistoryDialog(site, onDismiss = { confirmClear = false }, onClear = onClear)
}

@Composable
internal fun HistorySettings(
    site: Site,
    posts: List<Post>,
    hasEntries: Boolean,
    recordingEnabled: Boolean,
    onToggleRecording: (Boolean) -> Unit,
    onRemove: (Long) -> Unit,
    onClear: () -> Unit,
) {
    var confirmClear by rememberSaveable(site.id) { mutableStateOf(false) }
    var manageEntries by rememberSaveable(site.id) { mutableStateOf(false) }
    HistoryRecordingSetting(recordingEnabled, onToggleRecording)
    ListItem(
        content = { Text(stringResource(R.string.history_manage)) },
        modifier = Modifier.clickable(enabled = posts.isNotEmpty(), role = Role.Button) { manageEntries = true },
    )
    ListItem(
        content = { Text(stringResource(R.string.history_clear)) },
        supportingContent = { Text(stringResource(R.string.history_clear_hint)) },
        modifier = Modifier.clickable(enabled = hasEntries, role = Role.Button) { confirmClear = true },
    )
    if (confirmClear) ClearHistoryDialog(site, onDismiss = { confirmClear = false }, onClear = onClear)
    if (manageEntries) AlertDialog(
        onDismissRequest = { manageEntries = false },
        title = { Text(stringResource(R.string.history_manage)) },
        text = {
            if (posts.isEmpty()) {
                Text(stringResource(if (hasEntries) R.string.history_filtered_empty else R.string.history_empty))
            } else {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(posts, key = { it.id }) { post ->
                        ListItem(
                            content = { Text(stringResource(R.string.post, post.id)) },
                            trailingContent = {
                                IconButton({ onRemove(post.id) }) {
                                    Icon(Icons.Default.Close, stringResource(R.string.history_remove_entry, post.id))
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ manageEntries = false }) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun HistoryRecordingSetting(
    recordingEnabled: Boolean,
    onToggleRecording: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    ListItem(
        content = { Text(stringResource(R.string.history_record_title)) },
        supportingContent = {
            Text(stringResource(if (recordingEnabled) R.string.history_record_hint else R.string.history_paused_notice))
        },
        trailingContent = { Switch(recordingEnabled, onCheckedChange = null) },
        modifier = modifier.toggleable(recordingEnabled, role = Role.Switch, onValueChange = onToggleRecording)
            .testTag("history_recording_switch"),
    )
}

@Composable
private fun ClearHistoryDialog(site: Site, onDismiss: () -> Unit, onClear: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_clear_confirm_title)) },
        text = { Text(stringResource(R.string.history_clear_confirm_text, site.title)) },
        confirmButton = {
            TextButton({
                onDismiss()
                onClear()
            }) {
                Text(stringResource(R.string.history_clear_confirm_action))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
