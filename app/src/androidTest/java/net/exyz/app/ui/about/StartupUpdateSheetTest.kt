package net.exyz.app.ui.about

import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.state.UpdateInstallHost
import net.exyz.app.state.UpdateStatus
import net.exyz.app.state.AppUpdateViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.text.DateFormat
import java.time.Instant
import java.util.Date

class StartupUpdateSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sheetDisplaysVersionTagDateSizeAndLocalizedNotes() {
        val release = sampleRelease(
            tag = "v2.4.0",
            name = "Winter Update",
            publishedAt = "2026-12-20T12:00:00Z",
            sizeBytes = 28_000_000L,
        )
        val expectedDate = DateFormat.getDateInstance(DateFormat.MEDIUM)
            .format(Date.from(Instant.parse(checkNotNull(release.publishedAt))))
        val expectedSize = Formatter.formatFileSize(context, release.asset.sizeBytes)
        val preferChinese = context.resources.configuration.locales.let {
            !it.isEmpty && it[0]?.language == "zh"
        }

        composeRule.setContent {
            MaterialTheme {
                StartupUpdateSheetContent(
                    status = UpdateStatus.Available(release),
                    lastCheckedAtMillis = null,
                    rateLimitResetAtMillis = null,
                    permissionDenied = false,
                    onCheck = {},
                    onDownload = {},
                    onCancelDownload = {},
                    onInstallReady = {},
                    onOpenPermissionSettings = {},
                    onRetry = {},
                    onOpenBrowser = {},
                    onSkipVersion = {},
                    onLater = {},
                )
            }
        }

        composeRule.onNodeWithTag("startup_update_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Winter Update").assertIsDisplayed()
        composeRule.onNodeWithText(
            context.getString(R.string.update_release_meta_with_tag, "v2.4.0", expectedSize, expectedDate),
        ).assertIsDisplayed()
        val expectedNoteSnippet = if (preferChinese) "缓存" else "loading with cache"
        composeRule.onNode(hasText(expectedNoteSnippet, substring = true)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_now)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_later)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_skip_version)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_open_in_browser)).assertIsDisplayed()
        // Available state on the startup sheet omits the redundant manual check button.
        composeRule.onNodeWithText(context.getString(R.string.update_check)).assertDoesNotExist()
    }

    @Test
    fun updateNowStartsDownloadInPlaceWithProgressAndCancel() {
        val release = sampleRelease(tag = "v2.1.0", name = null, sizeBytes = 2_000_000L)
        var status by mutableStateOf<UpdateStatus>(UpdateStatus.Available(release))
        var downloadCalls = 0
        var cancelCalls = 0

        composeRule.setContent {
            MaterialTheme {
                StartupUpdateSheetContent(
                    status = status,
                    lastCheckedAtMillis = null,
                    rateLimitResetAtMillis = null,
                    permissionDenied = false,
                    onCheck = {},
                    onDownload = {
                        downloadCalls++
                        status = UpdateStatus.Downloading(release, bytesRead = 1_000_000L, totalBytes = 2_000_000L)
                    },
                    onCancelDownload = {
                        cancelCalls++
                        status = UpdateStatus.Available(release)
                    },
                    onInstallReady = {},
                    onOpenPermissionSettings = {},
                    onRetry = {},
                    onOpenBrowser = {},
                    onSkipVersion = {},
                    onLater = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.update_now)).performClick()
        composeRule.runOnIdle { assertEquals(1, downloadCalls) }
        composeRule.onNodeWithText(context.getString(R.string.update_downloading)).assertIsDisplayed()
        composeRule.onNode(hasText("50%", substring = true)).assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.runOnIdle { assertEquals(1, cancelCalls) }
        composeRule.onNodeWithText(context.getString(R.string.update_now)).assertIsDisplayed()
    }

    @Test
    fun laterSkipAndOpenBrowserInvokeExpectedCallbacks() {
        val release = sampleRelease(tag = "v2.2.0")
        var laterCalls = 0
        val skipped = mutableListOf<String>()
        val openedUrls = mutableListOf<String>()

        composeRule.setContent {
            MaterialTheme {
                StartupUpdateSheetContent(
                    status = UpdateStatus.Available(release),
                    lastCheckedAtMillis = null,
                    rateLimitResetAtMillis = null,
                    permissionDenied = false,
                    onCheck = {},
                    onDownload = {},
                    onCancelDownload = {},
                    onInstallReady = {},
                    onOpenPermissionSettings = {},
                    onRetry = {},
                    onOpenBrowser = { openedUrls += it },
                    onSkipVersion = { skipped += it },
                    onLater = { laterCalls++ },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.update_later)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.update_skip_version)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.update_open_in_browser)).performClick()

        composeRule.runOnIdle {
            assertEquals(1, laterCalls)
            assertEquals(listOf("v2.2.0"), skipped)
            assertEquals(listOf(release.pageUrl), openedUrls)
        }
    }

    @Test
    fun dismissDuringActiveDownloadDoesNotCancelAndShowsAboutHint() {
        val release = sampleRelease(tag = "v2.3.0")
        val downloadGate = CompletableDeferred<UpdateDownloadResult>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SettingsRepository(TestPreferencesDataStore(), scope)
        var cancelCalls = 0
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ ->
                ReleaseCheckResult.Fetched(
                    release = release,
                    etag = "etag-23",
                    cachedReleaseJson = cachedReleaseJson(release),
                )
            },
            downloadApk = { _, _, _ -> downloadGate.await() },
            cancelActiveDownload = { cancelCalls++ },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        viewModel.checkNow()
        viewModel.startDownload()
        assertTrue(viewModel.status.value is UpdateStatus.Downloading)

        var sheetVisible by mutableStateOf(true)
        val hintMessage = context.getString(R.string.update_download_continues_in_about)

        try {
            composeRule.setContent {
                MaterialTheme {
                    val snacks = remember { SnackbarHostState() }
                    val uiScope = rememberCoroutineScope()
                    Scaffold(snackbarHost = { SnackbarHost(snacks) }) { padding ->
                        Box(Modifier.padding(padding)) {
                            if (sheetVisible) {
                                val sheetStatus by viewModel.status.collectAsState()
                                StartupUpdateSheet(
                                    status = sheetStatus,
                                    lastCheckedAtMillis = null,
                                    rateLimitResetAtMillis = null,
                                    permissionDenied = false,
                                    onCheck = viewModel::checkNow,
                                    onDownload = viewModel::startDownload,
                                    onCancelDownload = viewModel::cancelDownload,
                                    onInstallReady = viewModel::installReady,
                                    onOpenPermissionSettings = viewModel::openInstallPermissionSettings,
                                    onRetry = viewModel::retry,
                                    onOpenBrowser = {},
                                    onSkipVersion = viewModel::skipVersion,
                                    onLater = { sheetVisible = false },
                                    onDismiss = {
                                        val keepTransferHint = isActiveUpdateTransfer(sheetStatus)
                                        sheetVisible = false
                                        if (keepTransferHint) {
                                            uiScope.launch {
                                                snacks.showSnackbar(
                                                    message = hintMessage,
                                                    duration = SnackbarDuration.Short,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            composeRule.onNodeWithTag("startup_update_sheet").assertIsDisplayed()
            composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                .performSemanticsAction(SemanticsActions.Dismiss)

            composeRule.onNodeWithText(hintMessage).assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(0, cancelCalls)
                assertTrue(viewModel.status.value is UpdateStatus.Downloading)
            }
        } finally {
            downloadGate.cancel()
            scope.cancel()
        }
    }

    @Test
    fun saveFailureInSheetShowsRetrySavingAndResumesWithoutRedownload() {
        val release = sampleRelease(tag = "v2.5.0", name = "Save Retry Release")
        val apkFile = File(context.cacheDir, "updates/Exyz-v2.5.0.apk").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(32) { it.toByte() })
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dataStore = TestPreferencesDataStore()
        val store = SettingsRepository(dataStore, scope)
        var downloads = 0
        var installerLaunches = 0
        var settingsLaunches = 0
        val host = object : UpdateInstallHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                settingsLaunches++
                return UpdateLaunchResult.Launched
            }
            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                installerLaunches++
                return UpdateLaunchResult.Launched
            }
        }
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag-25", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apkFile) },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            canRequestPackageInstalls = { true },
            installHost = host,
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            viewModel.checkNow()
            dataStore.rejectKey = "pending_update_install_tag"
            viewModel.startDownload()

            composeRule.setContent {
                MaterialTheme {
                    val status by viewModel.status.collectAsState()
                    StartupUpdateSheetContent(
                        status = status,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = null,
                        permissionDenied = false,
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
                }
            }

            composeRule.onNodeWithText(context.getString(R.string.update_error_save_pending)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.update_install_now)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.update_open_settings)).assertDoesNotExist()
            composeRule.runOnIdle {
                assertEquals(0, installerLaunches)
                assertEquals(0, settingsLaunches)
                dataStore.rejectKey = null
            }

            composeRule.onNodeWithText(context.getString(R.string.update_retry_save)).performClick()
            composeRule.onNodeWithText(context.getString(R.string.update_ready_to_install)).assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(1, downloads)
                assertEquals(1, installerLaunches)
                assertEquals(0, settingsLaunches)
                assertTrue(apkFile.isFile)
            }
        } finally {
            apkFile.delete()
            scope.cancel()
        }
    }

    @Test
    fun sheetAndAboutShowTheReplacementOfferAndSheetClosesWhenCurrent() {
        var showingAbout by mutableStateOf(false)
        val first = sampleRelease(tag = "v2.0.0", name = "Second Release")
        val next = sampleRelease(tag = "v3.0.0", name = "Third Release")
        val installed = sampleRelease(tag = "v1.0.0", name = "Installed")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SettingsRepository(TestPreferencesDataStore(startupUpdatesPreferences()), scope)
        var result = ReleaseCheckResult.Fetched(first, "etag-2", cachedReleaseJson(first))
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> result },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            composeRule.setContent {
                MaterialTheme {
                    val status by viewModel.status.collectAsState()
                    val notice by viewModel.startupNotice.collectAsState()
                    if (showingAbout) {
                        AboutScreen(updates = viewModel, back = {})
                    } else if (notice != null) {
                        StartupUpdateSheetContent(
                            status = status,
                            lastCheckedAtMillis = null,
                            rateLimitResetAtMillis = null,
                            permissionDenied = false,
                            onCheck = viewModel::checkNow,
                            onDownload = {},
                            onCancelDownload = {},
                            onInstallReady = {},
                            onOpenPermissionSettings = {},
                            onRetry = {},
                            onOpenBrowser = {},
                            onSkipVersion = {},
                            onLater = {},
                        )
                    }
                }
            }

            composeRule.onNodeWithText("Second Release").assertIsDisplayed()
            result = ReleaseCheckResult.Fetched(next, "etag-3", cachedReleaseJson(next))
            composeRule.runOnIdle { viewModel.checkNow() }
            composeRule.onNodeWithText("Third Release").assertIsDisplayed()
            composeRule.onNodeWithText("Second Release").assertDoesNotExist()

            composeRule.onNodeWithText(context.getString(R.string.update_now)).assertIsDisplayed()
            composeRule.runOnIdle { showingAbout = true }
            composeRule.onNodeWithText("Third Release").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Second Release").assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.update_download_and_install))
                .performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle { showingAbout = false }
            composeRule.onNodeWithTag("startup_update_sheet").assertIsDisplayed()
            result = ReleaseCheckResult.Fetched(installed, "etag-1", cachedReleaseJson(installed))
            composeRule.runOnIdle { viewModel.checkNow() }
            composeRule.onNodeWithText("Third Release").assertDoesNotExist()
            composeRule.runOnIdle {
                assertEquals(UpdateStatus.Current, viewModel.status.value)
                assertNull(viewModel.startupNotice.value)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun laterAndDismissBeforeDownloadDoNotPersistSkipOrShowDownloadHint() {
        val release = sampleRelease(tag = "v2.5.0")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SettingsRepository(TestPreferencesDataStore(), scope)
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ ->
                ReleaseCheckResult.Fetched(
                    release = release,
                    etag = "etag-25",
                    cachedReleaseJson = cachedReleaseJson(release),
                )
            },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        viewModel.checkNow()
        var sheetVisible by mutableStateOf(true)
        val hintMessage = context.getString(R.string.update_download_continues_in_about)

        try {
            composeRule.setContent {
                MaterialTheme {
                    val snacks = remember { SnackbarHostState() }
                    val uiScope = rememberCoroutineScope()
                    Scaffold(snackbarHost = { SnackbarHost(snacks) }) { padding ->
                        Box(Modifier.padding(padding)) {
                            if (sheetVisible) {
                                val sheetStatus by viewModel.status.collectAsState()
                                StartupUpdateSheet(
                                    status = sheetStatus,
                                    lastCheckedAtMillis = null,
                                    rateLimitResetAtMillis = null,
                                    permissionDenied = false,
                                    onCheck = viewModel::checkNow,
                                    onDownload = viewModel::startDownload,
                                    onCancelDownload = viewModel::cancelDownload,
                                    onInstallReady = viewModel::installReady,
                                    onOpenPermissionSettings = viewModel::openInstallPermissionSettings,
                                    onRetry = viewModel::retry,
                                    onOpenBrowser = {},
                                    onSkipVersion = viewModel::skipVersion,
                                    onLater = {
                                        viewModel.dismissStartupNotice()
                                        sheetVisible = false
                                    },
                                    onDismiss = {
                                        val keepTransferHint = isActiveUpdateTransfer(sheetStatus)
                                        viewModel.dismissStartupNotice()
                                        sheetVisible = false
                                        if (keepTransferHint) {
                                            uiScope.launch { snacks.showSnackbar(hintMessage) }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                .performSemanticsAction(SemanticsActions.Dismiss)

            composeRule.onNodeWithText(hintMessage).assertDoesNotExist()
            composeRule.runOnIdle {
                assertNull(runBlocking { store.readUpdateCheckState().skippedUpdateVersion })
            }
        } finally {
            scope.cancel()
        }
    }
}
