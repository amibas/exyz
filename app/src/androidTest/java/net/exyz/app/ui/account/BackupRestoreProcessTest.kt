package net.exyz.app.ui.account

import android.net.Uri
import android.os.Process
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.exyz.app.ExyzApp
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupSiteSnapshot
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.accountScope
import net.exyz.app.data.encodeBackup
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class BackupRestoreProcessTest {
    // For actual process death, run instrumentation with -e backupProcess prepare, then -e backupProcess reopen.
    @Test
    fun freshOwnerRequiresSelectionAndUnlockAndRechecksCurrentStorage() = runBlocking<Unit> {
        val phase = InstrumentationRegistry.getArguments().getString("backupProcess")
        assumeTrue("Requires two instrumentation processes", phase == "prepare" || phase == "reopen")
        checkReopen(phase)
    }

    @Test
    fun explicitCloseDropsRetryAndRequiresUnlockEvenInSameProcess() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("backupProcess") == null)
        checkReopen(null)
    }

    private suspend fun checkReopen(phase: String?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "restore-process-${if (phase == null) "local" else "external"}")
        val document = File(directory, "backup.json")
        val pid = File(directory, "pid")
        if (phase != "reopen") {
            directory.deleteRecursively()
            check(directory.mkdirs())
            val incoming = Site.entries.associateWith { site ->
                BackupSiteSnapshot(site, savedSearches = if (site == Site.E621) listOf("backup-query") else emptyList())
            }
            val password = "test-unlock".toCharArray()
            try {
                document.writeText(encodeBackup(BackupPayload(123, BackupSnapshot(incoming)), password))
            } finally {
                password.fill('\u0000')
            }
            pid.writeText(Process.myPid().toString())
        } else {
            assertNotEquals(pid.readText(), Process.myPid().toString())
        }
        val application = context.applicationContext as ExyzApp
        val app = application.appContainer
        val site = Site.E621
        suspend fun open(reopening: Boolean) {
            val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val dataStore = PreferenceDataStoreFactory.create(scope = io) { File(directory, "current.preferences_pb") }
            val settings = SettingsRepository(dataStore, io)
            val store = LiveBackupStore(context, settings, app::siteLibraries, app.downloadCoordinator)
            val owner = ViewModelStore()
            try {
                val account = store.readCredentials(site)?.accountScope()
                val factory = viewModelFactory {
                    initializer {
                        BackupRestoreViewModel(
                            BackupRestoreCoordinator(store), SafBackupDocuments(context.contentResolver), application.backupRestoreSession,
                        ) {
                            throw IOException("session unavailable")
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    val flow = ViewModelProvider(owner, factory)[BackupRestoreViewModel::class.java]
                    if (reopening && phase == null) {
                        val retained = flow.screen.value as BackupScreen.Result
                        assertFalse(retained.report.complete)
                        assertTrue(retained.retryPlan != null)
                        flow.dismiss()
                    }
                    assertEquals(BackupScreen.Idle, flow.screen.value)
                    flow.showImportPicker()
                    flow.pickerLaunched()
                    flow.importDocument(Uri.fromFile(document))
                    withTimeout(10_000) { flow.screen.first { it is BackupScreen.Unlock } }
                    val password = "test-unlock".toCharArray()
                    flow.unlock(password)
                    val preview = withTimeout(10_000) { flow.screen.first { it is BackupScreen.Preview } } as BackupScreen.Preview
                    assertTrue(password.all { it == '\u0000' })
                    assertNull(preview.progress)
                    assertEquals(RestoreMode.MERGE, preview.options.mode)
                    val searches = checkNotNull(preview.plan).sites.getValue(site).savedSearches
                    if (reopening) {
                        assertEquals(2, searches.localCount)
                        assertEquals(3, searches.desiredCount)
                        assertEquals(listOf("edit-a", "edit-b"), settings.savedSearches(site, account))
                        flow.dismiss()
                    } else {
                        assertEquals(0, searches.localCount)
                        flow.confirmPreview()
                        val result = withTimeout(10_000) { flow.screen.first { it is BackupScreen.Result } } as BackupScreen.Result
                        assertFalse(result.report.complete)
                        assertEquals(listOf("backup-query"), settings.savedSearches(site, account))
                        settings.setSavedSearches(site, account, listOf("edit-a", "edit-b"))
                    }
                }
            } finally {
                withContext(Dispatchers.Main) { owner.clear() }
                io.coroutineContext[Job]!!.cancelAndJoin()
            }
        }
        try {
            if (phase != "reopen") open(reopening = false)
            if (phase != "prepare") open(reopening = true)
        } finally {
            if (phase != "prepare") directory.deleteRecursively()
        }
    }
}
