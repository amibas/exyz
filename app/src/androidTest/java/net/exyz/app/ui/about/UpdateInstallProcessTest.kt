package net.exyz.app.ui.about

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import net.exyz.app.BuildConfig
import net.exyz.app.data.ApkIdentity
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.ReleaseCheckResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.UpdateDownloadResult
import net.exyz.app.data.UpdateLaunchResult
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.UpdateInstallHost
import net.exyz.app.state.UpdateStatus
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class UpdateInstallProcessTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    // tools/update-restore/verify.ps1 runs two processes. Standalone runs reopen the same files locally.
    @Test
    fun restartBeforeOrAfterPermissionClaimRequiresVerifiedManualInstall() = runBlocking<Unit> {
        val phase = InstrumentationRegistry.getArguments().getString("updateProcess")
        require(phase == null || phase == "prepare" || phase == "reopen")
        val root = File(instrumentation.targetContext.cacheDir, if (phase == null) "update-local" else "update-process")
        val pid = File(root, "pid")
        if (phase == "reopen") {
            assertNotEquals(pid.readText(), Process.myPid().toString())
        } else {
            root.deleteRecursively()
            check(root.mkdirs())
            pid.writeText(Process.myPid().toString())
        }
        if (phase != null) instrumentation.sendStatus(2, Bundle().apply { putInt("updateProcessPid", Process.myPid()) })
        try {
            for (claimed in listOf(false, true)) {
                val directory = File(root, if (claimed) "claimed" else "awaiting")
                val deadline = SystemClock.elapsedRealtime() + 15_000
                if (phase != "reopen") exercise(directory, claimed, reopen = false, keepAlive = phase == "prepare", deadline)
                if (phase != "prepare") exercise(directory, claimed, reopen = true, keepAlive = false, deadline)
            }
        } finally {
            if (phase != "prepare") root.deleteRecursively()
        }
    }

    private suspend fun exercise(directory: File, claimed: Boolean, reopen: Boolean, keepAlive: Boolean, deadline: Long) {
        val release = sampleRelease(sizeBytes = 3)
        val snapshot = cachedReleaseJson(release)
        val apk = File(directory, "updates/${release.asset.name}")
        val job = SupervisorJob()
        val io = CoroutineScope(job + Dispatchers.IO)
        val store = SettingsRepository(PreferenceDataStoreFactory.create(scope = io) {
            File(directory, "settings.preferences_pb")
        }, io)
        val actions = SupervisorJob(job)
        val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
        val archive = installed.copy(versionName = "2.0.0", versionCode = 2L)
        val cache = AppUpdateDownloader(OkHttpClient(), directory, ApkInspector({ installed }, { archive }))
        var granted = reopen
        val settings = AtomicInteger()
        val installers = AtomicInteger()
        val verifying = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val host = object : UpdateInstallHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                settings.incrementAndGet()
                return UpdateLaunchResult.Launched
            }

            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                assertEquals(apk, apkFile)
                assertEquals("abc", apkFile.readText())
                installers.incrementAndGet()
                return UpdateLaunchResult.Launched
            }
        }
        suspend fun assertPersistedWindow() {
            val record = store.readUpdateCheckState()
            assertEquals(snapshot, record.cachedUpdateReleaseJson)
            assertEquals(release.tag, record.pendingInstallTag)
            assertEquals(apk.absolutePath, record.pendingInstallApkPath)
            assertEquals(!claimed, record.pendingInstallAwaitingPermission)
            assertEquals("abc", apk.readText())
        }
        var observed: AppUpdateViewModel? = null
        val waits = UpdateTestWaits(
            "restartBeforeOrAfterPermissionClaimRequiresVerifiedManualInstall ${directory.name} reopen=$reopen",
            { observed?.status?.value }, store, actions, settings::get, installers::get,
            remainingMillis = { deadline - SystemClock.elapsedRealtime() },
        )
        try {
            if (reopen) waits.await("persisted window before restore") { assertPersistedWindow() }
            val model = AppUpdateViewModel(
                store = store,
                gateway = { _, _ ->
                    check(!reopen)
                    ReleaseCheckResult.Fetched(release, "etag", snapshot)
                },
                downloadApk = { _, _, _ ->
                    check(!reopen)
                    apk.parentFile!!.mkdirs()
                    apk.writeText("abc")
                    UpdateDownloadResult.Ready(apk)
                },
                verifyCachedApk = { file, size, digest, tag ->
                    if (granted) {
                        verifying.complete(Unit)
                        proceed.await()
                    }
                    cache.verifyCachedApk(file, size, digest, tag)
                },
                findCandidateApk = cache::findCandidateApk,
                cleanupStaleFiles = cache::cleanupStaleFiles,
                apkCache = cache,
                canRequestPackageInstalls = { granted },
                installHost = host,
                installedVersion = "1.0.0",
                coroutineScope = CoroutineScope(actions + Dispatchers.Main.immediate),
            )
            observed = model
            if (reopen) {
                waits.await("Idle before restore verification") { verifying.await() }
                assertFalse(model.status.value is UpdateStatus.ReadyToInstall)
                model.onHostResumed()
                proceed.complete(Unit)
                waits.awaitModelActions("ReadyToInstall after restore verification")
                model.onHostResumed()
                waits.awaitModelActions("ReadyToInstall after repeated resume")
                val ready = model.status.value as UpdateStatus.ReadyToInstall
                assertEquals(apk, ready.apkFile)
                assertEquals(release.tag, ready.release.tag)
                assertEquals(0, settings.get())
            } else {
                waits.awaitModelActions("Idle before check")
                model.checkNow()
                waits.awaitModelActions("Available after check")
                model.startDownload()
                waits.awaitModelActions("PermissionRequired after download")
                model.openInstallPermissionSettings()
                waits.awaitModelActions("PermissionRequired after settings launch")
                assertEquals(1, settings.get())
                waits.await("PermissionRequired persisted marker") {
                    assertTrue(store.readUpdateCheckState().pendingInstallAwaitingPermission)
                }
                granted = true
                if (claimed) {
                    model.onHostResumed()
                    waits.await("Verifying after permission claim") { verifying.await() }
                    assertTrue(model.status.value is UpdateStatus.Verifying)
                }
                val expected = if (claimed) "Verifying" else "PermissionRequired"
                waits.await("$expected persisted window") { assertPersistedWindow() }
            }
            val automatic = installers.get()
            assertEquals(0, automatic)
            if (reopen) {
                model.installReady()
                waits.awaitModelActions("ReadyToInstall after manual install")
                assertEquals(1, installers.get())
                assertEquals(0, settings.get())
                waits.await("ReadyToInstall cleared marker") {
                    assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
                }
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("updateWindow", "${directory.name} reopen=$reopen persisted=true bytes=${apk.length()} " +
                    "settings=${settings.get()} automatic=$automatic manual=${installers.get() - automatic}")
            })
        } finally {
            // In prepare the runner exits with the claimed continuation still suspended before dispatch.
            if (!keepAlive) job.cancelAndJoin()
        }
    }
}
