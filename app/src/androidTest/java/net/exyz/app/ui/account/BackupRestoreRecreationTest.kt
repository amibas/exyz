package net.exyz.app.ui.account

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.exyz.app.R
import net.exyz.app.data.BackupAccount
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupRestoreBasis
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreStore
import net.exyz.app.data.BackupSavedSearches
import net.exyz.app.data.BackupSettings
import net.exyz.app.data.BackupSiteSnapshot
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadSettingsReload
import net.exyz.app.data.RestoreCategory
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.RestoreOptions
import net.exyz.app.data.encodeBackup
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.Site
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BackupRestoreRecreationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    @After
    fun unregisterCallbacks() {
        callbacks?.let { (context.applicationContext as Application).unregisterActivityLifecycleCallbacks(it) }
        callbacks = null
    }

    @Test
    fun activityRecreationRetainsUnlockedPreviewWorkPartialResultAndRetry() {
        val store = RecreationBackupStore()
        val uri = Uri.parse("content://net.exyz.app.test/recreate.json")
        val encrypted = encryptedRecreationBackup()
        val reads = AtomicInteger()
        val documents = object : BackupDocuments {
            override suspend fun read(uri: Uri): String {
                reads.incrementAndGet()
                return encrypted
            }
            override suspend fun write(uri: Uri, backup: String) = Unit
        }
        val factoryCalls = AtomicInteger()
        val factory = viewModelFactory {
            initializer {
                factoryCalls.incrementAndGet()
                BackupRestoreViewModel(BackupRestoreCoordinator(store), documents) {}
            }
        }
        val activityClass = compose.activity.javaClass
        fun attach(activity: ComponentActivity): BackupRestoreViewModel {
            val flow = ViewModelProvider(activity, factory)[BackupRestoreViewModel::class.java]
            activity.setContent {
                MaterialTheme {
                    val screen by flow.screen.collectAsState()
                    if (screen == BackupScreen.Idle) {
                        androidx.compose.material3.TextButton(onClick = flow::showImportPicker) {
                            androidx.compose.material3.Text(context.getString(R.string.backup_import))
                        }
                    }
                    BackupRestoreDialogs(
                        flow = flow,
                        chooseDocument = { flow.exportDocument(uri) },
                        openDocument = { flow.importDocument(uri) },
                    )
                    BackupRestoreFeedback(flow)
                }
            }
            return flow
        }
        callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass == activityClass && activity is ComponentActivity) attach(activity)
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }.also { (context.applicationContext as Application).registerActivityLifecycleCallbacks(it) }
        val activity = compose.activity
        val model = compose.runOnIdle { attach(activity) }

        compose.onNodeWithText(context.getString(R.string.backup_import)).performClick()
        waitForText(R.string.backup_unlock)
        compose.onNodeWithTag("backup_unlock_password").performTextInput("recreate-password")
        waitForEnabled(R.string.backup_unlock_action)
        compose.onNodeWithText(context.getString(R.string.backup_unlock_action)).performClick()
        // Decrypting the backup and planning the restore can outlast the UI timeout on a cold emulator.
        val unlocked = runBlocking {
            withTimeout(30_000) { model.screen.first { it !is BackupScreen.Unlock || !it.checking } }
        }
        assertTrue("Expected preview after unlock, got ${unlocked.javaClass.simpleName}", unlocked is BackupScreen.Preview)
        waitForText(R.string.backup_restore_preview)

        compose.onNodeWithText(context.getString(R.string.backup_merge)).assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.backup_apply_settings)).assertIsOff()
        compose.onNodeWithText(context.getString(R.string.backup_replace)).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        compose.onNodeWithText(context.getString(R.string.backup_apply_settings)).assertIsOn().performClick()
        waitForEnabled(R.string.backup_restore_action)
        compose.onNodeWithText(context.getString(R.string.backup_apply_settings)).assertIsOff()
        assertTrue(store.writes.isEmpty())

        compose.activityRule.scenario.recreate()
        waitForText(R.string.backup_restore_preview)
        assertEquals(1, factoryCalls.get())
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.backup_unlock)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(context.getString(R.string.backup_replace)).assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.backup_apply_settings)).assertIsOff()
        compose.onNodeWithText(context.getString(R.string.backup_preview_settings_preserved)).performScrollTo().assertIsDisplayed()
        assertTrue(store.writes.isEmpty())

        compose.onNodeWithText(context.getString(R.string.backup_restore_action)).performClick()
        try {
            compose.waitUntil(10_000) { store.entered.isCompleted }
            compose.activityRule.scenario.recreate()
            waitForText(R.string.backup_restoring)
            assertEquals(listOf("account:e621"), store.writes)
        } finally {
            store.release.complete(Unit)
        }
        waitForText(R.string.backup_result_partial)
        compose.activityRule.scenario.recreate()
        waitForText(R.string.backup_result_partial)
        assertEquals(listOf("account:e621", "preferences"), store.writes)
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        waitForText(R.string.backup_result_finished)
        compose.activityRule.scenario.recreate()
        waitForText(R.string.backup_result_finished)
        assertEquals(1, factoryCalls.get())
        assertEquals(1, reads.get())
        assertEquals(listOf("account:e621", "preferences", "preferences"), store.writes)
        assertEquals(listOf("tag"), store.searches[Site.E621]?.queries)
        assertEquals("id:9", store.searches[Site.E621]?.scope)
        compose.onNodeWithText(context.getString(R.string.close)).performClick()
        waitForText(R.string.backup_import)
    }

    private fun waitForText(id: Int) {
        val text = context.getString(id)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForEnabled(id: Int) {
        val text = context.getString(id)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }
}

private fun encryptedRecreationBackup(): String {
    val passphrase = "recreate-password".toCharArray()
    return try {
        encodeBackup(
            BackupPayload(
                exportedAt = 1_800_000_000_000L,
                snapshot = BackupSnapshot(
                    sites = Site.entries.associateWith { site ->
                        BackupSiteSnapshot(site, savedSearches = if (site == Site.E621) listOf("tag") else emptyList())
                    },
                    accounts = mapOf(Site.E621 to BackupAccount(Site.E621, "reader", "secret-key", "9")),
                    settings = BackupSettings.fromAppSettings(AppSettings(showNotes = false)),
                ),
            ),
            passphrase,
        )
    } finally {
        passphrase.fill('\u0000')
    }
}

class BackupRestoreLifetimeTest {
    @Test
    fun newActivitiesSharePreviewPendingCommitAndRetryUntilClosed() = runBlocking<Unit> {
        val store = RecreationBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        val session = BackupRestoreSession()
        val encrypted = encryptedRecreationBackup()
        val documents = object : BackupDocuments {
            override suspend fun read(uri: Uri) = encrypted
            override suspend fun write(uri: Uri, backup: String) = error("Unexpected export")
        }
        val refreshed = mutableListOf<Int>()
        var previous: BackupRestoreViewModel? = null
        suspend fun visit(id: Int, use: suspend (BackupRestoreViewModel) -> Unit) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                lateinit var model: BackupRestoreViewModel
                scenario.onActivity { activity ->
                    val factory = viewModelFactory {
                        initializer {
                            BackupRestoreViewModel(coordinator, documents, session) { refreshed += id }
                        }
                    }
                    model = ViewModelProvider(activity, factory)[BackupRestoreViewModel::class.java]
                    assertNotSame(previous, model)
                    previous = model
                }
                withTimeout(10_000) {
                    withContext(Dispatchers.Main) { use(model) }
                }
            }
        }
        val approved = RestoreOptions(RestoreMode.REPLACE, applySettings = false)
        visit(1) { flow ->
            flow.showImportPicker()
            flow.pickerLaunched()
            flow.importDocument(Uri.parse("content://net.exyz.app.test/restore.json"))
            flow.screen.first { it is BackupScreen.Unlock }
            flow.unlock("recreate-password".toCharArray())
            flow.screen.first { it is BackupScreen.Preview }
            flow.selectRestoreMode(RestoreMode.REPLACE)
            flow.setApplySettings(false)
            flow.screen.first { it is BackupScreen.Preview && it.plan != null }
        }
        try {
            visit(2) { flow ->
                assertEquals(approved, (flow.screen.value as BackupScreen.Preview).options)
                flow.confirmPreview()
                store.entered.await()
            }
            visit(3) { flow ->
                assertEquals(BackupScreen.Working(R.string.backup_restoring), flow.screen.value)
                flow.confirmPreview()
                store.release.complete(Unit)
                flow.screen.first { it is BackupScreen.Result }
                assertEquals(listOf(3), refreshed)
            }
        } finally {
            store.release.complete(Unit)
        }
        visit(4) { flow ->
            val result = flow.screen.value as BackupScreen.Result
            assertEquals(approved, checkNotNull(result.retryPlan).options)
            flow.retry()
            val retried = flow.screen.first { it is BackupScreen.Result } as BackupScreen.Result
            assertTrue(retried.report.complete)
            assertEquals(listOf(3, 4), refreshed)
            assertEquals(listOf("account:e621", "preferences", "preferences"), store.writes)
            assertEquals(listOf("tag"), store.searches[Site.E621]?.queries)
        }
        visit(5) { flow ->
            assertTrue((flow.screen.value as BackupScreen.Result).report.complete)
            flow.dismiss()
        }
        visit(6) { flow -> assertEquals(BackupScreen.Idle, flow.screen.value) }
    }
}

private class RecreationBackupStore : BackupRestoreStore {
    val writes = mutableListOf<String>()
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    var searches = emptyMap<Site, BackupSavedSearches>()
    private var account: Credentials? = null
    private var fail = true

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot =
        BackupSiteSnapshot(site, browsingHistory = if (includeHistory) emptyList() else null)

    override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot =
        readLibrary(site, category == RestoreCategory.BROWSING_HISTORY)

    override suspend fun readAllSavedSearches(site: Site): List<String> = emptyList()
    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> =
        searches[site]?.takeIf { it.scope == scope }?.queries.orEmpty()
    override suspend fun readSettings(): BackupSettings = BackupSettings.fromAppSettings(AppSettings())
    override suspend fun readCredentials(site: Site): Credentials? = account.takeIf { site == Site.E621 }

    override suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        mode: RestoreMode,
        onCommitted: () -> Unit,
    ) {
        writes += "library:${after.site.id}:$category"
        onCommitted()
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        expected: BackupRestoreBasis,
        onCommitted: () -> Unit,
    ) {
        writes += "preferences"
        check(settings == null)
        if (fail) {
            fail = false
            throw java.io.IOException("unavailable")
        }
        searches = savedSearches
        onCommitted()
    }

    override suspend fun reloadDownloadSettings(): DownloadSettingsReload =
        DownloadSettingsReload(DownloadPreferences(), DownloadPreferences())

    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
        writes += "account:${site.id}"
        entered.complete(Unit)
        release.await()
        account = credentials
        onCommitted()
    }
}
