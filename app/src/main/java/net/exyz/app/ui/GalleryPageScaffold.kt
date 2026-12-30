package net.exyz.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.PopularScale
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.SettingsSection
import net.exyz.app.ui.gallery.galleryPage
import net.exyz.app.ui.navigation.CompactGalleryTopBar
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.GalleryTopBar
import net.exyz.app.ui.navigation.hint
import net.exyz.app.ui.theme.ExyzMotion

internal class DisplayControls(
    private val settingsStore: SettingsRepository,
    private val page: GalleryPage?,
    private val displays: GalleryDisplayState,
) {
    val display = page?.let(displays::forPage) ?: displays.global
    val useGlobal = page?.let(displays::usesGlobal) ?: true

    fun update(updated: GalleryDisplaySettings) {
        if (page == null) return
        val normalized = updated.normalized()
        if (useGlobal) settingsStore.edit { it.copy(galleryDisplay = normalized) }
        else settingsStore.edit { s ->
            val entry = GalleryPageDisplay(useGlobal = false, custom = normalized)
            s.copy(galleryPageDisplays = s.galleryPageDisplays + (page to entry))
        }
    }

    fun setUseGlobal(enabled: Boolean) {
        if (page == null) return
        settingsStore.edit { s ->
            val current = displays.entry(page)
            val entry = if (enabled) current.copy(useGlobal = true)
                else current.copy(useGlobal = false, custom = current.custom ?: display)
            val next = if (entry == GalleryPageDisplay()) s.galleryPageDisplays - page
                else s.galleryPageDisplays + (page to entry)
            s.copy(galleryPageDisplays = next)
        }
    }
}

@Composable
internal fun SettingsRepository.displayControls(target: Destination): DisplayControls {
    val settings by this.settings.collectAsStateWithLifecycle()
    return remember(this, target, settings.galleryDisplay, settings.galleryPageDisplays) {
        DisplayControls(this, target.galleryPage, GalleryDisplayState(settings.galleryDisplay, settings.galleryPageDisplays))
    }
}

@Composable
internal fun GalleryPageScaffold(
    target: Destination,
    chrome: GalleryChrome,
    controls: DisplayControls,
    hint: Int = target.hint(SortMode.NEWEST, PopularScale.DAY),
    refresh: (() -> Unit)? = null,
    today: (() -> Unit)? = null,
    manageSubscriptions: (() -> Unit)? = null,
    markSubscriptionsRead: (() -> Unit)? = null,
    bookmarksPools: Boolean = false,
    section: SettingsSection? = null,
    settingsPage: GalleryPage? = null,
    closeSection: () -> Unit = {},
    snacks: SnackbarHostState = chrome.snacks,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hideableHeader = target == Destination.Browse || target == Destination.Popular
    val barOnPage = chrome.reserveBottomBar && target != Destination.Account &&
        target != Destination.Downloads && target != Destination.Login
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { key(snacks) { SnackbarHost(snacks) } },
        topBar = {
            if (hideableHeader) {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                    Spacer(Modifier.fillMaxWidth().statusBarsPadding())
                    AnimatedVisibility(
                        visible = !controls.display.autoHideHeader || !chrome.bottomBarHidden,
                        enter = expandVertically(
                            tween(180, easing = ExyzMotion.EmphasizedDecelerate),
                            expandFrom = Alignment.Top,
                        ) + fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
                        exit = shrinkVertically(
                            tween(140, easing = ExyzMotion.EmphasizedAccelerate),
                            shrinkTowards = Alignment.Top,
                        ) + fadeOut(tween(140, easing = ExyzMotion.EmphasizedAccelerate)),
                    ) {
                        CompactGalleryTopBar(
                            destination = target,
                            hint = hint,
                            openDrawer = chrome.openMenu,
                            showMenu = !chrome.layout.useNavigationRail,
                            today = today,
                            refresh = refresh,
                            manageSubscriptions = manageSubscriptions,
                            markSubscriptionsRead = markSubscriptionsRead,
                            display = controls.display,
                            useGlobal = controls.useGlobal,
                            updateDisplay = controls::update,
                            updateUseGlobal = controls::setUseGlobal,
                        )
                    }
                }
            } else {
                GalleryTopBar(
                    destination = target,
                    hint = hint,
                    openDrawer = chrome.openMenu,
                    showMenu = !chrome.layout.useNavigationRail,
                    section = section,
                    settingsPage = settingsPage,
                    closeSection = closeSection,
                    today = today,
                    refresh = refresh,
                    manageSubscriptions = manageSubscriptions,
                    markSubscriptionsRead = markSubscriptionsRead,
                    display = controls.display,
                    useGlobal = controls.useGlobal,
                    updateDisplay = controls::update,
                    updateUseGlobal = controls::setUseGlobal,
                    bookmarksPools = bookmarksPools,
                )
            }
        },
    ) { padding ->
        val direction = LocalLayoutDirection.current
        val contentModifier = Modifier.padding(
            start = padding.calculateStartPadding(direction),
            top = padding.calculateTopPadding(),
            end = padding.calculateEndPadding(direction),
            bottom = if (barOnPage) 0.dp else padding.calculateBottomPadding(),
        )
        Column(contentModifier.consumeWindowInsets(padding).fillMaxSize(), content = content)
    }
}
