package net.exyz.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.app.Activity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.exyz.app.data.SettingsLoadState
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.model.Site
import net.exyz.app.ui.about.SiteConsent
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.UpdateInstallHost
import java.io.File
import java.lang.ref.WeakReference
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.account.BackupRestoreFeedback
import net.exyz.app.ui.account.BackupRestoreHost
import net.exyz.app.ui.account.BackupRestoreViewModel
import net.exyz.app.ui.account.BackupSettingsSection
import net.exyz.app.ui.account.SafBackupDocuments
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.ExyzTheme

class MainActivity : AppCompatActivity() {
    private val container: AppContainer get() = (application as ExyzApp).appContainer

    private val siteSessionHost by viewModels<SiteSessionHost<SiteSessionContainer>> {
        val appContainer = container
        viewModelFactory {
            initializer {
                SiteSessionHost(
                    createSession = appContainer::createSiteSession,
                    releaseSession = SiteSessionContainer::release,
                )
            }
        }
    }

    private val updates by viewModels<AppUpdateViewModel> {
        val appContainer = container
        viewModelFactory {
            initializer {
                AppUpdateViewModel(
                    store = appContainer.settingsRepository,
                    releaseGateway = appContainer.releaseGateway,
                    downloader = appContainer.appUpdateDownloader,
                    inspector = appContainer.apkInspector,
                    installer = appContainer.updateInstaller,
                )
            }
        }
    }

    private val updateInstallHost: UpdateInstallHost by lazy {
        val activityRef = WeakReference<Activity>(this)
        val installer = container.updateInstaller
        object : UpdateInstallHost {
            override fun canRequestPackageInstalls(): Boolean = installer.canRequestPackageInstalls()
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                val activity = activityRef.get() ?: return UpdateLaunchResult.Unavailable
                return installer.openUnknownAppSourcesSettings(activity)
            }
            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                val activity = activityRef.get() ?: return UpdateLaunchResult.Unavailable
                return installer.launchInstaller(activity, apkFile)
            }
        }
    }

    private val backup by viewModels<BackupRestoreViewModel> {
        val app = application
        val appContainer = container
        val host = siteSessionHost
        val updateModel = updates
        viewModelFactory {
            initializer {
                BackupRestoreViewModel(
                    appContainer.backupCoordinator,
                    SafBackupDocuments(app.contentResolver),
                ) { result ->
                    host.currentSite()?.let { activeSite ->
                        val restored = result.sites[activeSite]
                        if (restored != null) {
                            host.sessionFor(activeSite).session.refreshAfterBackup(
                                restoredCredentials = restored.credentials,
                                restoredSavedSearches = restored.savedSearches,
                            )
                        }
                    }
                    result.settings?.let {
                        if (!it.checkUpdatesOnStartup) updateModel.dismissStartupNotice()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appContainer = container
        val store = appContainer.settingsRepository
        lifecycleScope.launch(Dispatchers.IO) {
            val targetTag = store.readUpdateCheckState().pendingInstallTag
            appContainer.appUpdateDownloader.cleanupStaleFiles(targetTagName = targetTag)
        }
        splashScreen.setKeepOnScreenCondition { store.settingsState.value is SettingsLoadState.Loading }
        setContent {
            val loadState by store.settingsState.collectAsStateWithLifecycle()
            val settings = (loadState as? SettingsLoadState.Ready)?.settings ?: return@setContent
            val site = settings.activeSite
            var pending by rememberSaveable(site) { mutableStateOf<Site?>(null) }
            ExyzTheme(
                cornerScale = settings.cornerRadiusScale,
                demoTheme = settings.demoTheme,
                themeMode = settings.themeMode,
            ) {
                Box(Modifier.fillMaxSize()) {
                    if (settings.siteRevisions[site.origin] != site.revision) {
                        val exit = site == Site.DEFAULT
                        SiteConsent(
                            site = site,
                            accepted = false,
                            onAccept = { store.acceptSite(site.origin, site.revision) },
                            exitOnDecline = exit,
                            decline = {
                                if (exit) finish() else store.setActiveSite(Site.DEFAULT)
                            },
                        )
                    } else {
                        SiteTransition(site) { displayedSite ->
                            val siteOwner = remember(displayedSite) {
                                siteSessionHost.viewModelStoreOwnerFor(displayedSite)
                            }
                            CompositionLocalProvider(LocalViewModelStoreOwner provides siteOwner) {
                                val session = remember(displayedSite) {
                                    siteSessionHost.sessionFor(displayedSite)
                                }
                                GalleryApp(
                                    site = displayedSite,
                                    session = session,
                                    settingsStore = appContainer.settingsRepository,
                                    database = appContainer.database,
                                    downloads = appContainer.downloadCoordinator,
                                    updates = updates,
                                    backupActions = { BackupSettingsSection(backup) },
                                ) { target ->
                                    if (displayedSite == site && target != site) {
                                        if (settings.siteRevisions[target.origin] == target.revision) {
                                            siteSessionHost.clear()
                                            store.setActiveSite(target)
                                        } else pending = target
                                    }
                                }
                            }
                        }
                        pending?.let { target ->
                            Dialog(onDismissRequest = { pending = null }, properties = DialogProperties(
                                usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false,
                            )) {
                                SiteConsent(
                                    site = target,
                                    accepted = settings.siteRevisions[target.origin] == target.revision,
                                    onAccept = { store.acceptSite(target.origin, target.revision) },
                                    decline = { pending = null },
                                ) {
                                    pending = null
                                    siteSessionHost.clear()
                                    store.setActiveSite(target)
                                }
                            }
                        }
                    }
                    BackupRestoreHost(backup)
                    BackupRestoreFeedback(backup, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updates.attachInstallHost(updateInstallHost)
        updates.onHostResumed()
    }

    override fun onPause() {
        updates.detachInstallHost(updateInstallHost)
        super.onPause()
    }
}

/** Fade through the theme surface so two site sessions are never composed together. */
@Composable
private fun SiteTransition(target: Site, content: @Composable (Site) -> Unit) {
    var displayed by remember { mutableStateOf(target) }
    var direction by remember { mutableFloatStateOf(1f) }
    val visibility = remember { Animatable(1f) }
    val layoutDirection = LocalLayoutDirection.current
    LaunchedEffect(target) {
        if (target != displayed) {
            direction = if (target.ordinal > displayed.ordinal) 1f else -1f
            visibility.animateTo(0f, tween(120, easing = ExyzMotion.EmphasizedAccelerate))
            displayed = target
        }
        if (visibility.value < 1f) {
            visibility.animateTo(1f, tween(280, easing = ExyzMotion.EmphasizedDecelerate))
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val remaining = 1f - visibility.value
            val axis = if (layoutDirection == LayoutDirection.Ltr) direction else -direction
            translationX = axis * remaining * if (displayed == target) 32.dp.toPx() else -20.dp.toPx()
            scaleX = 1f - 0.035f * remaining
            scaleY = scaleX
            alpha = visibility.value
        }) {
            key(displayed.id) { content(displayed) }
        }
    }
}

