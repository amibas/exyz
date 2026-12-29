package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Site
import net.exyz.app.state.PreferenceController

private enum class Section(val title: Int, val hint: Int) {
    Profile(R.string.pref_profile, R.string.pref_profile_hint),
    Filtering(R.string.pref_filters, R.string.pref_filter_hint),
    Posts(R.string.pref_posts, R.string.pref_posts_hint),
}

@Composable
internal fun CachedFilterNotice(
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.pref_cached_filter),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            if (onRefresh != null) {
                TextButton(onClick = onRefresh, enabled = !refreshing) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

@Composable
internal fun PreferenceSections(
    controller: PreferenceController,
    signedIn: Boolean,
    site: Site,
    profileOnly: Boolean = false,
    onSignIn: (() -> Unit)? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scopeLabel = stringResource(
        if (signedIn && site.capabilities.remotePreferences) R.string.pref_remote else R.string.pref_device,
        site.title,
    )
    var section by rememberSaveable(signedIn, site, state.ready) { mutableStateOf<Section?>(null) }
    var saved by rememberSaveable(signedIn, site) { mutableIntStateOf(state.saved) }
    var confirmed by remember { mutableStateOf(false) }
    LaunchedEffect(state.saved) {
        if (saved != state.saved) {
            section = null
            saved = state.saved
            confirmed = true
            kotlinx.coroutines.delay(2200)
            confirmed = false
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(scopeLabel, Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (signedIn) IconButton(controller::refresh, enabled = !state.loading && !state.saving) {
            Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
        }
    }
    if (confirmed) Text(stringResource(R.string.pref_saved), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary)
    if (state.loading) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
    if (state.isCachedFilter) CachedFilterNotice(refreshing = state.loading)
    if (section == null) state.error?.let {
        Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        if (it == R.string.auth_error && onSignIn != null) {
            TextButton(onClick = onSignIn, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.sign_in))
            }
        }
    }
    if (signedIn && !state.ready) return
    for (entry in Section.entries) {
        if ((entry == Section.Profile) != profileOnly) continue
        ListItem(
            content = { Text(stringResource(entry.title)) },
            supportingContent = { Text(stringResource(entry.hint)) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            modifier = Modifier.clickable(enabled = !state.loading && !state.saving) { section = entry },
        )
    }
    section?.let { editor ->
        val data = state.value
        var avatar by rememberSaveable(editor) { mutableStateOf(data.avatar?.toString().orEmpty()) }
        var about by rememberSaveable(editor) { mutableStateOf(data.about) }
        var art by rememberSaveable(editor) { mutableStateOf(data.artInfo) }
        var blocked by rememberSaveable(editor) { mutableStateOf(data.blocked) }
        var authors by rememberSaveable(editor) { mutableStateOf(data.blockAuthors) }
        var safe by rememberSaveable(editor) { mutableStateOf(data.safe) }
        var score by rememberSaveable(editor) { mutableStateOf(data.threshold.toString()) }
        var hide by rememberSaveable(editor) { mutableStateOf(data.hideComments) }
        var collapse by rememberSaveable(editor) { mutableStateOf(data.collapseDescription) }
        var stats by rememberSaveable(editor) { mutableStateOf(data.showStats) }
        val supportsAvatars = site.capabilities.avatars
        val valid = score.toIntOrNull() != null &&
            (!supportsAvatars || avatar.isBlank() || (avatar.toLongOrNull() ?: 0) > 0)
        val draft = data.copy(avatar = if (supportsAvatars) avatar.toLongOrNull() else data.avatar, about = about, artInfo = art,
            blocked = blocked, blockAuthors = authors, safe = safe, threshold = score.toIntOrNull() ?: data.threshold,
            hideComments = hide, collapseDescription = collapse, showStats = stats)
        AlertDialog(
            onDismissRequest = { if (!state.saving) section = null },
            title = { Text(stringResource(editor.title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(scopeLabel, style = MaterialTheme.typography.bodySmall)
                    when (editor) {
                        Section.Profile -> {
                            Text(data.name, style = MaterialTheme.typography.titleMedium)
                            if (supportsAvatars) Field(R.string.pref_avatar, avatar, 1) { avatar = it.trim() }
                            Field(R.string.pref_about, about, 3) { about = it }
                            Field(R.string.pref_art, art, 3) { art = it }
                        }
                        Section.Filtering -> {
                            if (signedIn) {
                                Toggle(R.string.pref_site_safe, safe) { safe = it }
                                Text(stringResource(R.string.pref_safe_help), style = MaterialTheme.typography.bodySmall)
                            }
                            Field(R.string.pref_blocked, blocked, 5) { blocked = it }
                            Text(stringResource(R.string.pref_rules), style = MaterialTheme.typography.bodySmall)
                            if (remember(blocked) { Blacklist(blocked).unsupported }) {
                                Text(stringResource(R.string.pref_unknown), color = MaterialTheme.colorScheme.error)
                            }
                            Toggle(R.string.pref_block_users, authors) { authors = it }
                        }
                        Section.Posts -> {
                            Toggle(R.string.pref_stats, stats) { stats = it }
                            Toggle(R.string.pref_collapse, collapse) { collapse = it }
                            Toggle(R.string.pref_hide, hide) { hide = it }
                            Field(R.string.pref_score, score, 1) { score = it.trim() }
                        }
                    }
                    if (!valid) Text(stringResource(R.string.pref_invalid), color = MaterialTheme.colorScheme.error)
                    state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    if (state.saving) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({ controller.save(draft) }, enabled = !state.saving && valid && draft != data) {
                    Text(stringResource(R.string.pref_save))
                }
            },
            dismissButton = { TextButton({ section = null }, enabled = !state.saving) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Field(label: Int, value: String, lines: Int, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) },
        minLines = lines, maxLines = if (lines == 1) 1 else 8, singleLine = lines == 1)
}

@Composable
private fun Toggle(label: Int, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 8.dp))
        Switch(value, onCheckedChange = null)
    }
}
