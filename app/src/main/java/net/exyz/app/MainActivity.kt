package net.exyz.app

import android.app.Application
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreResult
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.SettingsLoadState
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import net.exyz.app.ui.about.SiteConsent
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.account.BackupRestoreFeedback
import net.exyz.app.ui.account.BackupRestoreHost
import net.exyz.app.ui.account.BackupRestoreViewModel
import net.exyz.app.ui.account.BackupSettingsSection
import net.exyz.app.ui.account.SafBackupDocuments
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.ExyzTheme

class MainActivity : AppCompatActivity() {
    private val gallery by viewModels<GallerySession>()
    private val updates by viewModels<AppUpdateViewModel>()
    private val backup by viewModels<BackupRestoreViewModel> {
        val app = application
        val session = gallery
        val updateModel = updates
        viewModelFactory {
            initializer {
                BackupRestoreViewModel(
                    BackupRestoreCoordinator(LiveBackupStore(app)),
                    SafBackupDocuments(app.contentResolver),
                ) { result ->
                    session.refreshAfterBackup(result)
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
        val store = SettingsRepository.get(this)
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
                        SiteConsent(site, exitOnDecline = exit, decline = {
                            if (exit) finish() else store.setActiveSite(Site.DEFAULT)
                        })
                    } else {
                        SiteTransition(site) { displayedSite ->
                            val model = remember(displayedSite) { gallery.forSite(application, displayedSite) }
                            GalleryApp(model, updates, backupActions = { BackupSettingsSection(backup) }) { target ->
                                if (displayedSite == site && target != site) {
                                    if (settings.siteRevisions[target.origin] == target.revision) {
                                        gallery.clear()
                                        store.setActiveSite(target)
                                    } else pending = target
                                }
                            }
                        }
                        pending?.let { target ->
                            Dialog(onDismissRequest = { pending = null }, properties = DialogProperties(
                                usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false,
                            )) {
                                SiteConsent(target, decline = { pending = null }) {
                                    pending = null
                                    gallery.clear()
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

/** Retains only the current site's view model across configuration changes. */
class GallerySession : ViewModel() {
    private val store = ViewModelStore()
    private var active: Site? = null
    private var activeModel: GalleryViewModel? = null

    internal fun forSite(application: Application, site: Site): GalleryViewModel {
        if (active != site) {
            clear()
            active = site
        }
        return ViewModelProvider.create(store, viewModelFactory {
            initializer { GalleryViewModel(application, site) }
        })[GalleryViewModel::class].also { activeModel = it }
    }

    internal fun refreshAfterBackup(result: BackupRestoreResult) {
        activeModel?.refreshAfterBackup(result)
    }

    internal fun clear() {
        store.clear()
        active = null
        activeModel = null
    }

    override fun onCleared() = clear()
}
