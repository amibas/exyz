package net.exyz.app.ui.account

import android.app.Activity
import android.os.Build
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import net.exyz.app.data.SettingsRepository
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.MAX_CORNER_RADIUS_SCALE
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.MIN_CORNER_RADIUS_SCALE
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import kotlin.math.roundToInt
import net.exyz.app.model.TagDisplay
import net.exyz.app.state.AccountUiState
import net.exyz.app.state.PreferenceController
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.history.HistorySettings
import net.exyz.app.ui.theme.DemoTheme
import net.exyz.app.ui.theme.paletteFor
import net.exyz.app.ui.theme.appFullShape

@kotlinx.serialization.Serializable
internal enum class SettingsSection(val title: Int) {
    Account(R.string.profile),
    Appearance(R.string.appearance),
    Gallery(R.string.gallery_display_settings),
    Content(R.string.settings_content),
    Media(R.string.settings_media),
    General(R.string.settings_general),
}

@Composable
internal fun AccountScreen(
    account: AccountUiState,
    safeOnly: Boolean,
    loginOnly: Boolean,
    section: SettingsSection?,
    openSection: (SettingsSection?) -> Unit,
    login: (String, String) -> Unit,
    logout: () -> Unit,
    setSafeOnly: (Boolean) -> Unit,
    tagDisplay: TagDisplay,
    updateTags: (TagDisplay) -> Unit,
    mediaPreferences: MediaPreferences,
    updateMediaPreferences: (MediaPreferences) -> Unit,
    downloadPreferences: net.exyz.app.model.DownloadPreferences,
    onUpdateDownloadPreferences: (net.exyz.app.model.DownloadPreferences) -> Unit,
    themeMode: Int,
    onSetThemeMode: (Int) -> Unit,
    demoTheme: String,
    onSetDemoTheme: (String) -> Unit,
    bottomBarBlur: Boolean,
    onSetBottomBarBlur: (Boolean) -> Unit,
    showBottomBar: Boolean,
    onSetShowBottomBar: (Boolean) -> Unit,
    bottomBarShowLabels: Boolean,
    onSetBottomBarShowLabels: (Boolean) -> Unit,
    predictiveBackAnimation: Boolean,
    onSetPredictiveBackAnimation: (Boolean) -> Unit,
    cornerRadiusScale: Float,
    persistCornerRadiusScale: (Float) -> Unit,
    preferences: PreferenceController,
    galleryDisplays: GalleryDisplayState,
    galleryPage: GalleryPage?,
    openGalleryPage: (GalleryPage?) -> Unit,
    updateGlobalGalleryDisplay: (GalleryDisplaySettings) -> Unit,
    saveGalleryPageDisplay: (GalleryPage, GalleryDisplaySettings, GalleryPageDisplay) -> Unit,
    checkOnStartup: Boolean,
    setCheckOnStartup: (Boolean) -> Unit,
    about: () -> Unit,
    site: Site,
    recordBrowsingHistory: Boolean,
    setRecordBrowsingHistory: (Boolean) -> Unit,
    historyPosts: List<Post>,
    hasHistory: Boolean,
    onRemoveHistory: (Long) -> Unit,
    onClearBrowsingHistory: () -> Unit,
    backupActions: @Composable () -> Unit,
    onSignIn: (() -> Unit)? = null,
) {
    if (section == SettingsSection.Gallery) {
        if (galleryPage != null) {
            GalleryPageSettings(
                page = galleryPage,
                display = galleryDisplays,
                save = saveGalleryPageDisplay,
                done = { openGalleryPage(null) },
            )
        } else {
            GalleryThumbnailSettings(
                display = galleryDisplays,
                updateGlobal = updateGlobalGalleryDisplay,
                openPage = { openGalleryPage(it) },
                done = { openSection(null) },
            )
        }
        return
    }

    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
            if (loginOnly || section == SettingsSection.Account) {
                AccountCredentials(account, loginOnly, login, logout, site) {
                    PreferenceSections(preferences, signedIn = true, profileOnly = true, site = site, onSignIn = onSignIn)
                }
            } else when (section) {
                null -> SettingsSection.entries.forEach { entry ->
                    ListItem(
                        content = { Text(stringResource(entry.title)) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.clickable(role = Role.Button) { openSection(entry) },
                    )
                }
                SettingsSection.Appearance -> {
                    ThemeSetting(themeMode, onSetThemeMode)
                    ThemePaletteSetting(demoTheme, onSetDemoTheme)
                    AppearanceSwitch(
                        R.string.bottom_bar_visible, R.string.bottom_bar_visible_hint, showBottomBar, onSetShowBottomBar,
                    )
                    BottomBarBlurSetting(bottomBarBlur, onSetBottomBarBlur)
                    AppearanceSwitch(
                        R.string.bottom_bar_labels, R.string.bottom_bar_labels_hint, bottomBarShowLabels, onSetBottomBarShowLabels,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        AppearanceSwitch(
                            R.string.predictive_back_animation, R.string.predictive_back_animation_hint,
                            predictiveBackAnimation, onSetPredictiveBackAnimation,
                        )
                    }
                    CornerRadiusSetting(cornerRadiusScale, persistCornerRadiusScale)
                }
                SettingsSection.Content -> {
                    PreferenceSections(preferences, account.signedIn, site = site, onSignIn = onSignIn)
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.site_content_on_device, site.title),
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TagDisplaySettings(tagDisplay, updateTags)
                    ListItem(
                        content = { Text(stringResource(R.string.safe)) },
                        supportingContent = { Text(stringResource(R.string.safe_hint)) },
                        trailingContent = { Switch(safeOnly, onCheckedChange = null) },
                        modifier = Modifier.toggleable(safeOnly, role = Role.Switch) {
                            if (it) setSafeOnly(true) else confirm = true
                        },
                    )
                }
                SettingsSection.Media -> {
                    MediaQualitySettings(mediaPreferences, updateMediaPreferences)
                    HorizontalDivider()
                    DownloadSettings(
                        preferences = downloadPreferences,
                        onUpdate = onUpdateDownloadPreferences,
                    )
                }
                SettingsSection.General -> {
                    Text(stringResource(R.string.language), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    LanguageOptions()
                    HorizontalDivider()
                    ListItem(
                        content = { Text(stringResource(R.string.update_check_on_startup)) },
                        supportingContent = { Text(stringResource(R.string.update_check_on_startup_hint)) },
                        trailingContent = { Switch(checkOnStartup, onCheckedChange = null) },
                        modifier = Modifier.toggleable(checkOnStartup, role = Role.Switch, onValueChange = setCheckOnStartup),
                    )
                    ListItem(
                        content = { Text(stringResource(R.string.about)) },
                        supportingContent = { Text(stringResource(R.string.about_hint)) },
                        modifier = Modifier.clickable(onClick = about),
                    )
                    HorizontalDivider()
                    backupActions()
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.history),
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    HistorySettings(
                        site = site,
                        posts = historyPosts,
                        hasEntries = hasHistory,
                        recordingEnabled = recordBrowsingHistory,
                        onToggleRecording = setRecordBrowsingHistory,
                        onRemove = onRemoveHistory,
                        onClear = onClearBrowsingHistory,
                    )
                }
                SettingsSection.Account, SettingsSection.Gallery -> Unit
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.confirm_title, site.title)) },
        text = { Text(stringResource(R.string.confirm_text)) },
        confirmButton = {
            TextButton({ confirm = false; setSafeOnly(false) }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun AccountCredentials(
    account: AccountUiState,
    loginOnly: Boolean,
    login: (String, String) -> Unit,
    logout: () -> Unit,
    site: Site,
    profile: @Composable () -> Unit,
) {
    if (account.signedIn && !loginOnly) {
        ListItem(content = { Text(account.username) }, trailingContent = {
            OutlinedButton(logout, shape = appFullShape()) { Text(stringResource(R.string.sign_out)) }
        })
        profile()
    } else {
        SignInForm(account, login, site)
    }
}

@Composable
private fun SignInForm(account: AccountUiState, login: (String, String) -> Unit, site: Site) {
    var name by rememberSaveable { mutableStateOf("") }
    val secret = remember { TextFieldState() }
    val uri = LocalUriHandler.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.account_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !account.busy,
            label = { Text(stringResource(R.string.username)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false))
        OutlinedSecureTextField(
            state = secret,
            modifier = Modifier.fillMaxWidth(),
            enabled = !account.busy,
            label = { Text(stringResource(R.string.api_key)) },
            textObfuscationMode = TextObfuscationMode.Hidden,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            onKeyboardAction = { if (!account.busy) login(name, secret.text.toString()) },
        )
        account.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Button({ login(name, secret.text.toString()) }, Modifier.fillMaxWidth(), enabled = !account.busy, shape = appFullShape()) {
            if (account.busy) ExpressiveLoadingIndicator(Modifier.size(20.dp), color = LocalContentColor.current)
            else Text(stringResource(R.string.sign_in))
        }
        TextButton({ uri.openUri(site.apiKeyHelp) }) { Text(stringResource(R.string.key_help)) }
    }
}

@Composable
private fun ThemeSetting(
    themeMode: Int,
    onSelect: (Int) -> Unit,
) {
    val options = listOf(
        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to stringResource(R.string.system),
        AppCompatDelegate.MODE_NIGHT_NO to stringResource(R.string.theme_light),
        AppCompatDelegate.MODE_NIGHT_YES to stringResource(R.string.theme_dark),
    )
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.theme),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        ToggleButtonGroup(
            options = options,
            selected = themeMode,
            onSelect = onSelect,
        )
    }
}


@Composable
private fun ThemePaletteSetting(
    demoTheme: String,
    onSelect: (String) -> Unit,
) {
    val dark = isSystemInDarkTheme()
    var show by remember { mutableStateOf(false) }
    val current = DemoTheme.entries.firstOrNull { it.name == demoTheme } ?: DemoTheme.E621
    Row(
        modifier = Modifier.fillMaxWidth().clickable { show = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.demo_theme), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.demo_theme_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = stringResource(current.label),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(max = 128.dp),
        )
    }
    if (show) AlertDialog(
        onDismissRequest = { show = false },
        title = { Text(stringResource(R.string.demo_theme)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (theme in DemoTheme.entries) {
                    val colors = paletteFor(theme, dark)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(theme == current, role = Role.RadioButton) {
                        show = false
                        onSelect(theme.name)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(theme == current, onClick = null)
                        Text(stringResource(theme.label), Modifier.weight(1f).padding(horizontal = 12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Spacer(Modifier.size(16.dp).background(colors.primary, CircleShape))
                            Spacer(Modifier.size(16.dp).background(colors.secondary, CircleShape))
                            Spacer(Modifier.size(16.dp).background(colors.tertiary, CircleShape))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ show = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CornerRadiusSetting(scale: Float, onCommit: (Float) -> Unit) {
    var preview by remember(scale) { mutableFloatStateOf(scale) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.corner_radius),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(R.string.corner_radius_value, (preview * 100f).roundToInt()),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        val sliderState = rememberSliderState(
            value = preview,
            steps = 14,
            trackRange = MIN_CORNER_RADIUS_SCALE..MAX_CORNER_RADIUS_SCALE,
        )
        LaunchedEffect(scale) {
            preview = scale
            if (sliderState.value != scale) sliderState.value = scale
        }
        Slider(
            state = sliderState,
            onValueChange = {
                sliderState.value = it
                preview = it
            },
            onValueChangeFinished = { onCommit(preview) },
        )
        Text(
            stringResource(R.string.corner_radius_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BottomBarBlurSetting(
    blurEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val enabled = blurEnabled && supported
    ListItem(
        content = { Text(stringResource(R.string.bottom_bar_blur)) },
        supportingContent = {
            Text(stringResource(if (supported) R.string.bottom_bar_blur_hint else R.string.bottom_bar_blur_unsupported))
        },
        trailingContent = { Switch(enabled, onCheckedChange = null, enabled = supported) },
        modifier = Modifier.toggleable(value = enabled, enabled = supported, role = Role.Switch) {
            onToggle(it)
            (context as? Activity)?.recreate()
        },
    )
}

@Composable
private fun AppearanceSwitch(
    @StringRes title: Int,
    @StringRes hint: Int,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    ListItem(
        content = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(hint)) },
        trailingContent = { Switch(enabled, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle),
    )
}

@Composable
private fun LanguageOptions() {
    val current = AppCompatDelegate.getApplicationLocales()[0]?.language.orEmpty()
    Column(Modifier.selectableGroup()) {
        for ((tag, label) in listOf("" to stringResource(R.string.system), "zh-Hans" to "简体中文", "en" to "English")) {
            val selected = tag.substringBefore('-') == current
            ListItem(
                content = { Text(label) },
                leadingContent = { RadioButton(selected, onClick = null) },
                modifier = Modifier.selectable(selected, role = Role.RadioButton) {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                },
            )
        }
    }
}
