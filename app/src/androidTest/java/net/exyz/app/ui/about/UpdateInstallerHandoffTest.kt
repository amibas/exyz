package net.exyz.app.ui.about

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.APK_MIME_TYPE
import net.exyz.app.data.AndroidUpdateInstaller
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateFileProvider
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.state.UpdateFailureReason
import net.exyz.app.state.UpdateInstallHost
import net.exyz.app.state.UpdateStatus
import net.exyz.app.state.AppUpdateViewModel
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class UpdateInstallerHandoffTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private val isPoliteLiveRegion =
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private class RecordingActivity(
        private val onStart: (Intent) -> Unit = {},
    ) : Activity() {
        var capturedIntent: Intent? = null
        var startCalls = 0

        override fun startActivity(intent: Intent) {
            startCalls++
            capturedIntent = intent
            onStart(intent)
        }
    }

    private fun createCacheApk(name: String, bytes: ByteArray = ByteArray(64) { it.toByte() }): File =
        File(context.cacheDir, "updates/$name").apply {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }

    @Test
    fun launchInstallerUsesDedicatedProviderApkMimeAndReadOnlyGrant() {
        val payload = ByteArray(128) { (it * 3).toByte() }
        val apkFile = createCacheApk("intent-check.apk", payload)
        val authority = "${context.packageName}.updates"
        val providerInfo = context.packageManager.resolveContentProvider(authority, 0)
        assertNotNull(providerInfo)
        assertEquals(UpdateFileProvider::class.java.name, providerInfo!!.name)
        assertFalse(providerInfo.exported)
        assertTrue(providerInfo.grantUriPermissions)

        val installer = AndroidUpdateInstaller(context)
        val recorder = AtomicReference<RecordingActivity>()
        val result = AtomicReference<UpdateLaunchResult>()
        val cache = AppUpdateDownloader(OkHttpClient(), context.cacheDir, ApkInspector({ null }, { null }))
        val dispatched = AtomicReference<File>()
        try {
            runBlocking {
                withContext(Dispatchers.Main.immediate) {
                    val activity = RecordingActivity()
                    recorder.set(activity)
                    result.set(cache.withInstallerFile(apkFile) { snapshot ->
                        dispatched.set(snapshot)
                        installer.launchInstaller(activity, snapshot)
                    })
                }
            }

            assertEquals(UpdateLaunchResult.Launched, result.get())
            val activity = recorder.get()
            assertEquals(1, activity.startCalls)
            val intent = checkNotNull(activity.capturedIntent)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(APK_MIME_TYPE, intent.type)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val forbiddenFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK
            assertEquals(0, intent.flags and forbiddenFlags)

            val uri = checkNotNull(intent.data)
            assertEquals("content", uri.scheme)
            assertEquals(authority, uri.authority)
            assertEquals(dispatched.get().name, uri.lastPathSegment)
            assertEquals(APK_MIME_TYPE, context.contentResolver.getType(uri))
            val replacement = createCacheApk("intent-check-replacement.apk", "replacement".toByteArray())
            val readBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            replacement.delete()
            assertArrayEquals(payload, readBytes)
            context.contentResolver.openFileDescriptor(uri, "r").use { fd ->
                assertNotNull(fd)
            }
            assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri == uri })
        } finally {
            dispatched.get()?.delete()
            apkFile.delete()
        }
    }

    @Test
    fun launchInstallerRejectsOutsideRootHandlerErrorsAndDestroyedActivity() {
        val outsideApk = File(context.cacheDir, "outside-updates.apk").apply {
            writeBytes(ByteArray(16) { 1 })
        }
        val validApk = createCacheApk("error-check.apk")
        val installer = AndroidUpdateInstaller(context)
        try {
            instrumentation.runOnMainSync {
                val outsideRecorder = RecordingActivity()
                assertEquals(UpdateLaunchResult.Unavailable, installer.launchInstaller(outsideRecorder, outsideApk))
                assertEquals(0, outsideRecorder.startCalls)

                val missingHandler = RecordingActivity { throw ActivityNotFoundException("no installer") }
                assertEquals(UpdateLaunchResult.Unavailable, installer.launchInstaller(missingHandler, validApk))
                assertEquals(1, missingHandler.startCalls)

                val deniedHandler = RecordingActivity { throw SecurityException("denied") }
                assertEquals(UpdateLaunchResult.Unavailable, installer.launchInstaller(deniedHandler, validApk))
                assertEquals(1, deniedHandler.startCalls)
            }

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                var destroyedActivity: ComponentActivity? = null
                scenario.onActivity { destroyedActivity = it }
                scenario.moveToState(Lifecycle.State.DESTROYED)
                assertEquals(
                    UpdateLaunchResult.Unavailable,
                    installer.launchInstaller(checkNotNull(destroyedActivity), validApk),
                )
            }
        } finally {
            outsideApk.delete()
            validApk.delete()
        }
    }

    @Test
    fun activityLifecycleLossDuringVerificationBlocksLaunchUntilExplicitRetry() = runBlocking<Unit> {
        val release = sampleRelease(tag = "v2.6.0", name = "Lifecycle Release")
        val apkFile = createCacheApk("Exyz-v2.6.0.apk")
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        val store = SettingsRepository(TestPreferencesDataStore(), scope)
        val actions = SupervisorJob(job)
        val verifying = CompletableDeferred<Unit>()
        val verifyGate = CompletableDeferred<Unit>()
        val paused = CompletableDeferred<Unit>()
        val reattached = CompletableDeferred<Unit>()
        var blockVerification = false
        val settings = AtomicInteger()
        val installerLaunches = AtomicInteger()
        val host = object : UpdateInstallHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                settings.incrementAndGet()
                return UpdateLaunchResult.Unavailable
            }
            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                installerLaunches.incrementAndGet()
                return UpdateLaunchResult.Launched
            }
        }
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag-26", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apkFile) },
            verifyCachedApk = { file, _, _, _ ->
                if (blockVerification) {
                    verifying.complete(Unit)
                    verifyGate.await()
                }
                file.isFile
            },
            canRequestPackageInstalls = { true },
            installedVersion = "1.0.0",
            coroutineScope = CoroutineScope(actions + Dispatchers.Main.immediate),
        )
        val waits = UpdateTestWaits(
            "activityLifecycleLossDuringVerificationBlocksLaunchUntilExplicitRetry",
            { viewModel.status.value }, store, actions, settings::get, installerLaunches::get,
        )
        val ready = UpdateStatus.ReadyToInstall(release, apkFile)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.lifecycle.addObserver(
                        LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_RESUME -> {
                                    viewModel.attachInstallHost(host)
                                    viewModel.onHostResumed()
                                    if (paused.isCompleted) reattached.complete(Unit)
                                }
                                Lifecycle.Event.ON_PAUSE -> {
                                    viewModel.detachInstallHost(host)
                                    paused.complete(Unit)
                                }
                                else -> Unit
                            }
                        },
                    )
                    viewModel.checkNow()
                }
                waits.awaitModelActions("Available after check")
                scenario.onActivity { viewModel.startDownload() }
                waits.awaitModelActions("ReadyToInstall after download")
                assertEquals(1, installerLaunches.get())
                assertEquals(ready, viewModel.status.value)

                scenario.onActivity {
                    blockVerification = true
                    viewModel.installReady()
                }
                waits.await("Verifying before pause") { verifying.await() }
                assertEquals(UpdateStatus.Verifying(release), viewModel.status.value)
                scenario.moveToState(Lifecycle.State.CREATED)
                waits.await("Verifying after ON_PAUSE") { paused.await() }
                scenario.moveToState(Lifecycle.State.RESUMED)
                waits.await("Verifying after ON_RESUME") { reattached.await() }
                scenario.onActivity { activity ->
                    assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
                    assertEquals(UpdateStatus.Verifying(release), viewModel.status.value)
                    blockVerification = false
                    verifyGate.complete(Unit)
                }
                waits.awaitModelActions("ReadyToInstall after reattachment")
                assertEquals(1, installerLaunches.get())
                assertEquals(ready, viewModel.status.value)
                assertTrue(apkFile.isFile)

                scenario.onActivity { viewModel.installReady() }
                waits.awaitModelActions("ReadyToInstall after explicit retry")
                assertEquals(2, installerLaunches.get())
                assertEquals(0, settings.get())
                assertEquals(ready, viewModel.status.value)
                assertTrue(apkFile.isFile)
            }
        } finally {
            job.cancelAndJoin()
            apkFile.delete()
        }
    }

    @Test
    fun aboutShowsAccessibleClaimRetryAfterReturningFromSettings() {
        val release = sampleRelease()
        val apk = createCacheApk("claim-retry.apk")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val preferences = TestPreferencesDataStore(startupUpdatesPreferences())
        var granted = false
        var settings = 0
        var installers = 0
        val model = AppUpdateViewModel(
            store = SettingsRepository(preferences, scope),
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apk) },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            canRequestPackageInstalls = { granted },
            installHost = object : UpdateInstallHost {
                override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                    settings++
                    return UpdateLaunchResult.Launched
                }
                override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                    installers++
                    return UpdateLaunchResult.Launched
                }
            },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            model.startDownload()
            composeRule.setContent { MaterialTheme { AboutScreen(updates = model, back = {}) } }
            composeRule.onNodeWithText(context.getString(R.string.update_open_settings)).performScrollTo().performClick()
            composeRule.runOnIdle {
                assertEquals(1, settings)
                granted = true
                preferences.rejectWrites = true
                model.onHostResumed()
                preferences.rejectWrites = false
                model.onHostResumed()
                assertEquals(0, installers)
                assertTrue(apk.isFile)
            }
            composeRule.onNode(hasText(context.getString(R.string.update_error_save_claim)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.update_install_now)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.update_retry_save)).performScrollTo()
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
            composeRule.onNodeWithText(context.getString(R.string.update_ready_to_install)).performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                model.onHostResumed()
                assertEquals(1, settings)
                assertEquals(1, installers)
                assertTrue(apk.isFile)
            }
        } finally {
            scope.cancel()
            apk.delete()
        }
    }

    @Test
    fun recreatedActivityResumesRetainedSettingsRequestOnce() {
        val release = sampleRelease()
        val apk = createCacheApk("recreated.apk")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var granted = false
        var settings = 0
        var installers = 0
        val factory = viewModelFactory {
            initializer {
                AppUpdateViewModel(
                    store = SettingsRepository(TestPreferencesDataStore(startupUpdatesPreferences()), scope),
                    gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag", cachedReleaseJson(release)) },
                    downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apk) },
                    verifyCachedApk = { file, _, _, _ -> file.isFile },
                    canRequestPackageInstalls = { granted },
                    installedVersion = "1.0.0",
                )
            }
        }
        fun attach(activity: ComponentActivity): AppUpdateViewModel {
            val model = ViewModelProvider(activity, factory)[AppUpdateViewModel::class.java]
            val host = object : UpdateInstallHost {
                override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                    settings++
                    return UpdateLaunchResult.Launched
                }
                override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                    assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
                    installers++
                    return UpdateLaunchResult.Launched
                }
            }
            activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        model.attachInstallHost(host)
                        model.onHostResumed()
                    }
                    Lifecycle.Event.ON_PAUSE -> model.detachInstallHost(host)
                    else -> Unit
                }
            })
            return model
        }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val model = attach(activity)
                    model.startDownload()
                    model.openInstallPermissionSettings()
                    assertEquals(1, settings)
                    granted = true
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    val model = attach(activity)
                    assertEquals(UpdateStatus.ReadyToInstall(release, apk), model.status.value)
                    assertEquals(1, installers)
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity {
                    assertEquals(1, installers)
                    assertEquals(1, settings)
                }
            }
        } finally {
            scope.cancel()
            apk.delete()
        }
    }

    @Test
    fun aboutScreenShowsInstallerRetryAndKeepsTruthfulReadyStatus() {
        verifySurfaceRetryAndExplicitRelaunch(useSheet = false)
    }

    @Test
    fun updateSheetShowsInstallerRetryAndKeepsTruthfulReadyStatus() {
        verifySurfaceRetryAndExplicitRelaunch(useSheet = true)
    }

    private fun verifySurfaceRetryAndExplicitRelaunch(useSheet: Boolean) {
        val tag = if (useSheet) "v2.8.0" else "v2.7.0"
        val release = sampleRelease(tag = tag, name = "Installer Retry $tag")
        val apkFile = createCacheApk("Exyz-$tag.apk")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SettingsRepository(TestPreferencesDataStore(), scope)
        var launchResult: UpdateLaunchResult = UpdateLaunchResult.Unavailable
        var launchCount = 0
        val host = object : UpdateInstallHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult = UpdateLaunchResult.Unavailable
            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                launchCount++
                return launchResult
            }
        }
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag-$tag", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apkFile) },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            canRequestPackageInstalls = { true },
            installHost = host,
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            viewModel.checkNow()
            viewModel.startDownload()
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.InstallerLaunchFailed, release, apkFile),
                viewModel.status.value,
            )
            assertEquals(1, launchCount)
            assertTrue(apkFile.isFile)

            composeRule.setContent {
                MaterialTheme {
                    if (useSheet) {
                        val status by viewModel.status.collectAsState()
                        val permissionDenied by viewModel.permissionDenied.collectAsState()
                        StartupUpdateSheetContent(
                            status = status,
                            lastCheckedAtMillis = null,
                            rateLimitResetAtMillis = null,
                            permissionDenied = permissionDenied,
                            onCheck = viewModel::checkNow,
                            onDownload = viewModel::startDownload,
                            onCancelDownload = viewModel::cancelDownload,
                            onInstallReady = viewModel::installReady,
                            onOpenPermissionSettings = viewModel::openInstallPermissionSettings,
                            onRetry = viewModel::retry,
                            onOpenBrowser = {},
                            onSkipVersion = viewModel::skipVersion,
                            onLater = {},
                        )
                    } else {
                        AboutScreen(updates = viewModel, back = {})
                    }
                }
            }

            val installNowText = context.getString(R.string.update_install_now)
            val errorText = context.getString(R.string.update_error_installer)
            val readyText = context.getString(R.string.update_ready_to_install)

            val errorNode = composeRule.onNode(hasText(errorText) and isPoliteLiveRegion)
            if (!useSheet) errorNode.performScrollTo()
            errorNode.assertIsDisplayed()

            composeRule.runOnIdle { launchResult = UpdateLaunchResult.Launched }
            val retryButton = composeRule.onNodeWithText(installNowText)
            if (!useSheet) retryButton.performScrollTo()
            retryButton.assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()

            val readyNode = composeRule.onNode(hasText(readyText) and isPoliteLiveRegion)
            if (!useSheet) readyNode.performScrollTo()
            readyNode.assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(2, launchCount)
                assertEquals(UpdateStatus.ReadyToInstall(release, apkFile), viewModel.status.value)
                assertTrue(apkFile.isFile)
                viewModel.onHostResumed()
                assertEquals(2, launchCount)
                assertEquals(UpdateStatus.ReadyToInstall(release, apkFile), viewModel.status.value)
            }

            val relaunchButton = composeRule.onNodeWithText(installNowText)
            if (!useSheet) relaunchButton.performScrollTo()
            relaunchButton.assertIsEnabled().performClick()
            composeRule.runOnIdle {
                assertEquals(3, launchCount)
                assertEquals(UpdateStatus.ReadyToInstall(release, apkFile), viewModel.status.value)
                assertTrue(apkFile.isFile)
            }
        } finally {
            apkFile.delete()
            scope.cancel()
        }
    }
}
