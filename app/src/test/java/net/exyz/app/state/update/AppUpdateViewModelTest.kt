package net.exyz.app.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import com.sun.net.httpserver.HttpServer
import net.exyz.app.BuildConfig
import net.exyz.app.data.ApkIdentity
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppRelease
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.ReleaseFailure
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.data.decodeCachedRelease
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestName
import java.io.File

class AppUpdateViewModelTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @get:Rule
    val testName = TestName()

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
    @Volatile private var settingsLaunchCount = 0
    @Volatile private var installerLaunchCount = 0
    private val firstLaunch = CompletableDeferred<File>()

    private val fakeHost = object : UpdateInstallHost {
        override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
            settingsLaunchCount++
            return settingsLaunchResult
        }
        override fun launchInstaller(apkFile: File): UpdateLaunchResult {
            installerLaunchCount++
            firstLaunch.complete(apkFile)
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

    private suspend fun <T : Any> AppUpdateViewModel.awaitUpdate(
        expected: String,
        repository: SettingsRepository = store,
        timeoutMillis: Long = 5_000,
        block: suspend () -> T,
    ): T {
        val result = withTimeoutOrNull(timeoutMillis) { block() }
        if (result != null) return result
        val last = status.value.javaClass.simpleName
        val record = withTimeoutOrNull(1_000) { repository.readUpdateCheckState() }
        throw AssertionError(
            "${testName.methodName} expected=$expected last=$last " +
                "snapshot=${record?.let { it.cachedUpdateReleaseJson != null }} " +
                "pending=${record?.let { it.pendingInstallApkPath != null || it.pendingInstallTag != null }} " +
                "awaitingPermission=${record?.pendingInstallAwaitingPermission} " +
                "settings=$settingsLaunchCount installers=$installerLaunchCount",
        )
    }

    private suspend fun CoroutineScope.awaitModelActions(
        vm: AppUpdateViewModel,
        expected: String,
        repository: SettingsRepository = store,
    ) {
        val actions = coroutineContext.job.children.toList()
        vm.awaitUpdate(expected, repository) { actions.joinAll() }
    }

    private suspend inline fun <reified T : UpdateStatus> AppUpdateViewModel.awaitStatus(
        repository: SettingsRepository = store,
        noinline predicate: (UpdateStatus) -> Boolean = { it is T },
    ): UpdateStatus = awaitUpdate(T::class.java.simpleName, repository) { status.first(predicate) }

    @Test
    fun updateTimeoutReportsOnlyStateClassesPersistenceAndActionCounts() {
        val vm = model()
        val apk = createApkFile("private-path.apk")
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        val missingEvent = CompletableDeferred<Unit>()
        val failure = assertThrows(AssertionError::class.java) {
            kotlinx.coroutines.runBlocking {
                vm.awaitUpdate("PermissionRequired", timeoutMillis = 0) { missingEvent.await() }
            }
        }
        assertEquals(
            "updateTimeoutReportsOnlyStateClassesPersistenceAndActionCounts expected=PermissionRequired " +
                "last=ReadyToInstall snapshot=true pending=true awaitingPermission=false settings=0 installers=1",
            failure.message,
        )
    }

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
    fun lateStartupRevalidationCannotReplaceTheManualChecksNewerPendingApk() = kotlinx.coroutines.runBlocking {
        val previous = model(host = null)
        val old = createApkFile("old.apk")
        previous.setCheckOnStartup(true)
        previous.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(old) }
        previous.startDownload()
        now += 86_400_000L

        val startup = CompletableDeferred<ReleaseCheckResult>()
        response = { startup.await() }
        val vm = model()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, old), vm.status.value)
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        vm.checkNow()
        val current = createApkFile("current.apk")
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(current) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        startup.complete(ReleaseCheckResult.NotModified(releaseV2, "late", snapshotV2))

        assertEquals(UpdateStatus.PermissionRequired(releaseV3, current), vm.status.value)
        assertNull(vm.startupNotice.value)
        val saved = store.readUpdateCheckState()
        assertEquals("v3", saved.lastUpdateEtag)
        assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
        assertEquals(releaseV3.tag, saved.pendingInstallTag)
        assertEquals(current.absolutePath, saved.pendingInstallApkPath)
        assertTrue(saved.pendingInstallAwaitingPermission)
        assertTrue(current.isFile)
        assertEquals(1, settingsLaunchCount)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun newerReleaseSupersedesPermissionReturnEvenWhenSnapshotWriteFails() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model(storeOverride = repository)
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)

        preferences.reject = "cached_update_release_json"
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
        assertFalse(vm.permissionDenied.value)

        canInstall = true
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)

        // Even if the server later reverts to v2, the invalidated pre-v3 marker must not replay.
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2-again", snapshotV2) }
        preferences.reject = null
        vm.checkNow()
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun newerReleaseDuringVerificationPreventsOldInstallSettingsAndResumeLaunches() = kotlinx.coroutines.runBlocking {
        // (a) onHostResumed suspended in verifyCachedApk while checkNow discovers v3.
        run {
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val apk = createApkFile("resume-superseded.apk")
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            val vm = model(storeOverride = repository)
            vm.checkNow()
            canInstall = false
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            vm.openInstallPermissionSettings()

            canInstall = true
            val gate = CompletableDeferred<Unit>()
            val fetchStarted = CompletableDeferred<Unit>()
            verifyGate = gate
            response = {
                fetchStarted.complete(Unit)
                ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3)
            }
            vm.onHostResumed()
            verifyGate = null
            vm.checkNow()
            vm.awaitUpdate("Available release fetch started", repository) { fetchStarted.await() }
            gate.complete(Unit)

            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }

        // (b) installReady suspended in verifyCachedApk while an in-flight startup check discovers v3.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val apk = createApkFile("install-superseded.apk")
            canInstall = true
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            val setup = model(host = null, storeOverride = repository)
            setup.setCheckOnStartup(true)
            setup.checkNow()
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            setup.startDownload()
            now += 86_400_000L

            val startupGate = CompletableDeferred<ReleaseCheckResult>()
            response = { startupGate.await() }
            val vm = model(storeOverride = repository)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)

            val gate = CompletableDeferred<Unit>()
            verifyGate = gate
            vm.installReady()
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            verifyGate = null
            startupGate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
            gate.complete(Unit)

            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
        }

        // (c) openInstallPermissionSettings suspended in verifyCachedApk while an in-flight startup check discovers v3.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val apk = createApkFile("settings-superseded.apk")
            canInstall = false
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            val setup = model(host = null, storeOverride = repository)
            setup.setCheckOnStartup(true)
            setup.checkNow()
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            setup.startDownload()
            now += 86_400_000L

            val startupGate = CompletableDeferred<ReleaseCheckResult>()
            response = { startupGate.await() }
            val vm = model(storeOverride = repository)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)

            val gate = CompletableDeferred<Unit>()
            verifyGate = gate
            vm.openInstallPermissionSettings()
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            verifyGate = null
            startupGate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
            gate.complete(Unit)

            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, settingsLaunchCount)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }
    }

    @Test
    fun sameTagChangedSizeOrSha256RejectsStaleBytesWhileUnchangedRemainsUsable() = kotlinx.coroutines.runBlocking {
        val payload = ByteArray(1024) { 'a'.code.toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload).joinToString("") { "%02x".format(it) }
        val altPayload = ByteArray(1024) { 'z'.code.toByte() }
        val altSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(altPayload).joinToString("") { "%02x".format(it) }
        val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
        val candidate = installed.copy(versionName = "2.0.0", versionCode = 2L)
        val realDownloader = AppUpdateDownloader(
            httpClient = OkHttpClient(),
            cacheDir = tempDir.root,
            inspector = ApkInspector({ installed }, { candidate }),
            allowCleartextForTesting = true,
        )
        fun snap(size: Long, digest: String) =
            """{"tag":"v2.0.0","htmlUrl":"https://example.com/v2.0.0","asset":{"name":"Exyz-v2.0.0.apk","downloadUrl":"https://example.com/v2.0.0.apk","sizeBytes":$size,"sha256":"$digest","digestSource":"NATIVE_DIGEST"}}"""

        val unchangedJson = snap(payload.size.toLong(), sha)
        val unchangedRelease = checkNotNull(decodeCachedRelease(unchangedJson))
        val altDigestJson = snap(payload.size.toLong(), altSha)
        val altDigestRelease = checkNotNull(decodeCachedRelease(altDigestJson))
        val altSizeJson = snap(payload.size.toLong() + 16L, sha)
        val altSizeRelease = checkNotNull(decodeCachedRelease(altSizeJson))

        var settingsOpened = CompletableDeferred<Unit>()
        val host = object : UpdateInstallHost by fakeHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                val result = fakeHost.openUnknownAppSourcesSettings()
                settingsOpened.complete(Unit)
                return result
            }
        }
        fun realVm(repository: SettingsRepository) = AppUpdateViewModel(
            store = repository,
            gateway = { etag, cached ->
                requests += etag to cached
                response()
            },
            downloadApk = { release, onProgress, onVerifying ->
                downloader(release, onProgress, onVerifying)
            },
            cancelActiveDownload = { cancelCalls++ },
            verifyCachedApk = realDownloader::verifyCachedApk,
            releaseFinalizedFile = realDownloader::releaseFinalizedFile,
            cleanupStaleFiles = realDownloader::cleanupStaleFiles,
            apkCache = realDownloader,
            canRequestPackageInstalls = { canInstall },
            installHost = host,
            clock = { now },
            installedVersion = "1.0.0",
            coroutineScope = this,
        )

        // 1. Unchanged package stays usable across new ETag.
        run {
            val apk = File(tempDir.root, "updates/Exyz-v2.0.0.apk").apply {
                parentFile?.mkdirs()
                writeBytes(payload)
            }
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val vm = realVm(repository)
            response = { ReleaseCheckResult.Fetched(unchangedRelease, "etag-1", unchangedJson) }
            vm.checkNow()
            awaitModelActions(vm, "Available before download", repository)
            canInstall = false
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            awaitModelActions(vm, "PermissionRequired after download", repository)
            vm.openInstallPermissionSettings()
            vm.awaitUpdate("PermissionRequired settings opened", repository) { settingsOpened.await() }
            awaitModelActions(vm, "PermissionRequired after settings launch", repository)
            assertEquals(1, settingsLaunchCount)

            response = { ReleaseCheckResult.Fetched(unchangedRelease, "etag-2", unchangedJson) }
            vm.checkNow()
            vm.awaitStatus<UpdateStatus.PermissionRequired>(repository) { it == UpdateStatus.PermissionRequired(unchangedRelease, apk) }
            awaitModelActions(vm, "PermissionRequired after unchanged release check", repository)
            assertEquals(UpdateStatus.PermissionRequired(unchangedRelease, apk), vm.status.value)
            assertTrue(apk.isFile)
            assertEquals(unchangedRelease.tag, repository.readUpdateCheckState().pendingInstallTag)
        }

        // 2. Same tag with changed SHA-256 (same size) rejects stale bytes and offers fresh download.
        run {
            settingsOpened = CompletableDeferred()
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val apk = File(tempDir.root, "updates/Exyz-v2.0.0.apk").apply {
                parentFile?.mkdirs()
                writeBytes(payload)
            }
            val preferences = FaultyPreferences()
            val repository = SettingsRepository(preferences, scope)
            val vm = realVm(repository)
            response = { ReleaseCheckResult.Fetched(unchangedRelease, "etag-1", unchangedJson) }
            vm.checkNow()
            awaitModelActions(vm, "Available before download", repository)
            canInstall = false
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            awaitModelActions(vm, "PermissionRequired after download", repository)
            vm.openInstallPermissionSettings()
            vm.awaitUpdate("PermissionRequired settings opened", repository) { settingsOpened.await() }
            awaitModelActions(vm, "PermissionRequired after settings launch", repository)

            // Even if persisting the new snapshot fails, old permission marker must not launch stale bytes.
            preferences.reject = "cached_update_release_json"
            response = { ReleaseCheckResult.Fetched(altDigestRelease, "etag-digest", altDigestJson) }
            vm.checkNow()
            vm.awaitStatus<UpdateStatus.Available>(repository) { it == UpdateStatus.Available(altDigestRelease) }
            awaitModelActions(vm, "Available after changed digest check", repository)
            assertEquals(UpdateStatus.Available(altDigestRelease), vm.status.value)
            assertFalse(apk.exists())
            assertFalse(vm.permissionDenied.value)
            canInstall = true
            vm.onHostResumed()
            assertEquals(0, installerLaunchCount)

            preferences.reject = null
            vm.checkNow()
            vm.awaitStatus<UpdateStatus.Available>(repository) { it == UpdateStatus.Available(altDigestRelease) }
            awaitModelActions(vm, "Available after changed digest check", repository)
            assertEquals(UpdateStatus.Available(altDigestRelease), vm.status.value)
            val saved = repository.readUpdateCheckState()
            assertEquals(altDigestJson, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertNull(saved.pendingInstallApkPath)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }

        // 3. Same tag with changed sizeBytes rejects stale bytes and offers fresh download.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val apk = File(tempDir.root, "updates/Exyz-v2.0.0.apk").apply {
                parentFile?.mkdirs()
                writeBytes(payload)
            }
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val vm = realVm(repository)
            response = { ReleaseCheckResult.Fetched(unchangedRelease, "etag-1", unchangedJson) }
            vm.checkNow()
            awaitModelActions(vm, "Available before download", repository)
            canInstall = true
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            assertEquals(apk, vm.awaitUpdate("ReadyToInstall installer launch", repository) { firstLaunch.await() })
            awaitModelActions(vm, "ReadyToInstall after dispatch", repository)
            assertEquals(1, installerLaunchCount)

            response = { ReleaseCheckResult.Fetched(altSizeRelease, "etag-size", altSizeJson) }
            vm.checkNow()
            vm.awaitStatus<UpdateStatus.Available>(repository) { it == UpdateStatus.Available(altSizeRelease) }
            assertEquals(UpdateStatus.Available(altSizeRelease), vm.status.value)
            assertTrue(apk.exists())
            assertEquals(1, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(altSizeJson, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertNull(saved.pendingInstallApkPath)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }
    }

    @Test
    fun lateSupersededDownloadCannotPublishStateOrReleaseCurrentFile() = kotlinx.coroutines.runBlocking {
        val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val releasedFiles = mutableListOf<File>()
        val vm = AppUpdateViewModel(
            store = repository,
            gateway = { etag, cached ->
                requests += etag to cached
                response()
            },
            downloadApk = { release, onProgress, onVerifying ->
                downloader(release, onProgress, onVerifying)
            },
            cancelActiveDownload = { cancelCalls++ },
            verifyCachedApk = { file, _, _, _ -> file.isFile },
            releaseFinalizedFile = { releasedFiles += it },
            canRequestPackageInstalls = { true },
            installHost = fakeHost,
            clock = { now },
            installedVersion = "1.0.0",
            coroutineScope = scope,
        )
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()

        val oldGate = CompletableDeferred<UpdateDownloadResult>()
        val newGate = CompletableDeferred<UpdateDownloadResult>()
        var oldProgress: (Long, Long) -> Unit = { _, _ -> }
        var oldVerifying: () -> Unit = {}
        var calls = 0
        downloader = { _, onProgress, onVerifying ->
            calls++
            if (calls == 1) {
                oldProgress = onProgress
                oldVerifying = onVerifying
                withContext(NonCancellable) { oldGate.await() }
            } else {
                newGate.await()
            }
        }
        vm.startDownload()
        vm.cancelDownload()
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        vm.checkNow()
        vm.startDownload()

        val sameFile = createApkFile("shared-update.apk")
        oldProgress(999L, 1000L)
        oldVerifying()
        oldGate.complete(UpdateDownloadResult.Ready(sameFile))
        assertEquals(UpdateStatus.Downloading(releaseV3, 0L, 1000L), vm.status.value)
        assertEquals(0, installerLaunchCount)

        releasedFiles.clear()
        newGate.complete(UpdateDownloadResult.Ready(sameFile))
        assertEquals(UpdateStatus.ReadyToInstall(releaseV3, sameFile), vm.status.value)
        assertEquals(1, installerLaunchCount)
        val saved = repository.readUpdateCheckState()
        assertEquals(releaseV3.tag, saved.pendingInstallTag)
        assertEquals(sameFile.absolutePath, saved.pendingInstallApkPath)

        // Late IntegrityFailed after cancel+restart cannot clear the current pending record.
        val failGate = CompletableDeferred<UpdateDownloadResult>()
        val restartGate = CompletableDeferred<UpdateDownloadResult>()
        var failCalls = 0
        downloader = { _, _, _ ->
            failCalls++
            if (failCalls == 1) withContext(NonCancellable) { failGate.await() } else restartGate.await()
        }
        vm.startDownload()
        vm.cancelDownload()
        vm.startDownload()
        failGate.complete(UpdateDownloadResult.IntegrityFailed("old failure"))
        assertEquals(UpdateStatus.Downloading(releaseV3, 0L, 1000L), vm.status.value)
        assertEquals(releaseV3.tag, repository.readUpdateCheckState().pendingInstallTag)
        val finalApk = createApkFile("final-v3.apk")
        restartGate.complete(UpdateDownloadResult.Ready(finalApk))
        assertEquals(UpdateStatus.ReadyToInstall(releaseV3, finalApk), vm.status.value)
        assertEquals(finalApk.absolutePath, repository.readUpdateCheckState().pendingInstallApkPath)
    }

    @Test
    fun lateStartupCheckCannotWipePermissionMarkerSavedWhileNetworkCallWasInFlight() = kotlinx.coroutines.runBlocking {
        val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
        val setup = model(host = null, storeOverride = repository)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        setup.setCheckOnStartup(true)
        setup.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        setup.startDownload()
        now += 86_400_000L

        val startupGate = CompletableDeferred<ReleaseCheckResult>()
        response = { startupGate.await() }
        val vm = model(storeOverride = repository)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)

        // User requests install permission while startup revalidation is still in flight.
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)

        startupGate.complete(ReleaseCheckResult.NotModified(releaseV2, "v2-revalidated", snapshotV2))
        val saved = repository.readUpdateCheckState()
        assertTrue(saved.pendingInstallAwaitingPermission)
        assertEquals(releaseV2.tag, saved.pendingInstallTag)
        assertEquals(apk.absolutePath, saved.pendingInstallApkPath)
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)

        canInstall = true
        vm.onHostResumed()
        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun inFlightStartupCheckCannotOverrideRetrySaveInVerifyingState() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val setupApk = createApkFile("setup-retry-verifying.apk")
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(setupApk) }
        val setup = model(host = null, storeOverride = repository)
        setup.setCheckOnStartup(true)
        setup.checkNow()
        setup.startDownload()
        now += 86_400_000L

        val startupGate = CompletableDeferred<ReleaseCheckResult>()
        response = { startupGate.await() }
        val vm = model(storeOverride = repository)
        val apk = createApkFile("retry-protected.apk")
        preferences.reject = "pending_update_apk_path"
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), releaseV2, apk),
            vm.status.value,
        )

        val retryGate = CompletableDeferred<ReleaseCheckResult>()
        response = { retryGate.await() }
        preferences.reject = null
        vm.retry()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)

        startupGate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)

        retryGate.complete(ReleaseCheckResult.Fetched(releaseV2, "v2-confirmed", snapshotV2))
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(1, installerLaunchCount)
        assertEquals(apk.absolutePath, repository.readUpdateCheckState().pendingInstallApkPath)
    }

    @Test
    fun olderResumeCannotConsumeNewerReleasePermissionHandoff() = kotlinx.coroutines.runBlocking {
        val gatedStore = GatedPreferences()
        val repository = SettingsRepository(gatedStore, scope)
        val oldApk = createApkFile("old-v2.apk")
        val newApk = createApkFile("new-v3.apk")
        val vm = model(storeOverride = repository)
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        vm.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(oldApk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)

        // Intercept the claim write of the old resume and commit a newer release handoff underneath.
        val claimEntered = CompletableDeferred<Unit>()
        val allowClaim = CompletableDeferred<Unit>()
        gatedStore.beforeUpdate = {
            if (!claimEntered.isCompleted) {
                claimEntered.complete(Unit)
                allowClaim.await()
            }
        }
        canInstall = true
        vm.onHostResumed()
        vm.awaitUpdate("Verifying permission claim write", repository) { claimEntered.await() }
        vm.installReady()
        vm.onHostResumed()
        gatedStore.replaceWith {
            it.toMutablePreferences().apply {
                this[androidx.datastore.preferences.core.stringPreferencesKey("cached_update_release_json")] = snapshotV3
                this[androidx.datastore.preferences.core.stringPreferencesKey("pending_update_install_tag")] = releaseV3.tag
                this[androidx.datastore.preferences.core.stringPreferencesKey("pending_update_apk_path")] = newApk.absolutePath
                this[androidx.datastore.preferences.core.booleanPreferencesKey("pending_update_awaiting_permission")] = true
            }
        }
        gatedStore.beforeUpdate = null
        allowClaim.complete(Unit)

        val saved = repository.readUpdateCheckState()
        assertEquals(releaseV3.tag, saved.pendingInstallTag)
        assertEquals(newApk.absolutePath, saved.pendingInstallApkPath)
        assertTrue(saved.pendingInstallAwaitingPermission)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun newerReleaseCheckWaitingForMutexSupersedesActiveDownloadAndCandidateRecovery() = kotlinx.coroutines.runBlocking {
        // (a) In-flight startup check discovers v3 while v2 download is active; late v2 completion is ignored.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            cancelCalls = 0
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val setupApk = createApkFile("setup-v2.apk")
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            val setup = model(host = null, storeOverride = repository)
            setup.setCheckOnStartup(true)
            setup.checkNow()
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(setupApk) }
            setup.startDownload()
            now += 86_400_000L

            val startupGate = CompletableDeferred<ReleaseCheckResult>()
            response = { startupGate.await() }
            val vm = model(storeOverride = repository)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, setupApk), vm.status.value)

            val downloadGate = CompletableDeferred<UpdateDownloadResult>()
            downloader = { _, _, _ -> withContext(NonCancellable) { downloadGate.await() } }
            vm.startDownload()
            assertTrue(vm.status.value is UpdateStatus.Downloading)

            startupGate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
            assertEquals(1, cancelCalls)
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)

            val lateApk = createApkFile("late-v2.apk")
            downloadGate.complete(UpdateDownloadResult.Ready(lateApk))
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
        }

        // (b) Newer release arriving while candidate recovery verification is suspended aborts recovery cleanly.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val v2Candidate = createApkFile("Exyz-v2.0.0.apk")
            repository.editUpdateCheckState {
                it.copy(
                    cachedUpdateReleaseJson = snapshotV2,
                    lastUpdateCheckAtMillis = now - 86_400_000L,
                )
            }
            repository.edit { it.copy(checkUpdatesOnStartup = true) }

            val verifyEntered = CompletableDeferred<Unit>()
            val allowVerify = CompletableDeferred<Unit>()
            var checkResponses = 0
            val startupGate = CompletableDeferred<ReleaseCheckResult>()
            val vm = AppUpdateViewModel(
                store = repository,
                gateway = { _, _ ->
                    checkResponses++
                    startupGate.await()
                },
                verifyCachedApk = { file, _, _, tag ->
                    if (tag == releaseV2.tag) {
                        verifyEntered.complete(Unit)
                        allowVerify.await()
                    }
                    file.isFile
                },
                findCandidateApk = { tag ->
                    if (tag == null || tag == releaseV2.tag) v2Candidate.takeIf { it.isFile } else null
                },
                canRequestPackageInstalls = { true },
                installHost = fakeHost,
                clock = { now },
                installedVersion = "1.0.0",
                coroutineScope = scope,
            )
            vm.awaitUpdate("Verifying candidate verification started", repository) { verifyEntered.await() }
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            // Complete restore verification, then startup check fetches v3; verify no old launch or stale record.
            allowVerify.complete(Unit)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, v2Candidate), vm.status.value)
            assertEquals(0, installerLaunchCount)

            startupGate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
            assertEquals(1, checkResponses)
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }

        // (c) Late startup v2 check cannot recover an offline v2 candidate after manual check already offered v3.
        run {
            settingsLaunchCount = 0
            installerLaunchCount = 0
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val v2Candidate = createApkFile("offline-v2-candidate.apk")
            repository.edit { it.copy(checkUpdatesOnStartup = true) }

            val startupGate = CompletableDeferred<ReleaseCheckResult>()
            var cleanedForTag: String? = null
            var fetchCount = 0
            val vm = AppUpdateViewModel(
                store = repository,
                gateway = { _, _ ->
                    fetchCount++
                    if (fetchCount == 1) startupGate.await()
                    else ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3)
                },
                verifyCachedApk = { file, _, _, _ -> file.isFile },
                findCandidateApk = { tag ->
                    if (tag == null || tag == releaseV2.tag) v2Candidate.takeIf { it.isFile } else null
                },
                cleanupStaleFiles = { tag ->
                    cleanedForTag = tag
                    if (tag != null && tag != releaseV2.tag) v2Candidate.delete()
                },
                canRequestPackageInstalls = { true },
                installHost = fakeHost,
                clock = { now },
                installedVersion = "1.0.0",
                coroutineScope = scope,
            )
            assertEquals(UpdateStatus.Failed(UpdateFailureReason.MetadataRequired), vm.status.value)

            vm.checkNow()
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(releaseV3.tag, cleanedForTag)
            assertFalse(v2Candidate.exists())

            startupGate.complete(ReleaseCheckResult.Fetched(releaseV2, "v2-late", snapshotV2))
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(0, installerLaunchCount)
            val saved = repository.readUpdateCheckState()
            assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
            assertNull(saved.pendingInstallTag)
            assertFalse(saved.pendingInstallAwaitingPermission)
        }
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
    fun reattachingDuringManualVerificationRequiresAnotherExplicitInstall() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model(host = null)
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.attachInstallHost(fakeHost)
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.installReady()
        vm.detachInstallHost(fakeHost)
        vm.attachInstallHost(fakeHost)
        vm.onHostResumed()
        gate.complete(Unit)

        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertTrue(apk.isFile)
        vm.installReady()
        assertEquals(1, installerLaunchCount)
        vm.onHostResumed()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(1, installerLaunchCount)
        vm.installReady()
        assertEquals(2, installerLaunchCount)
        assertTrue(apk.isFile)
    }
    @Test
    fun downloadVerificationDetachAndReattachSkipsAutoLaunchAndAllowsManualRetry() {
        val apk = createApkFile("Exyz-v2.0.0.apk")

        // Leaving during download and returning before verification still launches straight through.
        run {
            val vm = model(host = null)
            vm.checkNow()
            val verifyingGate = CompletableDeferred<Unit>()
            val finishGate = CompletableDeferred<UpdateDownloadResult>()
            downloader = { _, _, onVerifying ->
                verifyingGate.await()
                onVerifying()
                finishGate.await()
            }
            vm.attachInstallHost(fakeHost)
            vm.startDownload()
            vm.detachInstallHost(fakeHost)
            vm.attachInstallHost(fakeHost)
            verifyingGate.complete(Unit)
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            finishGate.complete(UpdateDownloadResult.Ready(apk))
            assertEquals(1, installerLaunchCount)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
            assertTrue(apk.isFile)
        }

        // Detaching and reattaching during verification requires an explicit install tap.
        run {
            installerLaunchCount = 0
            val vm = model(host = null)
            vm.checkNow()
            val finishGate = CompletableDeferred<UpdateDownloadResult>()
            downloader = { _, _, onVerifying ->
                onVerifying()
                finishGate.await()
            }
            vm.attachInstallHost(fakeHost)
            vm.startDownload()
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            vm.detachInstallHost(fakeHost)
            vm.attachInstallHost(fakeHost)
            vm.onHostResumed()
            finishGate.complete(UpdateDownloadResult.Ready(apk))
            assertEquals(0, installerLaunchCount)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
            assertTrue(apk.isFile)
            vm.installReady()
            assertEquals(1, installerLaunchCount)
        }

        // Without onVerifying callback, generation is captured when download starts.
        run {
            installerLaunchCount = 0
            val vm = model(host = null)
            vm.checkNow()
            val finishGate = CompletableDeferred<UpdateDownloadResult>()
            downloader = { _, _, _ -> finishGate.await() }
            vm.attachInstallHost(fakeHost)
            vm.startDownload()
            vm.detachInstallHost(fakeHost)
            vm.attachInstallHost(fakeHost)
            finishGate.complete(UpdateDownloadResult.Ready(apk))
            assertEquals(0, installerLaunchCount)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
            assertTrue(apk.isFile)
        }
    }

    @Test
    fun saveRetryDetachAndReattachSkipsAutoLaunchAndAllowsManualRetry() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
        val repository = SettingsRepository(preferences, scope)
        val vm = model(host = null, storeOverride = repository)
        vm.checkNow()
        val apk = createApkFile("retry-detach.apk")
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), releaseV2, apk),
            vm.status.value,
        )

        vm.attachInstallHost(fakeHost)
        preferences.reject = null
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.retry()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
        vm.detachInstallHost(fakeHost)
        vm.attachInstallHost(fakeHost)
        vm.onHostResumed()
        gate.complete(Unit)

        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertTrue(apk.isFile)
        vm.installReady()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun detachedHostDuringManualInstallSkipsLaunchAndPreservesApk() {
        val apk = createApkFile("detached-manual.apk")
        val vm = model()
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(1, installerLaunchCount)

        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.installReady()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
        vm.detachInstallHost(fakeHost)
        gate.complete(Unit)

        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertTrue(apk.isFile)
    }

    @Test
    fun duplicateInstallTapsStayBlockedDuringDownloadAndVerification() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()
        val downloadGate = CompletableDeferred<UpdateDownloadResult>()
        downloader = { _, _, _ -> downloadGate.await() }
        vm.startDownload()
        vm.installReady()
        assertEquals(0, verifyCalls)
        assertEquals(0, installerLaunchCount)

        downloadGate.complete(UpdateDownloadResult.Ready(apk))
        assertEquals(1, installerLaunchCount)

        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        val checksBefore = requests.size
        vm.installReady()
        vm.installReady()
        vm.startDownload()
        vm.checkNow()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
        assertEquals(1, verifyCalls)
        assertEquals(checksBefore, requests.size)
        assertEquals(1, installerLaunchCount)

        gate.complete(Unit)
        assertEquals(2, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun manualInstallRechecksPermissionAndRejectsMissingOrAlteredFile() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("recheck-manual.apk")
        val vm = model()
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        installerLaunchResult = UpdateLaunchResult.Unavailable
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.InstallerLaunchFailed, releaseV2, apk),
            vm.status.value,
        )
        assertEquals(1, installerLaunchCount)
        assertTrue(apk.isFile)

        // Revoked permission routes back to PermissionRequired without launching.
        canInstall = false
        vm.installReady()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)
        assertEquals(1, installerLaunchCount)
        assertTrue(apk.isFile)

        // Restored permission with tampered/missing APK rejects install and clears pending state.
        canInstall = true
        verifyResult = { _, _ -> false }
        vm.installReady()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, releaseV2), vm.status.value)
        assertFalse(apk.exists())
        assertEquals(1, installerLaunchCount)
        val cleared = store.readUpdateCheckState()
        assertNull(cleared.pendingInstallTag)
        assertNull(cleared.pendingInstallApkPath)
        assertFalse(cleared.pendingInstallAwaitingPermission)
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
    fun failedReleaseSnapshotNeedsExplicitSaveRetryBeforeInstallation() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val vm = model(storeOverride = repository)
        preferences.reject = "cached_update_release_json"
        vm.checkNow()
        assertEquals(UpdateStatus.Available(releaseV2), vm.status.value)
        vm.skipVersion("v2.0.0")

        val apk = createApkFile("Exyz-v2.0.0.apk")
        var downloads = 0
        downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.onHostResumed()
        vm.openInstallPermissionSettings()
        vm.installReady()
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), releaseV2, apk), vm.status.value)
        assertTrue(apk.isFile)
        val failed = repository.readUpdateCheckState()
        assertNull(failed.cachedUpdateReleaseJson)
        assertNull(failed.pendingInstallTag)

        val requestsBeforeRetry = requests.size
        preferences.reject = null
        vm.retry()
        assertEquals(requestsBeforeRetry + 1, requests.size)
        val saved = repository.readUpdateCheckState()
        assertEquals(snapshotV2, saved.cachedUpdateReleaseJson)
        assertEquals("v2", saved.lastUpdateEtag)
        assertEquals(releaseV2.tag, saved.skippedUpdateVersion)
        assertEquals(releaseV2.tag, saved.pendingInstallTag)
        assertEquals(apk.absolutePath, saved.pendingInstallApkPath)
        assertFalse(saved.pendingInstallAwaitingPermission)
        assertTrue(apk.isFile)
        assertEquals(1, downloads)
        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun pendingWriteInterruptionKeepsRetryEvenWhenTheRecordWasCommitted() = kotlinx.coroutines.runBlocking {
        for (committed in listOf(false, true)) {
            val preferences = FaultyPreferences().apply {
                reject = "pending_update_install_tag"
                afterCommit = committed
            }
            val repository = SettingsRepository(preferences, scope)
            val vm = model(storeOverride = repository)
            vm.checkNow()
            val apk = createApkFile("pending-$committed.apk")
            var downloads = 0
            downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            val failed = UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), releaseV2, apk)
            assertEquals(failed, vm.status.value)
            vm.startDownload()
            vm.openInstallPermissionSettings()
            vm.installReady()
            vm.onHostResumed()
            val durable = repository.readUpdateCheckState()
            assertEquals(snapshotV2, durable.cachedUpdateReleaseJson)
            assertEquals(if (committed) releaseV2.tag else null, durable.pendingInstallTag)
            assertEquals(if (committed) apk.absolutePath else null, durable.pendingInstallApkPath)
            assertTrue(apk.isFile)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)

            canInstall = false
            preferences.reject = null
            val gate = CompletableDeferred<Unit>()
            verifyGate = gate
            vm.retry()
            vm.retry()
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            assertEquals(0, installerLaunchCount)
            gate.complete(Unit)
            assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)
            assertEquals(1, downloads)
            assertEquals(0, settingsLaunchCount)
            assertEquals(0, installerLaunchCount)
            assertTrue(apk.isFile)
            val saved = repository.readUpdateCheckState()
            assertEquals(releaseV2.tag, saved.pendingInstallTag)
            assertEquals(apk.absolutePath, saved.pendingInstallApkPath)
            assertFalse(saved.pendingInstallAwaitingPermission)
            canInstall = true
        }
    }
    @Test
    fun failedReleaseSnapshotAfterCommitStillRequiresExplicitSaveRetry() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences().apply {
            reject = "cached_update_release_json"
            afterCommit = true
        }
        val repository = SettingsRepository(preferences, scope)
        val vm = model(storeOverride = repository)
        vm.checkNow()
        val apk = createApkFile("snapshot-after-commit.apk")
        var downloads = 0
        downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), releaseV2, apk),
            vm.status.value,
        )
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
        assertTrue(apk.isFile)
        assertEquals(snapshotV2, repository.readUpdateCheckState().cachedUpdateReleaseJson)
        assertNull(repository.readUpdateCheckState().pendingInstallTag)

        val requestsBeforeRetry = requests.size
        preferences.reject = null
        vm.retry()
        assertEquals(requestsBeforeRetry + 1, requests.size)
        assertEquals(1, downloads)
        assertEquals(1, installerLaunchCount)
        assertEquals(releaseV2.tag, repository.readUpdateCheckState().pendingInstallTag)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun saveRetryRechecksCurrentReleaseAndRejectsMissingAlteredOrSupersededApk() = kotlinx.coroutines.runBlocking {
        // 1. Missing/altered file blocks install and clears pending state.
        run {
            val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
            val repository = SettingsRepository(preferences, scope)
            val vm = model(storeOverride = repository)
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            vm.checkNow()
            val apk = createApkFile("missing-on-retry.apk")
            var downloads = 0
            downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), releaseV2, apk),
                vm.status.value,
            )
            apk.delete()
            preferences.reject = null
            vm.retry()
            assertEquals(UpdateStatus.Failed(UpdateFailureReason.PackageMissing, releaseV2), vm.status.value)
            assertEquals(1, downloads)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
            assertNull(repository.readUpdateCheckState().pendingInstallTag)
        }

        // 2. Same tag with changed digest rejects retained APK on retry.
        run {
            val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
            val repository = SettingsRepository(preferences, scope)
            val vm = model(storeOverride = repository)
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            vm.checkNow()
            val apk = createApkFile("same-tag-changed-digest.apk")
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            val changedSnapshot = snapshotV2.replace(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                "0000000000000000000000000000000000000000000000000000000000000000",
            )
            val changedRelease = checkNotNull(decodeCachedRelease(changedSnapshot))
            response = { ReleaseCheckResult.Fetched(changedRelease, "v2-changed", changedSnapshot) }
            verifyResult = { _, _ -> false }
            preferences.reject = null
            vm.retry()
            assertEquals(UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, changedRelease), vm.status.value)
            assertFalse(apk.exists())
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
            verifyResult = { file, _ -> file.isFile }
        }

        // 3. Newer Release supersedes pending save retry without installing old APK or auto-downloading.
        run {
            val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
            val repository = SettingsRepository(preferences, scope)
            val vm = model(storeOverride = repository)
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            vm.checkNow()
            val apk = createApkFile("superseded-on-retry.apk")
            var downloads = 0
            downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
            preferences.reject = null
            vm.retry()
            assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
            assertEquals(snapshotV3, repository.readUpdateCheckState().cachedUpdateReleaseJson)
            assertNull(repository.readUpdateCheckState().pendingInstallTag)
            assertEquals(1, downloads)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }

        // 4. Network failure during retry keeps SaveFailed and protects APK.
        run {
            val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
            val repository = SettingsRepository(preferences, scope)
            val vm = model(storeOverride = repository)
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            vm.checkNow()
            val apk = createApkFile("offline-on-retry.apk")
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            val expectedFailure = UpdateStatus.Failed(
                UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
                releaseV2,
                apk,
            )
            response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("offline")) }
            preferences.reject = null
            vm.retry()
            assertEquals(expectedFailure, vm.status.value)
            assertTrue(apk.isFile)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }
    }

    @Test
    fun startupCheckPreservesOnlySamePackageSaveFailure() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val startupGate = CompletableDeferred<ReleaseCheckResult>()
        response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
        val setupApk = createApkFile("setup-pending.apk")
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(setupApk) }
        val setup = model(host = null, storeOverride = repository)
        setup.setCheckOnStartup(true)
        setup.checkNow()
        setup.startDownload()
        now += 86_400_000L

        response = { startupGate.await() }
        val vm = model(storeOverride = repository)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, setupApk), vm.status.value)
        val apk = createApkFile("protected-from-startup.apk")
        preferences.reject = "pending_update_apk_path"
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        val expectedFailure = UpdateStatus.Failed(
            UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall),
            releaseV2,
            apk,
        )
        assertEquals(expectedFailure, vm.status.value)

        startupGate.complete(ReleaseCheckResult.NotModified(releaseV2, "v2", snapshotV2))
        assertEquals(expectedFailure, vm.status.value)
        assertTrue(apk.isFile)
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
    }

    @Test
    fun newerStartupResultRetiresFailedPermissionRequestAndUpdatesSkipTarget() = kotlinx.coroutines.runBlocking {
        val prefs = FaultyPreferences()
        val repository = SettingsRepository(prefs, scope)
        val apk = createApkFile("pending.apk")
        repository.edit { it.copy(checkUpdatesOnStartup = true) }
        repository.editUpdateCheckState {
            it.copy(cachedUpdateReleaseJson = snapshotV2, pendingInstallTag = releaseV2.tag, pendingInstallApkPath = apk.absolutePath)
        }
        val gate = CompletableDeferred<ReleaseCheckResult>()
        response = { gate.await() }
        val vm = model(storeOverride = repository)
        canInstall = false
        prefs.reject = "pending_update_awaiting_permission"
        vm.openInstallPermissionSettings()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionMarker), releaseV2, apk), vm.status.value)
        gate.complete(ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3))
        assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
        assertNull(repository.readUpdateCheckState().pendingInstallApkPath)
        assertEquals(releaseV3, vm.startupNotice.value)
        prefs.reject = null
        canInstall = true
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
    }

    @Test
    fun saveRetryRefreshesTheStartupNoticeAndRespectsBackoff() = kotlinx.coroutines.runBlocking {
        val prefs = FaultyPreferences()
        val repository = SettingsRepository(prefs, scope)
        repository.edit { it.copy(checkUpdatesOnStartup = true) }
        val vm = model(storeOverride = repository)
        val apk = createApkFile("retry.apk")
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        prefs.reject = "pending_update_install_tag"
        vm.startDownload()
        assertEquals(releaseV2, vm.startupNotice.value)
        val resetAt = now + 30_000
        prefs.reject = null
        response = { ReleaseCheckResult.Failed(ReleaseFailure.RateLimited(resetAt)) }
        vm.retry()
        assertEquals(resetAt, vm.rateLimitResetAtMillis.value)
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        vm.retry()
        assertEquals(2, requests.size)
        now = resetAt
        vm.retry()
        assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
        assertEquals(releaseV3, vm.startupNotice.value)
        vm.skipVersion(releaseV3.tag)
        assertNull(vm.startupNotice.value)
        assertEquals(releaseV3.tag, repository.readUpdateCheckState().skippedUpdateVersion)
    }

    @Test
    fun delayedChecksKeepDenialHandlerErrorsAndFileFailureReasons() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("check.apk")
        for (reason in listOf(null, UpdateFailureReason.InstallerLaunchFailed, UpdateFailureReason.InstallPermissionUnavailable,
            UpdateFailureReason.PackageMissing, UpdateFailureReason.IntegrityMismatch)) {
            apk.writeText("abc")
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            repository.edit { it.copy(checkUpdatesOnStartup = true) }
            repository.editUpdateCheckState {
                it.copy(cachedUpdateReleaseJson = snapshotV2, pendingInstallTag = releaseV2.tag, pendingInstallApkPath = apk.absolutePath)
            }
            val gate = CompletableDeferred<ReleaseCheckResult>()
            response = { gate.await() }
            val vm = model(storeOverride = repository)
            canInstall = reason == UpdateFailureReason.InstallerLaunchFailed
            installerLaunchResult = UpdateLaunchResult.Unavailable
            settingsLaunchResult = if (reason == UpdateFailureReason.InstallPermissionUnavailable) UpdateLaunchResult.Unavailable else UpdateLaunchResult.Launched
            val expected = when (reason) {
                null -> {
                    vm.openInstallPermissionSettings()
                    vm.onHostResumed()
                    UpdateStatus.PermissionRequired(releaseV2, apk)
                }
                UpdateFailureReason.PackageMissing, UpdateFailureReason.IntegrityMismatch -> {
                    if (reason == UpdateFailureReason.PackageMissing) apk.delete() else verifyResult = { _, _ -> false }
                    UpdateStatus.Failed(reason, releaseV2)
                }
                else -> {
                    if (canInstall) vm.installReady() else vm.openInstallPermissionSettings()
                    UpdateStatus.Failed(reason, releaseV2, apk)
                }
            }
            gate.complete(if (expected is UpdateStatus.Failed && expected.apkFile != null) {
                ReleaseCheckResult.Failed(ReleaseFailure.Network("offline"))
            } else ReleaseCheckResult.NotModified(releaseV2, "v2", snapshotV2))
            assertEquals(expected, vm.status.value)
            assertEquals(reason == null, vm.permissionDenied.value)
        }
    }

    @Test
    fun rateLimitedManualCheckCannotInterruptClaimedPermissionReturn() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("return.apk")
        val vm = model()
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        store.editUpdateCheckState { it.copy(updateRateLimitResetAtMillis = now + 60_000) }
        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.onHostResumed()
        vm.checkNow()
        gate.complete(Unit)
        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
    }

    @Test
    fun failedPendingSaveProtectsRealDownloadedApkAcrossCleanupUntilRetry() = kotlinx.coroutines.runBlocking {
        val payload = ByteArray(1024) { 'b'.code.toByte() }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload).joinToString("") { "%02x".format(it) }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val localUrl = "http://127.0.0.1:${server.address.port}/update.apk"
        server.createContext("/update.apk") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val httpClient = OkHttpClient()
        try {
            val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
            val candidate = installed.copy(versionName = "2.0.0", versionCode = 2L)
            val inspector = ApkInspector({ installed }, { candidate })
            val realDownloader = AppUpdateDownloader(
                httpClient = httpClient,
                cacheDir = tempDir.root,
                inspector = inspector,
                allowCleartextForTesting = true,
            )
            val realSnapshot =
                """{"tag":"v2.0.0","htmlUrl":"https://example.com/v2.0.0","asset":{"name":"Exyz-v2.0.0.apk","downloadUrl":"https://example.com/v2.0.0.apk","sizeBytes":${payload.size},"sha256":"$digest","digestSource":"NATIVE_DIGEST"}}"""
            val realRelease = checkNotNull(decodeCachedRelease(realSnapshot))
            val preferences = FaultyPreferences().apply { reject = "pending_update_install_tag" }
            val repository = SettingsRepository(preferences, scope)
            var downloads = 0
            val vm = AppUpdateViewModel(
                store = repository,
                gateway = { _, _ -> ReleaseCheckResult.Fetched(realRelease, "v2", realSnapshot) },
                downloadApk = { release, _, onVerifying ->
                    downloads++
                    realDownloader.download(
                        downloadUrl = localUrl,
                        expectedBytes = release.asset.sizeBytes,
                        expectedSha256 = release.asset.sha256,
                        tagName = release.tag,
                        onVerifying = onVerifying,
                    )
                },
                verifyCachedApk = realDownloader::verifyCachedApk,
                releaseFinalizedFile = realDownloader::releaseFinalizedFile,
                cleanupStaleFiles = realDownloader::cleanupStaleFiles,
                apkCache = realDownloader,
                canRequestPackageInstalls = { true },
                installHost = fakeHost,
                clock = { now },
                installedVersion = "1.0.0",
                coroutineScope = scope,
            )
            vm.checkNow()
            vm.startDownload()
            val failedStatus = vm.awaitStatus<UpdateStatus.Failed>(repository) as UpdateStatus.Failed
            val expectedFile = checkNotNull(failedStatus.apkFile)
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), realRelease, expectedFile),
                failedStatus,
            )
            assertTrue(expectedFile.isFile)
            assertEquals(0, installerLaunchCount)

            realDownloader.cleanupStaleFiles("v3.0.0")
            assertTrue(expectedFile.isFile)

            preferences.reject = null
            vm.retry()
            val readyStatus = vm.awaitStatus<UpdateStatus.ReadyToInstall>(repository)
            assertEquals(UpdateStatus.ReadyToInstall(realRelease, expectedFile), readyStatus)
            val dispatched = vm.awaitUpdate("ReadyToInstall installer launch", repository) { firstLaunch.await() }
            assertEquals(1, downloads)
            assertEquals(1, installerLaunchCount)
            assertEquals(realRelease.tag, repository.readUpdateCheckState().pendingInstallTag)
            assertEquals(expectedFile.absolutePath, repository.readUpdateCheckState().pendingInstallApkPath)

            vm.onHostResumed()
            realDownloader.cleanupStaleFiles("v3.0.0")
            assertTrue(dispatched.isFile)
            assertEquals(expectedFile, dispatched)
            assertTrue(payload.contentEquals(dispatched.readBytes()))
            assertEquals(1, installerLaunchCount)
        } finally {
            server.stop(0)
            httpClient.connectionPool.evictAll()
            httpClient.dispatcher.executorService.shutdown()
        }
    }
    private class FaultyPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        var reject: String? = null
        var afterCommit = false

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            val failure = reject?.let { name ->
                fun Preferences.rejectedValue() = asMap().entries.firstOrNull { it.key.name == name }?.value
                next.rejectedValue() != state.value.rejectedValue()
            } ?: false
            if (!failure || afterCommit) state.value = next
            if (failure) throw IOException("disk full")
            return next
        }
    }

    private class GatedPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        var beforeUpdate: (suspend () -> Unit)? = null

        fun replaceWith(transform: (Preferences) -> Preferences) {
            state.value = transform(state.value)
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            beforeUpdate?.invoke()
            return transform(state.value).also { state.value = it }
        }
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
        first.onHostResumed()
        first.onHostResumed()
        first.installReady()
        first.retry()
        gate.complete(Unit)
        first.onHostResumed()

        assertEquals(1, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), first.status.value)
        first.installReady()
        assertEquals(2, installerLaunchCount)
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
    fun permissionSettingsPersistsPendingInstallAndResumesOnceOnTheRequestingModel() {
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

        canInstall = true
        first.onHostResumed()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), first.status.value)
        assertEquals(1, installerLaunchCount)
        assertFalse(first.permissionDenied.value)
        first.onHostResumed()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun rebuiltModelCannotResumeFromPermissionMarkerAlone() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        first.openInstallPermissionSettings()
        canInstall = true

        verifyGate = CompletableDeferred()
        val rebuilt = model()
        rebuilt.onHostResumed()
        rebuilt.installReady()
        assertEquals(0, installerLaunchCount)
        verifyGate!!.complete(Unit)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), rebuilt.status.value)
        assertEquals(1, settingsLaunchCount)
        assertEquals(0, installerLaunchCount)
        assertTrue(apk.isFile)
        rebuilt.installReady()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun rejectedPermissionMarkerThenIndependentGrantNeverAutoInstalls() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val vm = model(storeOverride = repository)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)
        preferences.reject = "pending_update_awaiting_permission"
        vm.openInstallPermissionSettings()
        val statusAfterRequest = vm.status.value
        preferences.reject = null
        canInstall = true
        vm.onHostResumed()
        vm.onHostResumed()

        val durable = repository.readUpdateCheckState()
        assertEquals(snapshotV2, durable.cachedUpdateReleaseJson)
        assertEquals(apk.absolutePath, durable.pendingInstallApkPath)
        assertFalse(durable.pendingInstallAwaitingPermission)
        assertTrue(apk.isFile)
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionMarker), releaseV2, apk),
            statusAfterRequest,
        )
        assertEquals(statusAfterRequest, vm.status.value)

        vm.retry()
        assertEquals(0, settingsLaunchCount)
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun permissionMarkerRetryRechecksApkAndOpensSettingsOnceAfterInterruptedCommit() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val vm = model(storeOverride = repository)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        var downloads = 0
        downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        preferences.reject = "pending_update_awaiting_permission"
        preferences.afterCommit = true
        vm.openInstallPermissionSettings()
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
        preferences.reject = null
        canInstall = true
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionMarker), releaseV2, apk),
            vm.status.value,
        )

        canInstall = false
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.retry()
        vm.retry()
        vm.openInstallPermissionSettings()
        vm.onHostResumed()
        assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
        assertEquals(0, settingsLaunchCount)
        gate.complete(Unit)
        assertEquals(1, settingsLaunchCount)
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
        canInstall = true
        vm.onHostResumed()
        vm.onHostResumed()
        assertEquals(1, installerLaunchCount)
        assertEquals(1, downloads)
        assertFalse(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
    }

    @Test
    fun permissionRetryRejectsTamperingAndNeverDispatchesFromDetachedHost() = kotlinx.coroutines.runBlocking {
        val vm = model(host = null)
        vm.attachInstallHost(fakeHost)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.openInstallPermissionSettings()
        vm.detachInstallHost(fakeHost)
        vm.attachInstallHost(fakeHost)
        gate.complete(Unit)
        assertEquals(0, settingsLaunchCount)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertTrue(apk.isFile)

        vm.attachInstallHost(fakeHost)
        verifyResult = { _, _ -> false }
        vm.retry()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, releaseV2), vm.status.value)
        assertFalse(apk.exists())
        assertEquals(0, settingsLaunchCount)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun permissionRequestRequiresMatchingDurableSnapshotAtCommit() = kotlinx.coroutines.runBlocking {
        val vm = model()
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.openInstallPermissionSettings()
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = null) }
        gate.complete(Unit)
        assertEquals(0, settingsLaunchCount)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot), releaseV2, apk),
            vm.status.value,
        )
        assertTrue(apk.isFile)
    }

    @Test
    fun unavailableSettingsAndFailedMarkerClearCannotArmAnUnrelatedResume() = kotlinx.coroutines.runBlocking {
        val preferences = FaultyPreferences()
        val repository = SettingsRepository(preferences, scope)
        val host = object : UpdateInstallHost by fakeHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                preferences.reject = "pending_update_awaiting_permission"
                return fakeHost.openUnknownAppSourcesSettings()
            }
        }
        val vm = model(host = host, storeOverride = repository)
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        settingsLaunchResult = UpdateLaunchResult.Unavailable
        vm.openInstallPermissionSettings()
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
        preferences.reject = null
        canInstall = true
        vm.onHostResumed()
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(1, settingsLaunchCount)
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.InstallPermissionUnavailable, releaseV2, apk), vm.status.value)
        assertFalse(vm.permissionDenied.value)
        assertTrue(apk.isFile)

        canInstall = false
        settingsLaunchResult = UpdateLaunchResult.Launched
        vm.retry()
        assertEquals(2, settingsLaunchCount)
        preferences.reject = null
        canInstall = true
        vm.onHostResumed()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun deniedPermissionOnResumeWaitsForSettingsRetryOrLater() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        model().setCheckOnStartup(true)
        val vm = model()
        assertEquals(releaseV2, vm.startupNotice.value)

        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)

        // User returns without granting install permission.
        vm.onHostResumed()
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)
        assertTrue(vm.permissionDenied.value)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        vm.dismissStartupNotice()
        vm.onHostResumed()
        assertNull(vm.startupNotice.value)
        assertNull(store.readUpdateCheckState().skippedUpdateVersion)
        assertEquals(1, settingsLaunchCount)
        assertEquals(0, installerLaunchCount)
        assertTrue(apk.isFile)
        assertEquals(UpdateStatus.PermissionRequired(releaseV2, apk), vm.status.value)

        vm.openInstallPermissionSettings()
        assertEquals(2, settingsLaunchCount)
        assertFalse(vm.permissionDenied.value)
        assertTrue(store.readUpdateCheckState().pendingInstallAwaitingPermission)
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

    private val recoverySnapshot = snapshotV2.replace("\"sizeBytes\":1000", "\"sizeBytes\":3")
    private val recoveryRelease = checkNotNull(decodeCachedRelease(recoverySnapshot))
    private val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
    private val replacement = installed.copy(versionName = "2.0.0", versionCode = 2L)
    private val updateFile get() = File(tempDir.root, "updates/${recoveryRelease.asset.name}")

    private fun recoveryModel(
        identity: ApkIdentity = replacement,
        repository: SettingsRepository = store,
        current: ApkIdentity = installed,
        cache: AppUpdateDownloader = AppUpdateDownloader(OkHttpClient(), tempDir.root, ApkInspector({ current }, { identity })),
        modelScope: CoroutineScope = scope,
    ): AppUpdateViewModel {
        return AppUpdateViewModel(
            store = repository,
            gateway = { etag, cached ->
                requests += etag to cached
                response()
            },
            downloadApk = { release, progress, verifying -> downloader(release, progress, verifying) },
            verifyCachedApk = cache::verifyCachedApk,
            findCandidateApk = cache::findCandidateApk,
            cleanupStaleFiles = cache::cleanupStaleFiles,
            apkCache = cache,
            canRequestPackageInstalls = { canInstall },
            installHost = fakeHost,
            clock = { now },
            installedVersion = checkNotNull(current.versionName),
            coroutineScope = modelScope,
        )
    }

    @Test
    fun installedTargetRetiresDespiteInterruptedClearAndNeverRevivesOnReconstruction() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        for (afterCommit in listOf(false, true)) {
            updateFile.writeText("abc")
            val prefs = FaultyPreferences()
            val repository = SettingsRepository(prefs, scope)
            repository.editUpdateCheckState {
                it.copy(
                    cachedUpdateReleaseJson = recoverySnapshot,
                    pendingInstallTag = recoveryRelease.tag,
                    pendingInstallApkPath = updateFile.absolutePath,
                    pendingInstallAwaitingPermission = true,
                )
            }
            prefs.reject = "pending_update_install_tag"
            prefs.afterCommit = afterCommit
            val upgraded = recoveryModel(repository = repository, current = replacement)
            upgraded.onHostResumed()
            assertEquals(
                UpdateStatus.Current,
                upgraded.awaitStatus<UpdateStatus.Current>(repository) { it != UpdateStatus.Idle },
            )
            assertFalse(updateFile.exists())
            assertEquals(if (afterCommit) null else recoveryRelease.tag, repository.readUpdateCheckState().pendingInstallTag)

            response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
            upgraded.checkNow()
            assertEquals(
                UpdateStatus.Available(releaseV3),
                upgraded.awaitStatus<UpdateStatus.Available>(repository),
            )
            assertEquals(snapshotV3, repository.readUpdateCheckState().cachedUpdateReleaseJson)
            prefs.reject = null
            val rebuilt = recoveryModel(repository = repository, current = replacement)
            rebuilt.onHostResumed()
            if (afterCommit) rebuilt.checkNow()
            assertEquals(
                UpdateStatus.Available(releaseV3),
                rebuilt.awaitStatus<UpdateStatus.Available>(repository),
            )
            val durable = repository.readUpdateCheckState()
            assertNull(durable.pendingInstallTag)
            assertNull(durable.pendingInstallApkPath)
            assertFalse(durable.pendingInstallAwaitingPermission)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }
    }

    @Test
    fun obsoleteVerificationCannotRejectBytesFromANewerSnapshotAtTheSamePath() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val cache = AppUpdateDownloader(OkHttpClient(), tempDir.root, ApkInspector({ installed }, { replacement }))
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
        val vm = recoveryModel(cache = cache, modelScope = this)
        vm.awaitStatus<UpdateStatus.ReadyToInstall>()
        awaitModelActions(vm, "ReadyToInstall startup recovery")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("xyz".toByteArray()).joinToString("") { "%02x".format(it) }
        val newerSnapshot = recoverySnapshot.replace(recoveryRelease.asset.sha256, digest)
        val newer = checkNotNull(decodeCachedRelease(newerSnapshot))
        response = { ReleaseCheckResult.Fetched(newer, "changed", newerSnapshot) }
        vm.checkNow()
        vm.awaitStatus<UpdateStatus.Available>() { it == UpdateStatus.Available(newer) }
        awaitModelActions(vm, "Available after same-tag replacement")
        assertFalse(updateFile.exists())
        updateFile.writeText("xyz")
        assertFalse(cache.verifyCachedApk(updateFile, 3L, recoveryRelease.asset.sha256, recoveryRelease.tag))
        assertEquals("xyz", updateFile.readText())
        assertNull(store.readUpdateCheckState().pendingInstallTag)
        vm.checkNow()
        vm.awaitStatus<UpdateStatus.ReadyToInstall>() { it == UpdateStatus.ReadyToInstall(newer, updateFile) }
        assertEquals(newer.tag, store.readUpdateCheckState().pendingInstallTag)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun interruptedRetirementWithoutMetadataRemovesOnlyConfirmedObsoleteFiles() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val newer = File(updateFile.parentFile, releaseV3.asset.name).apply { writeText("unknown") }
        val cache = AppUpdateDownloader(OkHttpClient(), tempDir.root, ApkInspector({ replacement }, {
            if (it == updateFile) replacement else null
        }))
        val rebuilt = recoveryModel(current = replacement, cache = cache)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
            rebuilt.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        assertFalse(updateFile.exists())
        assertEquals("unknown", newer.readText())
        assertNull(store.readUpdateCheckState().pendingInstallTag)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun installerRetentionFailureIsVisibleAndRetryKeepsTheVerifiedApk() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val markerDir = File(tempDir.root, "update-dispatched").apply { writeText("blocked") }
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
        val vm = recoveryModel()
        vm.awaitStatus<UpdateStatus.ReadyToInstall>()

        vm.installReady()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.InstallerLaunchFailed, recoveryRelease, updateFile),
            vm.awaitStatus<UpdateStatus.Failed>(),
        )
        assertEquals(0, installerLaunchCount)
        assertEquals("abc", updateFile.readText())
        assertEquals(updateFile.absolutePath, store.readUpdateCheckState().pendingInstallApkPath)

        assertTrue(markerDir.delete())
        vm.retry()
        assertEquals(updateFile, vm.awaitUpdate("ReadyToInstall installer launch") { firstLaunch.await() })
        assertEquals(1, installerLaunchCount)
        assertEquals("abc", updateFile.readText())
    }

    @Test
    fun deletionFailureDoesNotHideNewOfferOrRetireDispatchedBytesBeforeUpgrade() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val undispatchedStale = File(updateFile.parentFile, "Exyz-v1.5.0-stale.apk").apply { writeText("old") }
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
        var denyDelete = false
        val failedDeletes = mutableListOf<File>()
        var onDeleteFail: CompletableDeferred<Unit>? = null
        var onDeleteSuccess: CompletableDeferred<Unit>? = null
        val cache = AppUpdateDownloader(
            OkHttpClient(), tempDir.root, ApkInspector({ installed }, { replacement }),
            deleteFile = {
                if (denyDelete) {
                    failedDeletes += it
                    if (it == undispatchedStale) onDeleteFail?.complete(Unit)
                    false
                } else {
                    it.delete().also { ok ->
                        if (ok && it == undispatchedStale) onDeleteSuccess?.complete(Unit)
                    }
                }
            },
        )
        val vm = recoveryModel(cache = cache, modelScope = this)
        vm.awaitStatus<UpdateStatus.ReadyToInstall>()
        vm.installReady()
        val dispatched = vm.awaitUpdate("ReadyToInstall installer launch") { firstLaunch.await() }
        awaitModelActions(vm, "ReadyToInstall after installer dispatch")
        vm.onHostResumed()
        cache.cleanupStaleFiles(releaseV3.tag)
        assertEquals("abc", updateFile.readText())
        assertEquals("abc", dispatched.readText())
        assertEquals(recoveryRelease.tag, store.readUpdateCheckState().pendingInstallTag)

        val deleteFailed = CompletableDeferred<Unit>().also { onDeleteFail = it }
        denyDelete = true
        undispatchedStale.writeText("old")
        response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
        vm.checkNow()
        assertEquals(
            UpdateStatus.Available(releaseV3),
            vm.awaitStatus<UpdateStatus.Available>(),
        )
        vm.awaitUpdate("Available failed cleanup") { deleteFailed.await() }
        awaitModelActions(vm, "Available after failed cleanup")
        assertTrue(failedDeletes.contains(undispatchedStale))
        assertTrue(undispatchedStale.isFile)
        assertTrue(updateFile.isFile)
        val durable = store.readUpdateCheckState()
        assertEquals(snapshotV3, durable.cachedUpdateReleaseJson)
        assertNull(durable.pendingInstallTag)
        assertNull(durable.pendingInstallApkPath)
        assertFalse(durable.pendingInstallAwaitingPermission)
        val deleteSucceeded = CompletableDeferred<Unit>().also { onDeleteSuccess = it }
        denyDelete = false
        vm.checkNow()
        vm.awaitUpdate("Available successful cleanup") { deleteSucceeded.await() }
        awaitModelActions(vm, "Available after successful cleanup")
        assertFalse(undispatchedStale.exists())
        assertTrue(updateFile.exists())
        assertEquals("abc", dispatched.readText())
        assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)

        // A new cache and model simulate reconstruction. Only installed package evidence retires the grant.
        val rebuilt = recoveryModel(modelScope = this)
        rebuilt.onHostResumed()
        awaitModelActions(rebuilt, "Failed after reconstruction with older candidate")
        assertEquals("abc", dispatched.readText())
        val dispatchedDeleted = CompletableDeferred<Unit>()
        val upgradedCache = AppUpdateDownloader(
            OkHttpClient(), tempDir.root, ApkInspector({ replacement }, { replacement }),
            deleteFile = { it.delete().also { ok -> if (ok && it == dispatched) dispatchedDeleted.complete(Unit) } },
        )
        val upgraded = recoveryModel(current = replacement, cache = upgradedCache)
        upgraded.checkNow()
        assertEquals(
            UpdateStatus.Available(releaseV3),
            upgraded.awaitStatus<UpdateStatus.Available>(),
        )
        upgraded.awaitUpdate("Available dispatched file cleanup") { dispatchedDeleted.await() }
        assertFalse(dispatched.exists())
        assertEquals(1, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
    }

    @Test
    fun offlineRestorePreservesSameTagCandidateWithDifferentDigestAndNewerTagOrphan() = kotlinx.coroutines.runBlocking {
        val digestA = java.security.MessageDigest.getInstance("SHA-256")
            .digest("aaa".toByteArray()).joinToString("") { "%02x".format(it) }
        val digestB = java.security.MessageDigest.getInstance("SHA-256")
            .digest("bbb".toByteArray()).joinToString("") { "%02x".format(it) }
        val snapshotA = recoverySnapshot.replace(recoveryRelease.asset.sha256, digestA)
        val snapshotB = recoverySnapshot.replace(recoveryRelease.asset.sha256, digestB)
        val releaseB = checkNotNull(decodeCachedRelease(snapshotB))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/b.apk") { exchange ->
            val bytes = "bbb".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val httpClient = OkHttpClient()
        try {
            val prefs = FaultyPreferences()
            val repository = SettingsRepository(prefs, scope)
            repository.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = snapshotA) }
            val cache = AppUpdateDownloader(
                httpClient, tempDir.root, ApkInspector({ installed }, { replacement }), allowCleartextForTesting = true,
            )
            val downloadedB = (cache.download(
                "http://127.0.0.1:${server.address.port}/b.apk", 3L, digestB, "v2.0.0",
            ) as UpdateDownloadResult.Ready).file
            cache.releaseFinalizedFile(downloadedB)

            // Simulate process restart offline while snapshot A is still persisted.
            response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("offline")) }
            val offline = recoveryModel(repository = repository, cache = AppUpdateDownloader(
                httpClient, tempDir.root, ApkInspector({ installed }, { replacement }), allowCleartextForTesting = true,
            ))
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
                offline.awaitStatus<UpdateStatus.Failed>(repository) { it != UpdateStatus.Idle },
            )
            assertTrue(downloadedB.isFile)
            assertEquals("bbb", downloadedB.readText())
            assertEquals(0, installerLaunchCount)

            // Once online check confirms B, it recovers without redownloading.
            response = { ReleaseCheckResult.Fetched(releaseB, "etag-b", snapshotB) }
            offline.checkNow()
            assertEquals(
                UpdateStatus.ReadyToInstall(releaseB, downloadedB),
                offline.awaitStatus<UpdateStatus.ReadyToInstall>(repository),
            )
            assertTrue(downloadedB.isFile)
            assertEquals(0, installerLaunchCount)

            // Older snapshot with only a newer-tag orphan APK reports MetadataRequired instead of Idle/Current.
            assertTrue(downloadedB.delete())
            val orphanV3 = File(tempDir.root, "updates/Exyz-v3.0.0-orphan.apk").apply { writeText("v3") }
            repository.editUpdateCheckState {
                it.copy(
                    cachedUpdateReleaseJson = snapshotA,
                    pendingInstallTag = null,
                    pendingInstallApkPath = null,
                    pendingInstallAwaitingPermission = false,
                )
            }
            val withOrphan = recoveryModel(repository = repository, cache = AppUpdateDownloader(
                httpClient, tempDir.root, ApkInspector({ installed }, { replacement }), allowCleartextForTesting = true,
            ))
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
                withOrphan.awaitStatus<UpdateStatus.Failed>(repository) { it != UpdateStatus.Idle },
            )
            assertTrue(orphanV3.isFile)
            assertEquals(0, installerLaunchCount)
        } finally {
            server.stop(0)
            httpClient.connectionPool.evictAll()
            httpClient.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun onlyFinalizedVerifiedFilesRebuildMissingOrPartialRecordsForManualInstall() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        val part = File("${updateFile.path}.part").apply { writeText("abc") }
        val partDeleted = CompletableDeferred<Unit>()
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
        val partCache = AppUpdateDownloader(
            OkHttpClient(), tempDir.root, ApkInspector({ installed }, { replacement }),
            deleteFile = { it.delete().also { ok -> if (ok && it == part) partDeleted.complete(Unit) } },
        )
        val partial = recoveryModel(cache = partCache, modelScope = this)
        assertEquals(UpdateStatus.Idle, partial.status.value)
        partial.awaitUpdate("Idle partial file cleanup") { partDeleted.await() }
        awaitModelActions(partial, "Idle after partial file cleanup")
        assertFalse(part.exists())

        updateFile.writeText("abc")
        for ((tag, path) in listOf(null to null, recoveryRelease.tag to null, null to updateFile.absolutePath)) {
            store.editUpdateCheckState {
                it.copy(
                    pendingInstallTag = tag,
                    pendingInstallApkPath = path,
                    pendingInstallAwaitingPermission = tag != null || path != null,
                )
            }
            val vm = recoveryModel()
            vm.onHostResumed()
            val status = vm.awaitStatus<UpdateStatus.ReadyToInstall>()
            assertEquals(UpdateStatus.ReadyToInstall(recoveryRelease, updateFile), status)
            val durable = store.readUpdateCheckState()
            assertEquals(recoveryRelease.tag, durable.pendingInstallTag)
            assertEquals(updateFile.absolutePath, durable.pendingInstallApkPath)
            assertFalse(durable.pendingInstallAwaitingPermission)
            assertTrue(updateFile.isFile)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }
        val restored = recoveryModel()
        restored.awaitStatus<UpdateStatus.ReadyToInstall>()
        assertEquals(0, installerLaunchCount)
        restored.installReady()
        assertEquals("abc", restored.awaitUpdate("ReadyToInstall installer launch") { firstLaunch.await() }.readText())
        assertEquals(1, installerLaunchCount)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun pendingPathCannotAuthorizeAnApkOutsideThePrivateUpdateCache() = kotlinx.coroutines.runBlocking {
        val external = tempDir.newFile(recoveryRelease.asset.name).apply { writeText("abc") }
        store.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = recoverySnapshot,
                pendingInstallTag = recoveryRelease.tag,
                pendingInstallApkPath = external.absolutePath,
                pendingInstallAwaitingPermission = true,
            )
        }
        val vm = recoveryModel()
        vm.onHostResumed()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.PackageMissing, recoveryRelease),
            vm.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        assertTrue(external.isFile)
        val state = store.readUpdateCheckState()
        assertNull(state.pendingInstallTag)
        assertNull(state.pendingInstallApkPath)
        assertFalse(state.pendingInstallAwaitingPermission)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun offlineCandidateSurvivesAbsentOrCorruptSnapshotAndRecoversOrRejectsAfterCheck() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        val part = File("${updateFile.path}.part").apply { writeText("partial") }
        updateFile.writeText("abc")
        var downloads = 0
        downloader = { _, _, _ ->
            downloads++
            UpdateDownloadResult.Failed("unexpected download")
        }

        for (badSnapshot in listOf(null, "{corrupt")) {
            store.editUpdateCheckState {
                it.copy(
                    cachedUpdateReleaseJson = badSnapshot,
                    lastUpdateEtag = "W/\"stale\"",
                    pendingInstallTag = null,
                    pendingInstallApkPath = null,
                    pendingInstallAwaitingPermission = false,
                )
            }
            val vm = recoveryModel()
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
                vm.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
            )
            assertFalse(part.exists())
            assertTrue(updateFile.isFile)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }

        // Startup offline check preserves MetadataRequired and keeps candidate intact.
        store.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = "{corrupt",
                lastUpdateEtag = "W/\"stale\"",
                pendingInstallAwaitingPermission = true,
            )
        }
        store.edit { it.copy(checkUpdatesOnStartup = true) }
        response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("offline")) }
        val offline = recoveryModel(modelScope = this)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
            offline.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        awaitModelActions(offline, "Failed after offline startup check")
        assertTrue(updateFile.isFile)
        assertEquals(0, installerLaunchCount)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        offline.retry()
        awaitModelActions(offline, "Failed after offline retry")
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.MetadataRequired), offline.status.value)
        assertTrue(updateFile.isFile)

        // Rate-limit backoff blocks manual check from MetadataRequired.
        val resetAt = now + 60_000L
        store.editUpdateCheckState { it.copy(updateRateLimitResetAtMillis = resetAt) }
        val requestsBeforeBackoff = requests.size
        offline.checkNow()
        awaitModelActions(offline, "Failed after rate-limit check")
        assertEquals(requestsBeforeBackoff, requests.size)
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.MetadataRequired), offline.status.value)
        assertEquals(resetAt, offline.rateLimitResetAtMillis.value)
        assertTrue(updateFile.isFile)

        // Once backoff ends and matching metadata arrives, candidate recovers without redownloading.
        now = resetAt
        response = { ReleaseCheckResult.Fetched(recoveryRelease, "W/\"fresh\"", recoverySnapshot) }
        offline.checkNow()
        val ready = offline.awaitStatus<UpdateStatus.ReadyToInstall>()
        awaitModelActions(offline, "ReadyToInstall after backoff recovery")
        assertEquals(UpdateStatus.ReadyToInstall(recoveryRelease, updateFile), ready)
        assertEquals(0, downloads)
        assertEquals(0, installerLaunchCount)
        val recovered = store.readUpdateCheckState()
        assertEquals(recoveryRelease.tag, recovered.pendingInstallTag)
        assertEquals(updateFile.absolutePath, recovered.pendingInstallApkPath)
        assertFalse(recovered.pendingInstallAwaitingPermission)

        // Tampered offline candidate is rejected and deleted once trusted metadata arrives.
        updateFile.writeText("abd")
        store.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = null,
                pendingInstallTag = null,
                pendingInstallApkPath = null,
            )
        }
        val tampered = recoveryModel()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
            tampered.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        assertTrue(updateFile.isFile)
        tampered.checkNow()
        val rejected = tampered.awaitStatus<UpdateStatus.Failed>()
        assertEquals(UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, recoveryRelease), rejected)
        assertFalse(updateFile.exists())
        assertNull(store.readUpdateCheckState().pendingInstallTag)

        // Newer release cleans up stale candidate and offers the new release without downloading.
        updateFile.writeText("abc")
        store.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = null) }
        response = { ReleaseCheckResult.Fetched(releaseV3, "W/\"v3\"", snapshotV3) }
        val candidateDeleted = CompletableDeferred<Unit>()
        val supersededCache = AppUpdateDownloader(
            OkHttpClient(), tempDir.root, ApkInspector({ installed }, { replacement }),
            deleteFile = { it.delete().also { ok -> if (ok && it == updateFile) candidateDeleted.complete(Unit) } },
        )
        val superseded = recoveryModel(cache = supersededCache)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
            superseded.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        superseded.checkNow()
        assertEquals(
            UpdateStatus.Available(releaseV3),
            superseded.awaitStatus<UpdateStatus.Available>(),
        )
        superseded.awaitUpdate("Available obsolete candidate cleanup") { candidateDeleted.await() }
        assertFalse(updateFile.exists())
        assertEquals(0, downloads)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun distinguishesCacheEvictionFromIntegrityAndIdentityFailures() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        store.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = recoverySnapshot,
                pendingInstallTag = recoveryRelease.tag,
                pendingInstallApkPath = updateFile.absolutePath,
                pendingInstallAwaitingPermission = false,
            )
        }

        // Cache eviction reports PackageMissing and retry starts a fresh download.
        var downloads = 0
        downloader = { _, _, _ ->
            downloads++
            UpdateDownloadResult.Failed("network")
        }
        val evicted = recoveryModel()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.PackageMissing, recoveryRelease),
            evicted.awaitStatus<UpdateStatus.Failed>() { it != UpdateStatus.Idle },
        )
        assertNull(store.readUpdateCheckState().pendingInstallTag)
        assertEquals(0, installerLaunchCount)
        evicted.retry()
        assertEquals(1, downloads)

        val badCases = listOf(
            "abcd" to replacement, // wrong length
            "abd" to replacement, // same-size tampering
            "abc" to replacement.copy(packageName = "other.pkg"),
            "abc" to replacement.copy(versionName = "9.9.9"),
            "abc" to replacement.copy(versionCode = 1L), // not strictly newer
            "abc" to replacement.copy(signers = setOf("ff")),
        )
        for ((content, identity) in badCases) {
            updateFile.writeText(content)
            store.editUpdateCheckState {
                it.copy(
                    cachedUpdateReleaseJson = recoverySnapshot,
                    pendingInstallTag = recoveryRelease.tag,
                    pendingInstallApkPath = updateFile.absolutePath,
                    pendingInstallAwaitingPermission = false,
                )
            }
            val vm = recoveryModel(identity = identity)
            val rejected = vm.awaitStatus<UpdateStatus.Failed>()
            vm.installReady()
            vm.onHostResumed()
            assertEquals(
                "content=$content identity=$identity",
                UpdateStatus.Failed(UpdateFailureReason.IntegrityMismatch, recoveryRelease),
                rejected,
            )
            assertFalse("Expected invalid file deleted for $content / $identity", updateFile.exists())
            assertNull(store.readUpdateCheckState().pendingInstallTag)
            assertEquals(0, installerLaunchCount)
            assertEquals(0, settingsLaunchCount)
        }
    }

    @Test
    fun recoveryRetainsVerifiedCandidateWhenPendingWriteFails() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val prefs = FaultyPreferences().apply { reject = "pending_update_install_tag" }
        val repository = SettingsRepository(prefs, scope)
        repository.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
        val vm = recoveryModel(repository = repository)
        val failed = vm.awaitStatus<UpdateStatus.Failed>(repository)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall, requiresCheck = false), recoveryRelease, updateFile),
            failed,
        )
        assertTrue(updateFile.isFile)
        assertEquals(0, installerLaunchCount)
        assertEquals(0, settingsLaunchCount)
        response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("offline")) }
        prefs.reject = null
        vm.retry()
        val ready = vm.awaitStatus<UpdateStatus.ReadyToInstall>(repository)
        assertEquals(UpdateStatus.ReadyToInstall(recoveryRelease, updateFile), ready)
        assertTrue(requests.isEmpty())
        assertEquals(0, installerLaunchCount)
        assertEquals(recoveryRelease.tag, repository.readUpdateCheckState().pendingInstallTag)
    }

    @Test
    fun candidateSnapshotSaveFailureCanRetryWithoutAnotherNetworkRequest() = kotlinx.coroutines.runBlocking {
        updateFile.parentFile!!.mkdirs()
        updateFile.writeText("abc")
        val prefs = FaultyPreferences().apply { reject = "cached_update_release_json" }
        val repository = SettingsRepository(prefs, scope)
        val vm = recoveryModel(repository = repository)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.MetadataRequired),
            vm.awaitStatus<UpdateStatus.Failed>(repository) { it != UpdateStatus.Idle },
        )
        response = { ReleaseCheckResult.Fetched(recoveryRelease, "fresh", recoverySnapshot) }
        vm.checkNow()
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.ReleaseSnapshot, requiresCheck = false), recoveryRelease, updateFile),
            vm.awaitStatus<UpdateStatus.Failed>(repository) { it is UpdateStatus.Failed && it.reason is UpdateFailureReason.SaveFailed },
        )
        assertEquals(1, requests.size)
        assertTrue(updateFile.isFile)
        prefs.reject = null
        response = { ReleaseCheckResult.Failed(ReleaseFailure.Network("offline")) }
        vm.retry()
        val ready = vm.awaitStatus<UpdateStatus.ReadyToInstall>(repository)
        assertEquals(UpdateStatus.ReadyToInstall(recoveryRelease, updateFile), ready)
        assertEquals(1, requests.size)
        assertEquals(0, installerLaunchCount)
        assertEquals(recoverySnapshot, repository.readUpdateCheckState().cachedUpdateReleaseJson)
        assertEquals(recoveryRelease.tag, repository.readUpdateCheckState().pendingInstallTag)
    }

    @Test
    fun rebuildingModelAfterInstallerLaunchRestoresReadyToInstallWithoutReDownloading() {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()
        canInstall = true
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        assertEquals(1, installerLaunchCount)

        val recreated = model()
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), recreated.status.value)
        assertEquals(1, installerLaunchCount) // does not auto-launch
    }

    @Test
    fun resumeReturnWithHostLossDuringVerificationBlocksAutoLaunchUntilManualRetry() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        assertEquals(1, settingsLaunchCount)

        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.onHostResumed()
        vm.detachInstallHost(fakeHost)
        vm.attachInstallHost(fakeHost)
        gate.complete(Unit)

        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertTrue(apk.isFile)

        vm.installReady()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun resumeReturnWithSupersededDurableSnapshotDoesNotLaunchOrClearNewerState() = kotlinx.coroutines.runBlocking {
        val apkV2 = createApkFile("Exyz-v2.0.0.apk")
        val vm = model()
        vm.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apkV2) }
        vm.startDownload()
        vm.openInstallPermissionSettings()

        val changedV2Snapshot = snapshotV2.replace("1000", "2000")
        store.editUpdateCheckState {
            it.copy(cachedUpdateReleaseJson = changedV2Snapshot)
        }
        canInstall = true
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(changedV2Snapshot, store.readUpdateCheckState().cachedUpdateReleaseJson)

        assertTrue(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertTrue(apkV2.isFile)
    }

    @Test
    fun anotherOwnerClaimingTheSameRecordLeavesOnlyVerifiedManualInstall() = kotlinx.coroutines.runBlocking {
        val vm = model()
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        val alreadyClaimed = store.editUpdateCheckState { it.copy(pendingInstallAwaitingPermission = false) }
        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.onHostResumed()
        vm.installReady()
        assertEquals(0, installerLaunchCount)
        gate.complete(Unit)
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
        assertEquals(alreadyClaimed, store.readUpdateCheckState())
        vm.installReady()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun interruptedClaimRetryCannotConsumeAReplacementAtAnotherPath() = kotlinx.coroutines.runBlocking {
        val prefs = FaultyPreferences()
        val repository = SettingsRepository(prefs, scope)
        val vm = model(storeOverride = repository)
        val apk = createApkFile("original.apk")
        val next = createApkFile("replacement.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        prefs.reject = "pending_update_awaiting_permission"
        canInstall = true
        vm.onHostResumed()
        prefs.reject = null
        val replaced = repository.editUpdateCheckState { it.copy(pendingInstallApkPath = next.absolutePath) }
        assertTrue(replaced.pendingInstallAwaitingPermission)
        vm.retry()
        vm.onHostResumed()
        assertEquals(replaced, repository.readUpdateCheckState())
        assertEquals(0, installerLaunchCount)
        assertTrue(next.isFile)
    }

    @Test
    fun failedReturnVerificationCannotClearAnotherPendingInstall() = kotlinx.coroutines.runBlocking {
        val vm = model()
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val next = createApkFile("Exyz-v3.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.onHostResumed()
        val replacement = store.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = snapshotV3,
                pendingInstallTag = releaseV3.tag,
                pendingInstallApkPath = next.absolutePath,
                pendingInstallAwaitingPermission = true,
            )
        }
        apk.delete()
        gate.complete(Unit)
        vm.onHostResumed()
        assertEquals(replacement, store.readUpdateCheckState())
        assertTrue(next.isFile)
        assertEquals(0, installerLaunchCount)
    }

    @Test
    fun revokedPermissionDuringReturnVerificationRequiresExplicitRetry() = kotlinx.coroutines.runBlocking {
        val vm = model()
        val apk = createApkFile("Exyz-v2.0.0.apk")
        canInstall = false
        vm.checkNow()
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        vm.startDownload()
        vm.openInstallPermissionSettings()
        canInstall = true
        val gate = CompletableDeferred<Unit>()
        verifyGate = gate
        vm.onHostResumed()
        canInstall = false
        gate.complete(Unit)
        assertTrue(vm.permissionDenied.value)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        canInstall = true
        vm.onHostResumed()
        assertEquals(0, installerLaunchCount)
        assertEquals(1, settingsLaunchCount)
        vm.retry()
        assertEquals(1, installerLaunchCount)
        assertTrue(apk.isFile)
    }

    @Test
    fun rebuildingModelAfterDurableClaimRequiresVerifiedManualInstall() = kotlinx.coroutines.runBlocking {
        val apk = createApkFile("Exyz-v2.0.0.apk")
        val first = model()
        first.checkNow()
        canInstall = false
        downloader = { _, _, _ -> UpdateDownloadResult.Ready(apk) }
        first.startDownload()
        first.openInstallPermissionSettings()
        assertTrue(store.readUpdateCheckState().pendingInstallAwaitingPermission)
        canInstall = true
        verifyGate = CompletableDeferred()
        first.onHostResumed()
        assertEquals(UpdateStatus.Verifying(releaseV2), first.status.value)
        assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)

        // Leave the first verifier suspended until teardown, with no installer dispatch.
        verifyGate = CompletableDeferred()
        val rebuilt = model()
        rebuilt.onHostResumed()
        rebuilt.installReady()
        assertEquals(0, installerLaunchCount)
        verifyGate!!.complete(Unit)
        assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), rebuilt.status.value)
        assertEquals(1, settingsLaunchCount)
        assertEquals(0, installerLaunchCount)
        rebuilt.installReady()
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun interruptedClaimRequiresExplicitOfflineRetryEvenAfterDurableCommit() = kotlinx.coroutines.runBlocking {
        for (committed in listOf(false, true)) {
            val prefs = FaultyPreferences()
            val repository = SettingsRepository(prefs, scope)
            val vm = model(storeOverride = repository)
            val apk = createApkFile("permission-$committed.apk")
            val previousLaunches = installerLaunchCount
            var downloads = 0
            canInstall = false
            vm.checkNow()
            downloader = { _, _, _ -> downloads++; UpdateDownloadResult.Ready(apk) }
            vm.startDownload()
            vm.openInstallPermissionSettings()
            val pending = repository.readUpdateCheckState()
            assertTrue(pending.pendingInstallAwaitingPermission)
            prefs.reject = "pending_update_awaiting_permission"
            prefs.afterCommit = committed
            canInstall = true
            vm.onHostResumed()
            prefs.reject = null
            vm.onHostResumed()
            vm.installReady()
            vm.openInstallPermissionSettings()
            assertEquals(
                UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PermissionClaim), releaseV2, apk),
                vm.status.value,
            )
            assertEquals(pending.copy(pendingInstallAwaitingPermission = !committed), repository.readUpdateCheckState())
            assertTrue(apk.isFile)
            assertEquals(previousLaunches, installerLaunchCount)

            val checks = requests.size
            val gate = CompletableDeferred<Unit>()
            verifyGate = gate
            vm.retry()
            vm.retry()
            vm.onHostResumed()
            assertEquals(checks, requests.size)
            assertEquals(UpdateStatus.Verifying(releaseV2), vm.status.value)
            assertEquals(previousLaunches, installerLaunchCount)
            gate.complete(Unit)
            vm.onHostResumed()
            assertEquals(previousLaunches + 1, installerLaunchCount)
            assertEquals(UpdateStatus.ReadyToInstall(releaseV2, apk), vm.status.value)
            assertEquals(pending.copy(pendingInstallAwaitingPermission = false), repository.readUpdateCheckState())
            assertEquals(1, downloads)
        }
        assertEquals(2, settingsLaunchCount)
    }

    @Test
    fun staleModelsCannotClearOverwriteOrDispatchAnotherPendingInstall() = kotlinx.coroutines.runBlocking {
        for (operation in listOf("install", "missing", "permission", "check", "download")) {
            val repository = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            val old = createApkFile("old-$operation.apk")
            val replacement = createApkFile("next-$operation.apk")
            canInstall = false
            response = { ReleaseCheckResult.Fetched(releaseV2, "v2", snapshotV2) }
            val first = model(storeOverride = repository)
            first.checkNow()
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(old) }
            first.startDownload()
            val second = model(storeOverride = repository)
            val gate = CompletableDeferred<Unit>()
            verifyGate = gate
            response = { gate.await(); ReleaseCheckResult.NotModified(releaseV2, "late", snapshotV2) }
            downloader = { _, _, _ -> gate.await(); UpdateDownloadResult.Ready(old) }
            when (operation) {
                "permission" -> first.openInstallPermissionSettings()
                "install", "missing" -> first.installReady()
                "check" -> first.checkNow()
                "download" -> first.startDownload()
            }
            verifyGate = null
            if (operation != "permission") {
                response = { ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3) }
                second.checkNow()
            }
            downloader = { _, _, _ -> UpdateDownloadResult.Ready(replacement) }
            second.startDownload()
            second.openInstallPermissionSettings()
            val pending = repository.readUpdateCheckState()
            assertTrue(pending.pendingInstallAwaitingPermission)
            assertEquals(replacement.absolutePath, pending.pendingInstallApkPath)
            val opens = settingsLaunchCount
            if (operation == "missing") old.delete()
            canInstall = operation != "permission"
            gate.complete(Unit)
            assertEquals(operation, pending, repository.readUpdateCheckState())
            assertEquals(operation, opens, settingsLaunchCount)
            assertEquals(operation, 0, installerLaunchCount)
            assertTrue(replacement.isFile)
        }
    }

    @Test
    fun manualInstallRequiresDurableMarkerClearBeforeDispatch() = kotlinx.coroutines.runBlocking {
        val prefs = FaultyPreferences()
        val repository = SettingsRepository(prefs, scope)
        val apk = createApkFile("manual.apk")
        repository.editUpdateCheckState {
            it.copy(
                cachedUpdateReleaseJson = snapshotV2,
                pendingInstallTag = releaseV2.tag,
                pendingInstallApkPath = apk.absolutePath,
                pendingInstallAwaitingPermission = true,
            )
        }
        val vm = model(storeOverride = repository)
        prefs.reject = "pending_update_awaiting_permission"
        vm.installReady()
        assertEquals(0, installerLaunchCount)
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertEquals(
            UpdateStatus.Failed(UpdateFailureReason.SaveFailed(UpdateSaveStep.PendingInstall), releaseV2, apk),
            vm.status.value,
        )
        prefs.reject = null
        vm.retry()
        assertFalse(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
        assertEquals(1, installerLaunchCount)
    }

    @Test
    fun manualCommitCannotReplaceAFileChangedInsideTheStorageTransaction() = kotlinx.coroutines.runBlocking {
        val prefs = GatedPreferences()
        val repository = SettingsRepository(prefs, scope)
        val old = createApkFile("original.apk")
        val next = createApkFile("current.apk")
        repository.editUpdateCheckState {
            it.copy(cachedUpdateReleaseJson = snapshotV2, pendingInstallTag = releaseV2.tag, pendingInstallApkPath = old.absolutePath)
        }
        val vm = model(storeOverride = repository)
        prefs.beforeUpdate = {
            prefs.beforeUpdate = null
            prefs.replaceWith {
                it.toMutablePreferences().apply {
                    this[androidx.datastore.preferences.core.stringPreferencesKey("pending_update_apk_path")] = next.absolutePath
                    this[androidx.datastore.preferences.core.booleanPreferencesKey("pending_update_awaiting_permission")] = true
                }
            }
        }
        vm.installReady()
        assertEquals(0, installerLaunchCount)
        assertEquals(next.absolutePath, repository.readUpdateCheckState().pendingInstallApkPath)
        assertTrue(repository.readUpdateCheckState().pendingInstallAwaitingPermission)
    }

    @Test
    fun hostDetachAndNewerReleaseDuringStagingGuardDispatch() = kotlinx.coroutines.runBlocking {
        for (supersede in listOf(true, false)) {
            val prefs = GatedPreferences()
            val repository = SettingsRepository(prefs, scope)
            updateFile.parentFile!!.mkdirs()
            updateFile.writeText("abc")
            val cache = AppUpdateDownloader(OkHttpClient(), tempDir.root, ApkInspector({ installed }, { replacement }))
            repository.editUpdateCheckState { it.copy(cachedUpdateReleaseJson = recoverySnapshot) }
            val vm = recoveryModel(repository = repository, cache = cache, modelScope = this)
            val scenario = if (supersede) "newer release" else "host detach"
            awaitModelActions(vm, "ReadyToInstall startup before $scenario", repository)
            val ready = UpdateStatus.ReadyToInstall(recoveryRelease, updateFile)
            assertEquals(ready, vm.status.value)

            val otherApk = File(updateFile.parentFile, "Exyz-v1.9.0.apk").apply { writeText("other") }
            val staged = cache.withInstallerFile(otherApk) {
                // Ready is also the startup state. Wait for this install's write before observing Ready again.
                val saving = CompletableDeferred<Unit>()
                prefs.beforeUpdate = {
                    prefs.beforeUpdate = null
                    saving.complete(Unit)
                }
                vm.installReady()
                vm.awaitUpdate("ReadyToInstall after manual write before $scenario", repository) {
                    saving.await()
                    vm.status.first { it == ready }
                }
                if (supersede) {
                    val fetched = CompletableDeferred<Unit>()
                    response = {
                        fetched.complete(Unit)
                        ReleaseCheckResult.Fetched(releaseV3, "v3", snapshotV3)
                    }
                    vm.checkNow()
                    assertEquals(UpdateStatus.Checking, vm.status.value)
                    vm.awaitUpdate("Checking newer release fetch", repository) { fetched.await() }
                } else {
                    vm.detachInstallHost(fakeHost)
                }
                assertTrue(updateFile.isFile)
                UpdateLaunchResult.Launched
            }
            assertEquals(UpdateLaunchResult.Launched, staged)
            val expected = if (supersede) "Available" else "ReadyToInstall"
            awaitModelActions(vm, "$expected after $scenario", repository)

            assertEquals("supersede=$supersede", 0, installerLaunchCount)
            val marker = File(tempDir.root, "update-dispatched/${updateFile.name}")
            assertFalse("supersede=$supersede marker should not exist", marker.exists())
            val saved = repository.readUpdateCheckState()
            if (supersede) {
                assertEquals(UpdateStatus.Available(releaseV3), vm.status.value)
                assertEquals(snapshotV3, saved.cachedUpdateReleaseJson)
                assertNull(saved.pendingInstallApkPath)
                assertFalse(updateFile.exists())
            } else {
                assertEquals(ready, vm.status.value)
                assertEquals(updateFile.absolutePath, saved.pendingInstallApkPath)
                assertTrue(updateFile.isFile)
                vm.attachInstallHost(fakeHost)
                vm.onHostResumed()
                awaitModelActions(vm, "ReadyToInstall after host resume", repository)
                assertEquals(0, installerLaunchCount)
                vm.installReady()
                awaitModelActions(vm, "ReadyToInstall after explicit retry", repository)
                assertEquals(1, installerLaunchCount)
                assertEquals(updateFile, vm.awaitUpdate("ReadyToInstall installer launch", repository) { firstLaunch.await() })
                assertTrue(marker.isFile)
            }
        }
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
