package net.exyz.app.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import net.exyz.app.data.AppRelease
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.ReleaseFailure
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.data.decodeCachedRelease
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpdateViewModelTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store = SettingsRepository(InMemoryPreferencesDataStore(), scope)
    private var now = 1_800_000_000_000L

    private fun snapshotJson(tag: String): String =
        """{"tag":"$tag","htmlUrl":"https://example.com/$tag","asset":{
        "name":"Exyz-$tag.apk","downloadUrl":"https://example.com/$tag.apk","sizeBytes":1000,
        "sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad","digestSource":"NATIVE_DIGEST"}}"""

    private val snapshotV2 = snapshotJson("v2.0.0")
    private val snapshotV3 = snapshotJson("v3.0.0")
    private val snapshotV1 = snapshotJson("v1.0.0")
    private val releaseV2 = checkNotNull(decodeCachedRelease(snapshotV2))
    private val releaseV3 = checkNotNull(decodeCachedRelease(snapshotV3))
    private val releaseV1 = checkNotNull(decodeCachedRelease(snapshotV1))

    private val requests = mutableListOf<Pair<String?, String?>>()
    private var response: suspend () -> ReleaseCheckResult = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }

    private var downloader: suspend (
        AppRelease,
        (Long, Long) -> Unit,
        () -> Unit,
    ) -> UpdateDownloadResult = { _, _, _ ->
        UpdateDownloadResult.Failed("Downloader not configured")
    }
    private var cancelCalls = 0
    private var verifyResult: (File, String) -> Boolean = { file, _ -> file.isFile }
    private var verifyGate: CompletableDeferred<Unit>? = null
    private var verifyCalls = 0

    private var canInstall = true
    private var settingsLaunchResult: UpdateLaunchResult = UpdateLaunchResult.Launched
    private var installerLaunchResult: UpdateLaunchResult = UpdateLaunchResult.Launched
    private var settingsLaunchCount = 0
    private var installerLaunchCount = 0

    private val fakeHost = object : UpdateInstallHost {
        override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
            settingsLaunchCount++
            return settingsLaunchResult
        }
        override fun launchInstaller(apkFile: File): UpdateLaunchResult {
            installerLaunchCount++
            return installerLaunchResult
        }
    }

    private fun model(
        installedVersion: String = "1.0.0",
        host: UpdateInstallHost? = fakeHost,
        storeOverride: SettingsRepository? = null,
    ) = AppUpdateViewModel(
        store = storeOverride ?: store,
        gateway = { etag, cached ->
            requests += etag to cached
            response()
        },
        downloadApk = { release, onProgress, onVerifying ->
            downloader(release, onProgress, onVerifying)
        },
        cancelActiveDownload = { cancelCalls++ },
        verifyCachedApk = { file, _, _, tag ->
            verifyCalls++
            verifyGate?.await()
            val ok = verifyResult(file, tag)
            if (!ok) file.delete()
            ok
        },
        canRequestPackageInstalls = { canInstall },
        installHost = host,
        clock = { now },
        installedVersion = installedVersion,
        coroutineScope = scope,
    )

    private fun createApkFile(name: String): File = tempDir.newFile(name).apply {
        writeBytes(ByteArray(16) { it.toByte() })
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun manualCheckBypassesCooldownAndStartupRevalidatesSnapshotAtExactly24Hours() {
        val first = model()
        assertEquals(UpdateStatus.Idle, first.status.value)
        val fetch = CompletableDeferred<ReleaseCheckResult>()
        response = { fetch.await() }
        first.checkNow()
        first.checkNow()
        assertEquals(UpdateStatus.Checking, first.status.value)
        assertEquals(listOf(null to null), requests)
        fetch.complete(ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2))
        assertEquals(UpdateStatus.Available(releaseV2), first.status.value)
        assertNull(first.startupNotice.value)
        first.setCheckOnStartup(true)
        now += 86_399_999
        val cooled = model()
        assertEquals(UpdateStatus.Idle, cooled.status.value)
        assertEquals(now - 86_399_999, cooled.lastCheckedAtMillis.value)
        assertEquals(1, requests.size)
        response = { ReleaseCheckResult.NotModified(releaseV2, "updated", snapshotV2) }
        cooled.checkNow()
        assertEquals("v2" to snapshotV2, requests.last())
        assertEquals(UpdateStatus.Available(releaseV2), cooled.status.value)
        assertNull(cooled.startupNotice.value)
        now += 86_400_000
        val next = model()
        assertEquals("updated" to snapshotV2, requests.last())
        assertEquals(releaseV2, next.startupNotice.value)
        assertEquals(now, next.lastCheckedAtMillis.value)
        next.dismissStartupNotice()
        assertNull(next.startupNotice.value)
    }

    @Test
    fun currentAndNoReleaseTransitions() {
        val vm = model(installedVersion = "1.0.0")
        response = { ReleaseCheckResult.Fetched(releaseV1, "v1", snapshotV1) }
        vm.checkNow()
        assertEquals(UpdateStatus.Current, vm.status.value)
        assertEquals(now, vm.lastCheckedAtMillis.value)

        response = { ReleaseCheckResult.NoRelease }
        vm.checkNow()
        assertEquals(UpdateStatus.NoRelease, vm.status.value)
    }

    @Test
    fun rateLimitBackoffSuppressesBothManualAndStartupChecksUntilReset() {
        val resetAt = now + 120_000L
        val vm = model()
        response = { ReleaseCheckResult.Failed(ReleaseFailure.RateLimited(resetAt)) }
        vm.checkNow()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.RateLimited(resetAt)), vm.status.value)
        assertEquals(resetAt, vm.rateLimitResetAtMillis.value)
        assertEquals(1, requests.size)

        vm.setCheckOnStartup(true)
        now += 60_000L
        val reopened = model()
        assertEquals(resetAt, reopened.rateLimitResetAtMillis.value)
        assertEquals(1, requests.size)

        reopened.checkNow()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.RateLimited(resetAt)), reopened.status.value)
        assertEquals(1, requests.size)

        now = resetAt
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        reopened.checkNow()
        assertEquals(2, requests.size)
        assertNull(reopened.rateLimitResetAtMillis.value)
        assertEquals(UpdateStatus.Available(releaseV2), reopened.status.value)
    }

    @Test
    fun skippedVersionSuppressesStartupPromptsOnlyAndClearsOnNewerRelease() {
        val vm = model()
        vm.setCheckOnStartup(true)
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)

        vm.skipVersion("v2.0.0")
        now += 86_400_000L
        val sameRelease = model()
        assertEquals(UpdateStatus.Available(releaseV2), sameRelease.status.value)
        assertNull(sameRelease.startupNotice.value)

        // Manual check ignores skippedUpdateVersion.
        sameRelease.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), sameRelease.status.value)

        // Strictly newer release clears skip and shows startup notice again.
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        now += 86_400_000L
        val newerRelease = model()
        assertEquals(UpdateStatus.Available(releaseV3), newerRelease.status.value)
        assertEquals(releaseV3, newerRelease.startupNotice.value)

        // Confirm skip was cleared by checking v2 is no longer suppressed after going back.
        val state = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertNull(state.skippedUpdateVersion)
    }

    @Test
    fun skippingActiveStartupReleaseDismissesItsNotice() {
        val vm = model()
        vm.setCheckOnStartup(true)
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        val shown = model()
        assertEquals(releaseV2, shown.startupNotice.value)

        shown.skipVersion("v2.0.0")
        assertNull(shown.startupNotice.value)
        val persisted = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertEquals("v2.0.0", persisted.skippedUpdateVersion)
    }

    @Test
    fun downloadProgressVerifyingSingleFlightAndCancel() {
        val vm = model()
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)

        val finish = CompletableDeferred<UpdateDownloadResult>()
        lateinit var emitProgress: (Long, Long) -> Unit
        lateinit var emitVerifying: () -> Unit
        var downloadCalls = 0

        downloader = { _, onProgress, onVerifying ->
            downloadCalls++
            emitProgress = onProgress
            emitVerifying = onVerifying
            finish.await()
        }

        vm.startDownload()
        vm.startDownload() // single-flight duplicate tap ignored
        assertEquals(1, downloadCalls)
        assertEquals(UpdateStatus.Downloading(releaseV2, 0L, 1000L), vm.status.value)

        emitProgress(450L, 1000L)
        assertEquals(UpdateStatus.Downloading(releaseV2, 450L, 1000L), vm.status.value)

        emitVerifying()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)

        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = true
        finish.complete(UpdateDownloadResult.Ready(apk))
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(1, installerLaunchCount)

        // Cancel test on a fresh download
        val cancelGate = CompletableDeferred<UpdateDownloadResult>()
        downloader = { _, _, _ -> cancelGate.await() }
        vm.startDownload()
        assertTrue(vm.status.value is UpdateStatus.Downloading)
        vm.cancelDownload()
        assertEquals(1, cancelCalls)
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)
    }

    @Test
    fun allClassifiedFailuresPreserveExpectedRecoverySemantics() {
        val vm = model()

        // 1. Network failure on check
        response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("timeout")) }
        vm.checkNow()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.Network), vm.status.value)

        // 2. Invalid release metadata
        response = { ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("missing digest")) }
        vm.checkNow()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.InvalidRelease), vm.status.value)

        // Fetch valid release for download error checks
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()

        // 3. Insufficient storage
        downloader = { _, _, _ -> UpdateDownloadResult.InsufficientStorage(requiredBytes = 50_000L, availableBytes = 10_000L) }
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.InsufficientStorage(50_000L, 10_000L), releaseV2),
            vm.status.value,
        )

        // 4. Integrity mismatch (no bypass, pending install cleared)
        downloader = { _, _, _ -> UpdateDownloadResult.IntegrityFailed("sha256 mismatch") }
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, releaseV2),
            vm.status.value,
        )

        // 5. Permission Settings unavailable keeps verified APK ready
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)

        settingsLaunchResult = UpdateLaunchResult.Unavailable
        vm.openInstallPermissionSettings()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.InstallPermissionUnavailable, releaseV2, apk),
            vm.status.value,
        )
        assertTrue(apk.isFile)
        val afterUnavailable = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertFalse(afterUnavailable.pendingInstallAwaitingPermission)

        // 6. Installer launch failure keeps verified APK ready for retry
        canInstall = true
        installerLaunchResult = UpdateLaunchResult.Unavailable
        vm.installReady()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.InstallerLaunchFailed, releaseV2, apk),
            vm.status.value,
        )
        assertTrue(apk.isFile)

        // Retrying succeeds once installer becomes available
        installerLaunchResult = UpdateLaunchResult.Launched
        vm.retry()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(2, installerLaunchCount)
    }

    @Test
    fun cancelThenRestartIgnoresOldDownloadCompletionsAndStaleProgress() {
        val vm = model(host = null)
        vm.checkNow()
        val oldGate = CompletableDeferred<UpdateDownloadResult>()
        val newGate = CompletableDeferred<UpdateDownloadResult>()
        var oldProgress: (Long, Long) -> Unit = { _, _ -> }
        var downloadCalls = 0
        downloader = { _, onProgress, _ ->
            downloadCalls++
            if (downloadCalls == 1) {
                oldProgress = onProgress
                withContext(NonCancellable) { oldGate.await() }
            } else {
                newGate.await()
            }
        }
        vm.startDownload()
        vm.cancelDownload()
        vm.startDownload()
        assertEquals(1, downloadCalls)

        val oldApk = createApkFile("old.apk")
        oldGate.complete(UpdateDownloadResult.Ready(oldApk))
        assertEquals(2, downloadCalls)
        assertEquals(UpdateStatus.Downloading(releaseV2, 0L, 1000L), vm.status.value)
        oldProgress(999L, 1000L)
        assertEquals(UpdateStatus.Downloading(releaseV2, 0L, 1000L), vm.status.value)

        val newApk = createApkFile("Exyz-v2.0.0.apk")
        newGate.complete(UpdateDownloadResult.Ready(newApk))
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, newApk), vm.status.value)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun duplicateInstallTapsShareOneInFlightVerification() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()

        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.installReady()
        vm.installReady()
        gate.complete(Unit)
        assertEquals(2, installerLaunchCount) // one launch from download completion, one from the coalesced taps
    }

    @Test
    fun apkCdn429DoesNotCreateGitHubApiQuotaCooldown() {
        val vm = model()
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Failed("HTTP 429", httpCode = 429) }
        vm.startDownload()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.Network, releaseV2), vm.status.value)
        assertNull(vm.rateLimitResetAtMillis.value)
        val persisted = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertNull(persisted.updateRateLimitResetAtMillis)

        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)
    }

    @Test
    fun datastoreWriteFailureDoesNotCrashUpdateActions() {
        val brokenStore = SettingsRepository(FailingWritePreferencesDataStore(), scope)
        val vm = model(storeOverride = brokenStore)
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)
        vm.skipVersion("v2.0.0")

        val apk = createApkFile("Exyz-v2.0.0.apk")
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        vm.onHostResumed()
        assertTrue(apk.isFile)
    }

    private class FailingWritePreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = throw IOException("disk full")
    }

    @Test
    fun backgroundDownloadFinishesInReadyToInstallWhenHostIsPaused() {
        val vm = model(host = null)
        vm.checkNow()
        val apk = createApkFile("Exyz-v2.0.0.apk")
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(0, installerLaunchCount)
        val persisted = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertEquals("v2.0.0", persisted.pendingInstallTag)
        assertEquals(apk.absolutePath, persisted.pendingInstallApkPath)
        assertFalse(persisted.pendingInstallAwaitingPermission)
    }

    @Test
    fun overlappingResumeCallbacksLaunchInstallerAtMostOnce() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        first.openInstallPermissionSettings()

        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        val recreated = model()
        recreated.onHostResumed()
        recreated.onHostResumed()
        gate.complete(Unit)

        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), recreated.status.value)
    }

    @Test
    fun startupFailureStartsCooldownAndExpiredCooldownChecksPastPendingApk() {
        val first = model()
        first.setCheckOnStartup(true)
        response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("timeout")) }
        val failing = model()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.Network), failing.status.value)
        val failedCheckCount = requests.size
        assertEquals(now, failing.lastCheckedAtMillis.value)

        now += 86_399_999L
        model()
        assertEquals(failedCheckCount, requests.size)

        now += 1L
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        val expired = model()
        assertEquals(failedCheckCount + 1, requests.size)
        assertEquals(UpdateStatus.Available(releaseV3), expired.status.value)
    }

    @Test
    fun expiredCooldownChecksAndUpgradesPendingApk() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.setCheckOnStartup(true)
        canInstall = true
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.checkNow()
        first.startDownload()
        val ready = model()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), ready.status.value)

        now += 86_400_000L
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        val upgraded = model()
        assertEquals(UpdateStatus.Available(releaseV3), upgraded.status.value)
        assertEquals(releaseV3, upgraded.startupNotice.value)
    }

    @Test
    fun permissionSettingsPersistsPendingInstallAndAutoResumesAtMostOnceAcrossProcessDeath() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()

        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), first.status.value)

        first.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)
        val persisted = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertEquals("v2.0.0", persisted.pendingInstallTag)
        assertEquals(apk.absolutePath, persisted.pendingInstallApkPath)
        assertTrue(persisted.pendingInstallAwaitingPermission)

        // Simulate process death + recreation after user grants permission in Settings.
        canInstall = true
        val recreated = model()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), recreated.status.value)
        recreated.onHostResumed()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), recreated.status.value)
        assertEquals(1, installerLaunchCount)
        assertFalse(recreated.permissionDenied.value)

        // Second onResume MUST NOT auto-launch installer again.
        recreated.onHostResumed()
        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), recreated.status.value)
    }

    @Test
    fun deniedPermissionOnResumeDoesNotLoopSettingsAndStaysReadyToInstall() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()

        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)

        // User returns without granting install permission.
        vm.onHostResumed()
        assertEquals(1, settingsLaunchCount) // no Settings loop
        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertTrue(vm.permissionDenied.value)

        // Another resume stays quiet in ReadyToInstall without re-downloading.
        vm.onHostResumed()
        assertEquals(1, settingsLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun tamperedPendingApkOnResumeIsDeletedAndReportsIntegrityMismatch() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()

        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()

        // Tamper verification fails on return from Settings.
        verifyResult = { _, _ -> false }
        canInstall = true
        vm.onHostResumed()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, releaseV2), vm.status.value)
        assertFalse(apk.exists())
        assertEquals(0, installerLaunchCount)
        val cleared = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertNull(cleared.pendingInstallTag)
        assertNull(cleared.pendingInstallApkPath)
        assertFalse(cleared.pendingInstallAwaitingPermission)
    }

    @Test
    fun processDeathWhenAlreadyVerifiedRestoresReadyToInstallWithoutReDownloading() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()
        canInstall = true
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        assertEquals(1, installerLaunchCount)

        // Process recreated while installer was cancelled/closed.
        val recreated = model()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), recreated.status.value)
        assertEquals(1, installerLaunchCount) // does not auto-launch
    }

    @Test
    fun pendingInstallClearedWhenAppVersionAlreadyUpdated() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model(installedVersion = "1.0.0")
        first.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        first.openInstallPermissionSettings()

        val upgraded = model(installedVersion = "2.0.0")
        upgraded.onHostResumed()
        val state = kotlinx.coroutines.runBlocking { store.readUpdateCheckState() }
        assertNull(state.pendingInstallTag)
        assertNull(state.pendingInstallApkPath)
        assertFalse(state.pendingInstallAwaitingPermission)
    }
}
