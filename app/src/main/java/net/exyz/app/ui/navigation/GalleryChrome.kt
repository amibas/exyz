package net.exyz.app.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.ui.gallery.galleryPage
import net.exyz.app.ui.gallery.titleRes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RouteFallbackScreen(
    loading: Boolean,
    errorText: String,
    onBack: () -> Unit,
    onRetry: (() -> Unit)? = null,
    onLogin: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator()
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        errorText,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (onRetry != null) TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                    if (onLogin != null) TextButton(onClick = onLogin) { Text(stringResource(R.string.sign_in)) }
                }
            }
        }
    }
}

@Composable
internal fun FloatingBottomBarVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition,
    exit: ExitTransition,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = enter,
        exit = exit,
        content = content,
    )
}

@Composable
internal fun CompactGalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    manageSubscriptions: (() -> Unit)?,
    markSubscriptionsRead: (() -> Unit)? = null,
    display: GalleryDisplaySettings,
    useGlobal: Boolean,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    updateUseGlobal: (Boolean) -> Unit,
) {
    var showQuickSettings by remember { mutableStateOf(false) }
    val page = destination.galleryPage
    if (showQuickSettings && page != null) GalleryQuickSettingsDialog(
        page = page,
        useGlobal = useGlobal,
        display = display,
        setUseGlobal = updateUseGlobal,
        updateDisplay = updateDisplay,
        dismiss = { showQuickSettings = false },
    )
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .padding(start = if (showMenu) 0.dp else 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showMenu) IconButton(openDrawer) {
                Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
            }
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    stringResource(destination.label),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(hint),
                    modifier = if (destination == Destination.Browse) Modifier.fillMaxWidth() else Modifier,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (destination == Destination.Browse) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (today != null) {
                TextButton(today, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.popular_today))
                }
            }
            if (markSubscriptionsRead != null) {
                IconButton(markSubscriptionsRead) {
                    Icon(Icons.Default.Check, stringResource(R.string.subscriptions_mark_all_read))
                }
            }
            if (manageSubscriptions != null) {
                IconButton(manageSubscriptions) {
                    Icon(Icons.Default.Edit, stringResource(R.string.subscriptions_manage))
                }
            }
            if (refresh != null) {
                IconButton({ showQuickSettings = true }) {
                    Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
                }
                IconButton(refresh) {
                    Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
                }
            }
        }
    }
}

@Composable
internal fun GalleryQuickSettingsDialog(
    page: GalleryPage,
    useGlobal: Boolean,
    display: GalleryDisplaySettings,
    setUseGlobal: (Boolean) -> Unit,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    dismiss: () -> Unit,
) {
    var draft by remember(page, useGlobal, display) { mutableStateOf(display) }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.widthIn(max = 420.dp),
        title = { Text(stringResource(R.string.gallery_quick_settings)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GalleryToggleSetting(
                    title = stringResource(R.string.gallery_use_global),
                    hint = stringResource(
                        if (useGlobal) R.string.gallery_use_global_hint_on
                        else R.string.gallery_use_global_hint_off,
                    ),
                    checked = useGlobal,
                    onChange = setUseGlobal,
                )
                HorizontalDivider()
                GalleryDisplaySettingsForm(
                    draft = draft,
                    page = page,
                    onChange = { draft = it },
                    onCommit = { if (it != display) updateDisplay(it) },
                    contentAlignment = Alignment.Start,
                )
            }
        },
        confirmButton = {
            TextButton(dismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryTopBar(
    destination: Destination,
    hint: Int,
    openDrawer: () -> Unit,
    showMenu: Boolean,
    section: SettingsSection?,
    settingsPage: GalleryPage?,
    closeSection: () -> Unit,
    today: (() -> Unit)?,
    refresh: (() -> Unit)?,
    manageSubscriptions: (() -> Unit)?,
    markSubscriptionsRead: (() -> Unit)? = null,
    display: GalleryDisplaySettings,
    useGlobal: Boolean,
    updateDisplay: (GalleryDisplaySettings) -> Unit,
    updateUseGlobal: (Boolean) -> Unit,
    bookmarksPools: Boolean = false,
) {
    val showQuickSettingsButton = section == null && when (destination) {
        Destination.Bookmarks -> !bookmarksPools
        Destination.History -> true
        Destination.Subscriptions -> true
        Destination.Favorites -> refresh != null
        else -> false
    }
    var showQuickSettings by remember(showQuickSettingsButton) { mutableStateOf(false) }
    val page = destination.galleryPage
    if (showQuickSettings && page != null) GalleryQuickSettingsDialog(
        page = page,
        useGlobal = useGlobal,
        display = display,
        setUseGlobal = updateUseGlobal,
        updateDisplay = updateDisplay,
        dismiss = { showQuickSettings = false },
    )
    TopAppBar(
        title = {
            if (section == null) PageTitle(stringResource(destination.label), hint)
            else if (section == SettingsSection.Gallery && settingsPage != null)
                Text(stringResource(settingsPage.titleRes))
            else Text(stringResource(section.title))
        },
        navigationIcon = {
            if (section == null) {
                if (showMenu) IconButton(openDrawer) {
                    Icon(Icons.Default.Menu, stringResource(R.string.open_menu))
                }
            } else {
                IconButton(closeSection) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            }
        },
        actions = {
            if (today != null) TextButton(today) { Text(stringResource(R.string.popular_today)) }
            if (markSubscriptionsRead != null) IconButton(markSubscriptionsRead) {
                Icon(Icons.Default.Check, stringResource(R.string.subscriptions_mark_all_read))
            }
            if (manageSubscriptions != null) IconButton(manageSubscriptions) {
                Icon(Icons.Default.Edit, stringResource(R.string.subscriptions_manage))
            }
            if (showQuickSettingsButton) IconButton({ showQuickSettings = true }) {
                Icon(Icons.Default.Settings, stringResource(R.string.gallery_quick_settings_desc))
            }
            if (refresh != null) IconButton(refresh) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        },
    )
}
