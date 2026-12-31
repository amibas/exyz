package net.exyz.app.ui.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.blockUnverifiedStorage
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UnconfirmedCredentialCommit
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.normalizeCornerRadiusScale
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.userMessage
import net.exyz.app.ui.history.rememberHistoryPosts
import net.exyz.app.ui.navigation.AppNavigator

@Composable
internal fun AccountRoute(
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    updates: AppUpdateViewModel,
    libraryVm: LibraryViewModel,
    favoritesVm: FavoritesViewModel,
    navigator: AppNavigator,
    scope: CoroutineScope,
    signIn: Boolean,
    section: SettingsSection?,
    settingsPage: GalleryPage?,
    backupActions: @Composable () -> Unit,
) {
    val site = session.site
    val siteSession = session.session
    val account by siteSession.account.collectAsStateWithLifecycle()
    val safeOnly by siteSession.safeOnly.collectAsStateWithLifecycle()
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val displays = remember(appSettings) {
        GalleryDisplayState(appSettings.galleryDisplay, appSettings.galleryPageDisplays)
    }
    val browsingHistory by libraryVm.browsingHistory.collectAsStateWithLifecycle()
    val historyPosts = rememberHistoryPosts(libraryVm, favoritesVm)

    AccountScreen(
        account = account,
        safeOnly = safeOnly,
        loginOnly = signIn,
        section = section,
        openSection = { next ->
            if (next == null) navigator.pop() else navigator.openSettings(next)
        },
        login = { rawUser, rawKey ->
            val username = rawUser.trim()
            val key = rawKey.trim()
            if (username.isEmpty() || key.isEmpty()) {
                siteSession.account.value = siteSession.account.value.copy(error = R.string.missing_login)
            } else {
                val loginEpoch = siteSession.epoch.get()
                siteSession.account.value = siteSession.account.value.copy(busy = true, error = null)
                scope.launch {
                    try {
                        siteSession.signIn(username, key) { save(session.credentialStore, it) }
                    } catch (_: UnconfirmedCredentialCommit) {
                        siteSession.blockUnverifiedStorage(settingsStore, session.credentialStore::loadForBackup)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (loginEpoch != siteSession.epoch.get()) return@launch
                        siteSession.account.value = siteSession.account.value.copy(
                            busy = false,
                            error = userMessage(e),
                        )
                    }
                }
            }
        },
        logout = {
            val logoutEpoch = siteSession.epoch.get()
            scope.launch {
                try {
                    siteSession.signOut(logoutEpoch) { clear(session.credentialStore) }
                } catch (_: UnconfirmedCredentialCommit) {
                    siteSession.blockUnverifiedStorage(settingsStore, session.credentialStore::loadForBackup)
                }
            }
        },
        setSafeOnly = { enabled ->
            settingsStore.edit { s -> s.updateContent(site) { it.copy(safeOnly = enabled) } }
            siteSession.safeOnly.value = enabled
        },
        tagDisplay = appSettings.contentFor(site).tagDisplay,
        updateTags = { display ->
            settingsStore.edit { s -> s.updateContent(site) { it.copy(tagDisplay = display) } }
        },
        mediaPreferences = appSettings.mediaPreferences,
        updateMediaPreferences = { prefs ->
            settingsStore.edit { it.copy(mediaPreferences = prefs) }
        },
        downloadPreferences = appSettings.downloadPreferences,
        onUpdateDownloadPreferences = { next -> scope.launch(Dispatchers.IO) { downloads.updateSettings(next) } },
        themeMode = appSettings.themeMode,
        onSetThemeMode = settingsStore::setThemeMode,
        demoTheme = appSettings.demoTheme,
        onSetDemoTheme = settingsStore::setDemoTheme,
        bottomBarBlur = appSettings.bottomBarBlur,
        onSetBottomBarBlur = settingsStore::setBottomBarBlur,
        showBottomBar = appSettings.showBottomBar,
        onSetShowBottomBar = settingsStore::setShowBottomBar,
        bottomBarShowLabels = appSettings.bottomBarShowLabels,
        onSetBottomBarShowLabels = settingsStore::setBottomBarShowLabels,
        predictiveBackAnimation = appSettings.predictiveBackAnimation,
        onSetPredictiveBackAnimation = settingsStore::setPredictiveBackAnimation,
        cornerRadiusScale = appSettings.cornerRadiusScale,
        persistCornerRadiusScale = { scale -> settingsStore.setCornerRadiusScale(normalizeCornerRadiusScale(scale)) },
        preferences = siteSession.preferences,
        galleryDisplays = displays,
        galleryPage = settingsPage,
        openGalleryPage = { next ->
            if (next == null) navigator.pop() else navigator.openGalleryDisplaySettings(next)
        },
        updateGlobalGalleryDisplay = { display -> settingsStore.edit { it.copy(galleryDisplay = display.normalized()) } },
        saveGalleryPageDisplay = { page, global, entry ->
            val normalizedGlobal = global.normalized()
            val normalizedEntry = entry.copy(custom = entry.custom?.normalized()).let {
                if (!it.useGlobal && it.custom == null) it.copy(custom = normalizedGlobal) else it
            }
            settingsStore.edit { settings ->
                val pageDisplays = if (normalizedEntry == GalleryPageDisplay()) {
                    settings.galleryPageDisplays - page
                } else {
                    settings.galleryPageDisplays + (page to normalizedEntry)
                }
                settings.copy(galleryDisplay = normalizedGlobal, galleryPageDisplays = pageDisplays)
            }
        },
        checkOnStartup = appSettings.checkUpdatesOnStartup,
        setCheckOnStartup = updates::setCheckOnStartup,
        about = { navigator.openAbout() },
        site = site,
        recordBrowsingHistory = appSettings.recordBrowsingHistory,
        setRecordBrowsingHistory = libraryVm::setRecordBrowsingHistory,
        historyPosts = historyPosts,
        hasHistory = browsingHistory.isNotEmpty(),
        onRemoveHistory = libraryVm::removeBrowsingHistory,
        onClearBrowsingHistory = libraryVm::clearBrowsingHistory,
        backupActions = backupActions,
        onSignIn = navigator::openLogin,
    )
}
