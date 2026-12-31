package net.exyz.app.ui.account

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import kotlin.math.roundToInt
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.MAX_CORNER_RADIUS_SCALE
import net.exyz.app.model.MIN_CORNER_RADIUS_SCALE
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.TagDisplay
import net.exyz.app.state.AccountUiState
import net.exyz.app.state.PreferenceController
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.history.HistorySettings
import net.exyz.app.ui.theme.DemoTheme
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.ui.theme.paletteFor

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
                    ThemePaletteSetting(demoTheme, themeMode, onSetDemoTheme)
                    NavigationSettings(
                        showBottomBar, onSetShowBottomBar, bottomBarShowLabels, onSetBottomBarShowLabels,
                        bottomBarBlur, onSetBottomBarBlur, predictiveBackAnimation, onSetPredictiveBackAnimation,
                    )
                    HorizontalDivider()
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
    val title = stringResource(R.string.theme)
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        // Each segment must fit even when selected (6 dp each side, 18 dp icon and 8 dp gap).
        val widest = options.maxOf { (_, label) -> measurer.measure(label, style, softWrap = false).size.width }
        val segmentWidth = (constraints.maxWidth - with(LocalDensity.current) { 32.dp.roundToPx() }) / options.size
        if (widest + with(LocalDensity.current) { 38.dp.roundToPx() } <= segmentWidth) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                ToggleButtonGroup(options, themeMode, onSelect, maxGroupWidth = availableWidth)
            }
        } else {
            var show by rememberSaveable { mutableStateOf(false) }
            val current = options.firstOrNull { it.first == themeMode } ?: options.first()
            ListItem(
                content = { Text(title) },
                supportingContent = { Text(current.second) },
                trailingContent = { Icon(Icons.Filled.ArrowDropDown, null) },
                modifier = Modifier.clickable(role = Role.Button) { show = true },
            )
            if (show) AlertDialog(
                onDismissRequest = { show = false },
                title = { Text(title) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                        for ((mode, label) in options) {
                            val selected = mode == current.first
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .selectable(selected, role = Role.RadioButton) {
                                        show = false
                                        onSelect(mode)
                                    }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected, onClick = null)
                                Text(label)
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ show = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

@Composable
private fun ThemePaletteSetting(
    demoTheme: String,
    themeMode: Int,
    onSelect: (String) -> Unit,
) {
    val dark = when (themeMode) {
        AppCompatDelegate.MODE_NIGHT_YES -> true
        AppCompatDelegate.MODE_NIGHT_NO -> false
        else -> isSystemInDarkTheme()
    }
    val current = DemoTheme.entries.firstOrNull { it.name == demoTheme } ?: DemoTheme.E621
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.demo_theme), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Text(stringResource(current.label), style = MaterialTheme.typography.bodyLarge)
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            for (theme in DemoTheme.entries) {
                val name = stringResource(theme.label)
                val selected = theme == current
                val colors = paletteFor(theme, dark)
                Box(
                    Modifier.size(48.dp).selectable(selected, role = Role.RadioButton) { onSelect(theme.name) }
                        .semantics { contentDescription = name },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Spacer(Modifier.fillMaxSize().border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                    Row(Modifier.size(40.dp).clip(CircleShape)) {
                        Spacer(Modifier.weight(1f).fillMaxHeight().background(colors.primary))
                        Spacer(Modifier.weight(1f).fillMaxHeight().background(colors.tertiary))
                    }
                    if (selected) Icon(
                        Icons.Filled.Check, null,
                        Modifier.size(24.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CornerRadiusSetting(scale: Float, onCommit: (Float) -> Unit) {
    val title = stringResource(R.string.corner_radius)
    val sliderState = rememberSliderState(
        value = scale,
        steps = 14,
        trackRange = MIN_CORNER_RADIUS_SCALE..MAX_CORNER_RADIUS_SCALE,
    )
    LaunchedEffect(scale) { sliderState.value = scale }
    val percent = stringResource(R.string.corner_radius_value, (sliderState.value * 100f).roundToInt())
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                percent,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Slider(
            state = sliderState,
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = percent
            },
            onValueChange = { sliderState.value = it },
            onValueChangeFinished = { onCommit(sliderState.value) },
        )
        Text(
            stringResource(R.string.corner_radius_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun NavigationSettings(
    showBottomBar: Boolean, onSetShowBottomBar: (Boolean) -> Unit,
    showLabels: Boolean, onSetShowLabels: (Boolean) -> Unit,
    blur: Boolean, onSetBlur: (Boolean) -> Unit,
    predictiveBack: Boolean, onSetPredictiveBack: (Boolean) -> Unit,
    sdk: Int = Build.VERSION.SDK_INT,
) {
    val activity = LocalActivity.current
    val canBlur = sdk >= Build.VERSION_CODES.S
    val canPreview = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    Text(
        stringResource(R.string.navigation_and_gestures),
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    AppearanceSwitch(R.string.bottom_bar_visible, R.string.bottom_bar_visible_hint, showBottomBar, onSetShowBottomBar)
    AppearanceSwitch(R.string.bottom_bar_labels, R.string.bottom_bar_labels_hint, showLabels, onSetShowLabels)
    AppearanceSwitch(
        R.string.bottom_bar_blur,
        if (canBlur) R.string.bottom_bar_blur_hint else R.string.bottom_bar_blur_unsupported,
        blur, onToggle = {
            onSetBlur(it)
            activity?.recreate()
        }, supported = canBlur,
    )
    AppearanceSwitch(
        R.string.predictive_back_animation,
        if (canPreview) R.string.predictive_back_animation_hint else R.string.predictive_back_unsupported,
        predictiveBack, onSetPredictiveBack, supported = canPreview,
    )
}

@Composable
private fun AppearanceSwitch(
    @StringRes title: Int,
    @StringRes hint: Int,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
    supported: Boolean = true,
) {
    val active = checked && supported
    ListItem(
        content = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(hint)) },
        trailingContent = { Switch(active, onCheckedChange = null, enabled = supported) },
        modifier = Modifier.toggleable(active, enabled = supported, role = Role.Switch, onValueChange = onToggle),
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
