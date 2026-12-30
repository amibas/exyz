package net.exyz.app.ui.about

import android.os.Bundle
import android.os.Process
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
                withTimeout(15_000) {
                    if (phase != "reopen") exercise(directory, claimed, reopen = false, keepAlive = phase == "prepare")
                    if (phase != "prepare") exercise(directory, claimed, reopen = true, keepAlive = false)
                }
            }
        } finally {
            if (phase != "prepare") root.deleteRecursively()
        }
    }

    private suspend fun exercise(directory: File, claimed: Boolean, reopen: Boolean, keepAlive: Boolean) {
        val release = sampleRelease(sizeBytes = 3)
        val snapshot = cachedReleaseJson(release)
        val apk = File(directory, "updates/${release.asset.name}")
        val job = SupervisorJob()
        val io = CoroutineScope(job + Dispatchers.IO)
        val store = SettingsRepository(PreferenceDataStoreFactory.create(scope = io) {
            File(directory, "settings.preferences_pb")
        }, io)
        val actions = SupervisorJob(job)
        suspend fun settle() = actions.children.toList().joinAll()
        val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 1L, setOf("01"))
        val archive = installed.copy(versionName = "2.0.0", versionCode = 2L)
        val cache = AppUpdateDownloader(OkHttpClient(), directory, ApkInspector({ installed }, { archive }))
        var granted = reopen
        var settings = 0
        var installers = 0
        val verifying = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val host = object : UpdateInstallHost {
            override fun openUnknownAppSourcesSettings(): UpdateLaunchResult {
                settings++
                return UpdateLaunchResult.Launched
            }

            override fun launchInstaller(apkFile: File): UpdateLaunchResult {
                assertNotEquals(apk, apkFile)
                assertEquals("abc", apkFile.readText())
                installers++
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
        try {
            if (reopen) assertPersistedWindow()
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
            if (reopen) {
                verifying.await()
                assertFalse(model.status.value is UpdateStatus.ReadyToInstall)
                model.onHostResumed()
                proceed.complete(Unit)
                settle()
                model.onHostResumed()
                settle()
                val ready = model.status.value as UpdateStatus.ReadyToInstall
                assertEquals(apk, ready.apkFile)
                assertEquals(release.tag, ready.release.tag)
                assertEquals(0, settings)
            } else {
                settle()
                model.checkNow()
                settle()
                model.startDownload()
                settle()
                model.openInstallPermissionSettings()
                settle()
                assertEquals(1, settings)
                assertTrue(store.readUpdateCheckState().pendingInstallAwaitingPermission)
                granted = true
                if (claimed) {
                    model.onHostResumed()
                    verifying.await()
                    assertTrue(model.status.value is UpdateStatus.Verifying)
                }
                assertPersistedWindow()
            }
            val automatic = installers
            assertEquals(0, automatic)
            if (reopen) {
                model.installReady()
                settle()
                assertEquals(1, installers)
                assertEquals(0, settings)
                assertFalse(store.readUpdateCheckState().pendingInstallAwaitingPermission)
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("updateWindow", "${directory.name} reopen=$reopen persisted=true bytes=${apk.length()} " +
                    "settings=$settings automatic=$automatic manual=${installers - automatic}")
            })
        } finally {
            // In prepare the runner exits with the claimed continuation still suspended before dispatch.
            if (!keepAlive) job.cancelAndJoin()
        }
    }
}
