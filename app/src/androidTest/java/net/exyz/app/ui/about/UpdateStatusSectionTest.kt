package net.exyz.app.ui.about

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.provider.Settings
import android.text.format.Formatter
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.exyz.app.R
import net.exyz.app.data.AndroidUpdateInstaller
import net.exyz.app.data.PROJECT_URL
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.UpdateFailureReason
import net.exyz.app.state.UpdateInstallHost
import net.exyz.app.state.UpdateSaveStep
import net.exyz.app.state.UpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UpdateStatusSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val isPoliteLiveRegion =
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val hasAnyLiveRegion =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)

    @Test
    fun recoveryOffersOnlyCheckOrRedownloadUntilVerificationSucceeds() {
        val release = sampleRelease()
        var status by mutableStateOf<UpdateStatus>(UpdateStatus.Failed(UpdateFailureReason.MetadataRequired))
        var checks = 0
        var retries = 0
        var backoffUntil by mutableStateOf<Long?>(null)
        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UpdateStatusSection(
                        status = status,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = backoffUntil,
                        permissionDenied = false,
                        onCheck = { checks++ },
                        onDownload = {},
                        onCancelDownload = {},
                        onInstallReady = {},
                        onOpenPermissionSettings = {},
                        onRetry = { retries++ },
                        onOpenBrowser = {},
                    )
                }
            }
        }
        fun assertBlocked(message: Int, action: Int) {
            composeRule.onNode(hasText(context.getString(message)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.update_ready_to_install)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.update_install_now)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.update_open_settings)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(action)).performScrollTo().assertHeightIsAtLeast(48.dp)
                .assertIsEnabled().performClick()
        }
        assertBlocked(R.string.update_metadata_required, R.string.update_check)
        val futureResetAt = System.currentTimeMillis() + 60_000L
        composeRule.runOnIdle {
            assertEquals(1, checks)
            backoffUntil = futureResetAt
        }
        composeRule.onNodeWithText(context.getString(R.string.update_error_rate_limited, formatTime(futureResetAt)))
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_check))
            .performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle {
            backoffUntil = null
            status = UpdateStatus.Failed(UpdateFailureReason.PackageMissing, release)
        }
        assertBlocked(R.string.update_package_missing, R.string.update_download_again)
        composeRule.runOnIdle {
            assertEquals(1, retries)
            status = UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release)
        }
        assertBlocked(R.string.update_error_integrity, R.string.update_download_again)
        composeRule.runOnIdle { assertEquals(2, retries) }
    }

    @Test
    fun aboutScreenShowsUpdateSectionAndChecksForUpdates() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val release = sampleRelease(tag = "v9.0.0", name = "Major Update")
        var checkCalls = 0
        val releaseReady = CompletableDeferred<Unit>()
        val store = SettingsRepository(TestPreferencesDataStore(), scope)
        val viewModel = AppUpdateViewModel(
            store = store,
            gateway = { _, _ ->
                checkCalls++
                releaseReady.await()
                ReleaseCheckResult.Fetched(
                    release = release,
                    etag = "etag-9",
                    cachedReleaseJson = cachedReleaseJson(release),
                )
            },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            composeRule.setContent {
                MaterialTheme {
                    AboutScreen(
                        updates = viewModel,
                        back = {},
                    )
                }
            }

            composeRule.onNodeWithText(context.getString(R.string.update_check))
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()

            composeRule.onNodeWithText(context.getString(R.string.update_check))
                .assertIsNotEnabled().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNode(hasText(context.getString(R.string.update_checking)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(1, checkCalls)
                releaseReady.complete(Unit)
            }
            composeRule.onNodeWithText(context.getString(R.string.update_available, "v9.0.0"))
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.update_download_and_install))
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
            composeRule.onNodeWithText(context.getString(R.string.update_open_in_browser))
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun narrowLargeTextCheckKeepsFocusAndRejectsRepeatActivationUntilRetry() {
        var status by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)
        var submissions = 0
        val submit = {
            submissions++
            status = UpdateStatus.Checking
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MaterialTheme {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        UpdateStatusSection(
                            status = status,
                            lastCheckedAtMillis = null,
                            rateLimitResetAtMillis = null,
                            permissionDenied = false,
                            onCheck = submit,
                            onRetry = submit,
                            onDownload = {},
                            onCancelDownload = {},
                            onInstallReady = {},
                            onOpenPermissionSettings = {},
                            onOpenBrowser = {},
                        )
                    }
                }
            }
        }
        val check = composeRule.onNodeWithText(context.getString(R.string.update_check))
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        check.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        val size = check.fetchSemanticsNode().size
        for (attempt in 1..2) {
            check.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            check.assertIsFocused().assertIsNotEnabled().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onAllNodes(hasAnyLiveRegion).assertCountEquals(1)
            assertEquals(size, check.fetchSemanticsNode().size)
            composeRule.runOnIdle {
                assertEquals(attempt, submissions)
                status = if (attempt == 1) UpdateStatus.Failed(UpdateFailureReason.Network) else UpdateStatus.Current
            }
            check.assertIsEnabled().assertIsFocused().assertIsDisplayed()
            composeRule.onAllNodes(hasAnyLiveRegion).assertCountEquals(1)
        }
    }

    @Test
    fun updateStatusSectionCoversAllTenStatesAndBrowserFallback() {
        val release = sampleRelease()
        val apkFile = File(context.cacheDir, "updates/Exyz-v2.0.0.apk")
        val browserUrls = mutableListOf<String>()
        val latestUrl = "$PROJECT_URL/releases/latest"
        val futureResetAt = System.currentTimeMillis() + 3_600_000L
        val lastChecked = 1_766_000_000_000L

        var currentStatus by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)

        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UpdateStatusSection(
                        status = currentStatus,
                        lastCheckedAtMillis = lastChecked,
                        rateLimitResetAtMillis = null,
                        permissionDenied = false,
                        onCheck = {},
                        onDownload = {},
                        onCancelDownload = {},
                        onInstallReady = {},
                        onOpenPermissionSettings = {},
                        onRetry = {},
                        onOpenBrowser = { browserUrls += it },
                    )
                }
            }
        }

        val cases: List<Triple<UpdateStatus, String, String>> = listOf(
            Triple(
                UpdateStatus.Idle,
                context.getString(R.string.update_check),
                latestUrl,
            ),
            Triple(
                UpdateStatus.Checking,
                context.getString(R.string.update_checking),
                latestUrl,
            ),
            Triple(
                UpdateStatus.Current,
                context.getString(R.string.update_current),
                latestUrl,
            ),
            Triple(
                UpdateStatus.NoRelease,
                context.getString(R.string.update_no_release),
                latestUrl,
            ),
            Triple(
                UpdateStatus.Available(release),
                context.getString(R.string.update_download_and_install),
                release.pageUrl,
            ),
            Triple(
                UpdateStatus.Downloading(release, bytesRead = 500_000L, totalBytes = 1_000_000L),
                context.getString(R.string.cancel),
                release.pageUrl,
            ),
            Triple(
                UpdateStatus.Verifying(release),
                context.getString(R.string.update_verifying),
                release.pageUrl,
            ),
            Triple(
                UpdateStatus.PermissionRequired(release, apkFile),
                context.getString(R.string.update_open_settings),
                release.pageUrl,
            ),
            Triple(
                UpdateStatus.ReadyToInstall(release, apkFile),
                context.getString(R.string.update_install_now),
                release.pageUrl,
            ),
            Triple(
                UpdateStatus.Failed(UpdateFailureReason.RateLimited(futureResetAt)),
                context.getString(R.string.update_error_rate_limited, formatTime(futureResetAt)),
                latestUrl,
            ),
        )

        val openInBrowserText = context.getString(R.string.update_open_in_browser)
        val checkingText = context.getString(R.string.update_checking)
        for ((state, expectedText, expectedUrl) in cases) {
            composeRule.runOnIdle { currentStatus = state }
            if (state == UpdateStatus.Checking) {
                composeRule.onNode(hasText(context.getString(R.string.update_check)) and hasClickAction())
                    .performScrollTo()
                    .assertIsDisplayed().assertIsNotEnabled()
                composeRule.onAllNodes(hasText(checkingText)).assertCountEquals(1)
                composeRule.onNode(hasText(checkingText) and !hasClickAction())
                    .assertIsDisplayed()
            } else {
                composeRule.onNode(hasText(expectedText))
                    .performScrollTo()
                    .assertIsDisplayed()
            }
            if (state is UpdateStatus.PermissionRequired || state is UpdateStatus.ReadyToInstall) {
                composeRule.onNodeWithText(context.getString(R.string.update_check))
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertIsEnabled()
            }
            composeRule.onNodeWithText(openInBrowserText)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            composeRule.runOnIdle {
                assertEquals("Browser URL mismatch for $state", expectedUrl, browserUrls.last())
            }
        }
        composeRule.runOnIdle { assertEquals(10, browserUrls.size) }
    }

    @Test
    fun classifiedErrorsExposeExpectedActionsAndDisableBlockedControls() {
        val release = sampleRelease()
        val apkFile = File(context.cacheDir, "updates/Exyz-v2.0.0.apk")
        val futureResetAt = System.currentTimeMillis() + 3_600_000L
        val requiredBytes = 44_000_000L
        val availableBytes = 10_000_000L

        var currentStatus by mutableStateOf<UpdateStatus>(UpdateStatus.Failed(UpdateFailureReason.Network))
        var rateLimitResetAt by mutableStateOf<Long?>(null)
        val browserUrls = mutableListOf<String>()
        var checkCalls = 0
        var retryCalls = 0
        var installCalls = 0
        var settingsCalls = 0

        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UpdateStatusSection(
                        status = currentStatus,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = rateLimitResetAt,
                        permissionDenied = false,
                        onCheck = { checkCalls++ },
                        onDownload = {},
                        onCancelDownload = {},
                        onInstallReady = { installCalls++ },
                        onOpenPermissionSettings = { settingsCalls++ },
                        onRetry = { retryCalls++ },
                        onOpenBrowser = { browserUrls += it },
                    )
                }
            }
        }

        val checkText = context.getString(R.string.update_check)
        val retryText = context.getString(R.string.retry)
        val downloadText = context.getString(R.string.update_download_and_install)
        val installNowText = context.getString(R.string.update_install_now)
        val openSettingsText = context.getString(R.string.update_open_settings)
        val browserText = context.getString(R.string.update_open_in_browser)

        // 1. Network
        composeRule.onNodeWithText(context.getString(R.string.update_error_network)).assertIsDisplayed()
        composeRule.onNodeWithText(checkText).assertIsEnabled().performClick()
        composeRule.onNodeWithText(browserText).assertIsEnabled()
        composeRule.runOnIdle { assertEquals(1, retryCalls) }

        // 2. RateLimited: check button disabled during active backoff
        composeRule.runOnIdle {
            rateLimitResetAt = futureResetAt
            currentStatus = UpdateStatus.Failed(UpdateFailureReason.RateLimited(futureResetAt))
        }
        composeRule.onNodeWithText(context.getString(R.string.update_error_rate_limited, formatTime(futureResetAt)))
            .assertIsDisplayed()
        composeRule.onNodeWithText(checkText).assertIsNotEnabled()
        composeRule.onNodeWithText(browserText).assertIsEnabled()

        val saving = context.getString(R.string.update_retry_save)
        val backoff = context.getString(R.string.update_error_rate_limited, formatTime(futureResetAt))
        for (step in UpdateSaveStep.entries) {
            composeRule.runOnIdle {
                currentStatus = UpdateStatus.Failed(UpdateFailureReason.SaveFailed(step), release, apkFile)
            }
            if (step == UpdateSaveStep.ReleaseSnapshot || step == UpdateSaveStep.PendingInstall) {
                composeRule.onNodeWithText(backoff).performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText(saving).assertIsNotEnabled()
            } else {
                composeRule.onNodeWithText(backoff).assertDoesNotExist()
                composeRule.onNodeWithText(saving).assertIsEnabled()
            }
        }
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall, requiresCheck = false), release, apkFile,
            )
        }
        composeRule.onNodeWithText(saving).assertIsEnabled()
        composeRule.runOnIdle { currentStatus = UpdateStatus.ReadyToInstall(release, apkFile) }
        composeRule.onNodeWithText(installNowText).assertIsEnabled()
        composeRule.onNodeWithText(checkText).assertIsNotEnabled()

        // 3. InvalidRelease: download disabled, browser falls back to the latest release page
        composeRule.runOnIdle {
            rateLimitResetAt = null
            currentStatus = UpdateStatus.Failed(UpdateFailureReason.InvalidRelease)
        }
        composeRule.onNodeWithText(context.getString(R.string.update_error_invalid_release)).assertIsDisplayed()
        composeRule.onNodeWithText(downloadText).assertIsNotEnabled()
        composeRule.onNodeWithText(checkText).assertIsEnabled().performClick()
        composeRule.onNodeWithText(browserText).assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, checkCalls)
            assertEquals("$PROJECT_URL/releases/latest", browserUrls.last())
        }

        // 4. InsufficientStorage
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                reason = UpdateFailureReason.InsufficientStorage(requiredBytes, availableBytes),
                release = release,
            )
        }
        composeRule.onNodeWithText(
            context.getString(
                R.string.update_error_storage,
                Formatter.formatFileSize(context, requiredBytes),
                Formatter.formatFileSize(context, availableBytes),
            ),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(retryText).assertIsEnabled()
        composeRule.onNodeWithText(browserText).assertIsEnabled()

        // 5. IntegrityMismatch: retry only, no install/bypass action
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                reason = UpdateFailureReason.IntegrityMismatch,
                release = release,
            )
        }
        composeRule.onNodeWithText(context.getString(R.string.update_error_integrity)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.update_download_again)).assertIsEnabled()
        composeRule.onNodeWithText(installNowText).assertDoesNotExist()
        composeRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeRule.onNodeWithText(browserText).assertIsEnabled()

        // 6. InstallPermissionUnavailable
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                reason = UpdateFailureReason.InstallPermissionUnavailable,
                release = release,
                apkFile = apkFile,
            )
        }
        composeRule.onNode(hasText(context.getString(R.string.update_error_permission)) and isPoliteLiveRegion)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(openSettingsText).assertIsEnabled().performClick()
        composeRule.onNodeWithText(browserText).assertIsEnabled()
        composeRule.runOnIdle { assertEquals(1, settingsCalls) }

        // 7. InstallerLaunchFailed with verified APK kept ready
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                reason = UpdateFailureReason.InstallerLaunchFailed,
                release = release,
                apkFile = apkFile,
            )
        }
        composeRule.onNodeWithText(context.getString(R.string.update_error_installer)).assertIsDisplayed()
        composeRule.onNodeWithText(installNowText).assertIsEnabled().performClick()
        composeRule.onNodeWithText(browserText).assertIsEnabled()
        composeRule.runOnIdle {
            assertEquals(1, installCalls)
            assertTrue(browserUrls.isNotEmpty())
        }
    }

    @Test
    fun aboutRetriesPermissionSaveAndDefersAfterDenialWithoutSkipping() {
        val release = sampleRelease()
        val apk = File.createTempFile("permission-", ".apk", context.cacheDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val preferences = TestPreferencesDataStore(startupUpdatesPreferences())
        val store = SettingsRepository(preferences, scope)
        var launches = 0
        var backs = 0
        val vm = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apk) },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            canRequestPackageInstalls = { false },
            installHost = object : UpdateInstallHost {
                override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                    launches++
                    return UpdateLaunchResult.Launched
                }
                override fun launchInstaller(apkFile: File): UpdateLaunchResult = error("Permission denied")
            },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            vm.startDownload()
            preferences.rejectKey = "pending_update_awaiting_permission"
            composeRule.setContent { MaterialTheme { AboutScreen(updates = vm, back = { backs++ }) } }
            val open = context.getString(R.string.update_open_settings)
            composeRule.onNodeWithText(open).performScrollTo().performClick()
            composeRule.onNode(hasText(context.getString(R.string.update_error_save_permission)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(0, launches)
                preferences.rejectKey = null
            }
            composeRule.onNodeWithText(context.getString(R.string.update_retry_save)).performScrollTo().performClick()
            composeRule.runOnIdle {
                assertEquals(1, launches)
                vm.onHostResumed()
            }
            composeRule.onNode(hasText(context.getString(R.string.update_permission_denied)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(open).performScrollTo().assertIsEnabled()
            composeRule.onNodeWithText(context.getString(R.string.update_later)).performScrollTo().performClick()
            composeRule.runOnIdle {
                assertEquals(1, backs)
                assertEquals(1, launches)
                assertTrue(apk.isFile)
                assertEquals(null, vm.startupNotice.value)
            }
            assertEquals(null, kotlinx.coroutines.runBlocking { store.readUpdateCheckState().skippedUpdateVersion })
        } finally {
            scope.cancel()
            apk.delete()
        }
    }

    @Test
    fun settingsIntentTargetsThisPackageAndHandlesMissingOrBlockedSettings() {
        val installer = AndroidUpdateInstaller(context)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var dispatched: Intent? = null
            var failure: RuntimeException? = null
            val activity = object : Activity() {
                override fun startActivity(intent: Intent) {
                    failure?.let { throw it }
                    dispatched = intent
                }
            }
            assertEquals(UpdateLaunchResult.Launched, installer.openUnknownAppSourcesSettings(activity))
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, dispatched?.action)
            assertEquals("package:${context.packageName}", dispatched?.dataString)
            for (error in listOf(ActivityNotFoundException(), SecurityException())) {
                failure = error
                assertEquals(UpdateLaunchResult.Unavailable, installer.openUnknownAppSourcesSettings(activity))
            }
        }
    }

    @Test
    fun sheetAnnouncesPermissionErrorsAndOffersLocalizedSettingsAndLater() {
        val release = sampleRelease()
        val file = File(context.cacheDir, "updates/Exyz-v2.0.0.apk")
        val denied = UpdateStatus.PermissionRequired(release, file)
        val saveFailed = UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionMarker), release, file)
        val unavailable = UpdateStatus.Failed(UpdateFailureReason.InstallPermissionUnavailable, release, file)
        var status by mutableStateOf<UpdateStatus>(denied)
        var localized by mutableStateOf(context)
        var settings = 0
        var later = 0
        var retries = 0
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides localized.resources.configuration,
            ) {
                MaterialTheme {
                    StartupUpdateSheetContent(
                        status = status,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = null,
                        permissionDenied = status == denied,
                        onCheck = {},
                        onDownload = {},
                        onCancelDownload = {},
                        onInstallReady = {},
                        onOpenPermissionSettings = { settings++ },
                        onRetry = { retries++ },
                        onOpenBrowser = {},
                        onSkipVersion = {},
                        onLater = { later++ },
                    )
                }
            }
        }
        for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
            composeRule.runOnIdle {
                localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                    setLocale(locale)
                })
                status = denied
            }
            val open = localized.getString(R.string.update_open_settings)
            val defer = localized.getString(R.string.update_later)
            val retry = localized.getString(R.string.update_retry_save)
            val denial = localized.getString(R.string.update_permission_denied)
            val failed = localized.getString(R.string.update_error_save_permission)
            val missing = localized.getString(R.string.update_error_permission)
            if (locale.language == "zh") {
                for (message in listOf(open, defer, retry, denial, failed, missing)) {
                    assertTrue(message.any { it in '\u4e00'..'\u9fff' })
                }
            }
            composeRule.onNode(hasText(denial) and isPoliteLiveRegion).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(localized.getString(R.string.update_install_now)).assertDoesNotExist()
            composeRule.onNodeWithText(open).performScrollTo().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
            composeRule.onNodeWithText(defer).performScrollTo().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
            composeRule.runOnIdle { status = saveFailed }
            composeRule.onNode(hasText(failed) and isPoliteLiveRegion).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(open).assertDoesNotExist()
            composeRule.onNodeWithText(retry).performScrollTo().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
            composeRule.runOnIdle { status = unavailable }
            composeRule.onNode(hasText(missing) and isPoliteLiveRegion).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(denial).assertDoesNotExist()
            composeRule.onNodeWithText(open).performScrollTo().assertIsEnabled().performClick()
        }
        composeRule.runOnIdle {
            assertEquals(4, settings)
            assertEquals(2, retries)
            assertEquals(2, later)
        }
    }

    @Test
    fun sheetRetriesRejectedMarkerThenDefersDeniedPermission() {
        val release = sampleRelease()
        val apk = File.createTempFile("permission-sheet-", ".apk", context.cacheDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val preferences = TestPreferencesDataStore(startupUpdatesPreferences())
        val store = SettingsRepository(preferences, scope)
        var settings = 0
        var later = 0
        var skipped = 0
        val vm = AppUpdateViewModel(
            store = store,
            gateway = { _, _ -> ReleaseCheckResult.Fetched(release, "etag", cachedReleaseJson(release)) },
            downloadApk = { _, _, _ -> UpdateDownloadResult.Ready(apk) },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            canRequestPackageInstalls = { false },
            installHost = object : UpdateInstallHost {
                override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                    settings++
                    return UpdateLaunchResult.Launched
                }
                override fun launchInstaller(apkFile: File): UpdateLaunchResult = error("Permission denied")
            },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        try {
            vm.startDownload()
            preferences.rejectKey = "pending_update_awaiting_permission"
            composeRule.setContent {
                val status by vm.status.collectAsState()
                val denied by vm.permissionDenied.collectAsState()
                MaterialTheme {
                    StartupUpdateSheetContent(
                        status = status,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = null,
                        permissionDenied = denied,
                        onCheck = vm::checkNow,
                        onDownload = vm::startDownload,
                        onCancelDownload = vm::cancelDownload,
                        onInstallReady = vm::installReady,
                        onOpenPermissionSettings = vm::openInstallPermissionSettings,
                        onRetry = vm::retry,
                        onOpenBrowser = {},
                        onSkipVersion = { skipped++ },
                        onLater = { later++; vm.dismissStartupNotice() },
                    )
                }
            }
            composeRule.onNodeWithText(context.getString(R.string.update_open_settings)).performScrollTo().performClick()
            composeRule.onNode(hasText(context.getString(R.string.update_error_save_permission)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.runOnIdle {
                assertEquals(0, settings)
                preferences.rejectKey = null
            }
            composeRule.onNodeWithText(context.getString(R.string.update_retry_save)).performScrollTo().performClick()
            composeRule.runOnIdle {
                assertEquals(1, settings)
                vm.onHostResumed()
            }
            composeRule.onNode(hasText(context.getString(R.string.update_permission_denied)) and isPoliteLiveRegion)
                .performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.update_later)).performScrollTo().performClick()
            composeRule.runOnIdle {
                assertEquals(1, later)
                assertEquals(0, skipped)
                assertEquals(1, settings)
                assertTrue(apk.isFile)
            }
            assertEquals(null, kotlinx.coroutines.runBlocking { store.readUpdateCheckState().skippedUpdateVersion })
        } finally {
            scope.cancel()
            apk.delete()
        }
    }

    @Test
    fun phaseAnnouncementsUsePoliteLiveRegionWithoutByteProgressSpam() {
        val release = sampleRelease()
        val apkFile = File(context.cacheDir, "updates/Exyz-v2.0.0.apk")
        var currentStatus by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)

        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UpdateStatusSection(
                        status = currentStatus,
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
                    )
                }
            }
        }

        // Idle should not emit a live region announcement.
        composeRule.onAllNodes(hasAnyLiveRegion).assertCountEquals(0)

        // Checking uses a polite live region.
        composeRule.runOnIdle { currentStatus = UpdateStatus.Checking }
        composeRule.onAllNodes(isPoliteLiveRegion).assertCountEquals(1)

        // Available announces version politely.
        composeRule.runOnIdle { currentStatus = UpdateStatus.Available(release) }
        composeRule.onNode(
            hasText(context.getString(R.string.update_available, release.tag)) and isPoliteLiveRegion,
        ).assertIsDisplayed()

        // Downloading announces phase politely while byte progress has NO live region.
        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Downloading(release, bytesRead = 500_000L, totalBytes = 1_000_000L)
        }
        composeRule.onNode(
            hasText(context.getString(R.string.update_downloading)) and isPoliteLiveRegion,
        ).assertIsDisplayed()
        composeRule.onNode(hasText("50%", substring = true))
            .assertIsDisplayed()
            .assert(!hasAnyLiveRegion)

        // Verifying, PermissionRequired, ReadyToInstall, and Failed all announce politely.
        val phaseChecks = listOf(
            UpdateStatus.Verifying(release) to context.getString(R.string.update_verifying),
            UpdateStatus.PermissionRequired(release, apkFile) to context.getString(R.string.update_permission_required_title),
            UpdateStatus.ReadyToInstall(release, apkFile) to context.getString(R.string.update_ready_to_install),
            UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, release) to context.getString(R.string.update_error_integrity),
        )
        for ((state, announcement) in phaseChecks) {
            composeRule.runOnIdle { currentStatus = state }
            composeRule.onNode(hasText(announcement) and isPoliteLiveRegion).assertIsDisplayed()
        }
    }

    @Test
    fun saveFailuresExposeAccessibleLocalizedRetryWithoutInstallOrSettingsActions() {
        val release = sampleRelease()
        val apkFile = File(context.cacheDir, "updates/Exyz-v2.0.0.apk")
        var currentStatus by mutableStateOf<UpdateStatus>(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), release, apkFile),
        )
        var retryCalls = 0
        val browserUrls = mutableListOf<String>()

        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UpdateStatusSection(
                        status = currentStatus,
                        lastCheckedAtMillis = null,
                        rateLimitResetAtMillis = null,
                        permissionDenied = false,
                        onCheck = {},
                        onDownload = {},
                        onCancelDownload = {},
                        onInstallReady = {},
                        onOpenPermissionSettings = {},
                        onRetry = { retryCalls++ },
                        onOpenBrowser = { browserUrls += it },
                    )
                }
            }
        }

        val retrySaveText = context.getString(R.string.update_retry_save)
        val installNowText = context.getString(R.string.update_install_now)
        val openSettingsText = context.getString(R.string.update_open_settings)
        val downloadText = context.getString(R.string.update_download_and_install)
        val browserText = context.getString(R.string.update_open_in_browser)

        composeRule.onNode(
            hasText(context.getString(R.string.update_error_save_snapshot)) and isPoliteLiveRegion,
        ).assertIsDisplayed()
        composeRule.onNodeWithText(installNowText).assertDoesNotExist()
        composeRule.onNodeWithText(openSettingsText).assertDoesNotExist()
        composeRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeRule.onNodeWithText(retrySaveText)
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithText(browserText).assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, retryCalls)
            assertEquals(listOf(release.pageUrl), browserUrls)
        }

        composeRule.runOnIdle {
            currentStatus = UpdateStatus.Failed(
                UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
                release,
                apkFile,
            )
        }
        composeRule.onNode(
            hasText(context.getString(R.string.update_error_save_pending)) and isPoliteLiveRegion,
        ).assertIsDisplayed()
        composeRule.onNodeWithText(installNowText).assertDoesNotExist()
        composeRule.onNodeWithText(openSettingsText).assertDoesNotExist()
        composeRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeRule.onNodeWithText(retrySaveText)
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle { assertEquals(2, retryCalls) }
    }

    private fun formatTime(epochMillis: Long): String =
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMillis))
}
