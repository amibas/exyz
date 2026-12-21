package net.exyz.app.ui.account

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreStore
import net.exyz.app.data.BackupSavedSearches
import net.exyz.app.data.BackupSettings
import net.exyz.app.data.BackupSiteSnapshot
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.Credentials
import net.exyz.app.data.encodeBackup
import net.exyz.app.data.inspectBackup
import net.exyz.app.model.AppSettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.AccountUiState
import net.exyz.app.state.PreferenceController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class BackupRestoreSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val uri = Uri.parse("content://net.exyz.app.test/backup.json")

    @Test
    fun generalShowsBackupActionsAndExportDefaultsAllowPlaintext() {
        val documents = TestDocuments()
        openGeneral(documents)

        node(R.string.backup_restore_title).performScrollTo().assertIsDisplayed()
        node(R.string.backup_import).performScrollTo().assertIsDisplayed()
        node(R.string.backup_export).performScrollTo().performClick()
        node(R.string.backup_include_history).assertIsOn()
        node(R.string.backup_include_accounts).assertIsOff()
        node(R.string.backup_choose_location).assertIsEnabled().performClick()

        waitForText(R.string.backup_export_complete)
        assertFalse(inspectBackup(checkNotNull(documents.written.get())).encrypted)
    }

    @Test
    fun exportAccountsRequireMatchingPassphrasesAndOptionalPassphrasesAlsoEncrypt() {
        val documents = TestDocuments()
        openGeneral(documents)
        node(R.string.backup_export).performScrollTo().performClick()
        node(R.string.backup_include_accounts).performClick().assertIsOn()
        node(R.string.backup_required_passphrase).assertExists()
        node(R.string.backup_choose_location).assertIsNotEnabled()
        compose.onNodeWithTag("backup_password").performTextInput("secret")
        compose.onNodeWithTag("backup_confirmation").performTextInput("other")
        node(R.string.backup_mismatched_passphrase).assertExists()
        node(R.string.backup_choose_location).assertIsNotEnabled()
        compose.onNodeWithTag("backup_confirmation").performTextReplacement("secret")
        node(R.string.backup_choose_location).assertIsEnabled().performClick()
        waitForText(R.string.backup_export_complete)
        assertTrue(inspectBackup(checkNotNull(documents.written.get())).encrypted)
        documents.written.set(null)

        node(R.string.backup_export).performClick()
        node(R.string.backup_include_accounts).assertIsOff()
        compose.onNodeWithTag("backup_password").performTextInput("optional")
        node(R.string.backup_choose_location).assertIsNotEnabled()
        compose.onNodeWithTag("backup_confirmation").performTextInput("optional")
        node(R.string.backup_choose_location).assertIsEnabled().performClick()
        compose.waitUntil(10_000) { documents.written.get() != null }
        assertTrue(inspectBackup(checkNotNull(documents.written.get())).encrypted)
    }

    @Test
    fun encryptedImportRetriesThenPreviewsAndConfirmsWithReplaceSettingsDefault() {
        val passphrase = "backup password".toCharArray()
        val backup = try {
            encodeBackup(
                BackupPayload(1_800_000_000_000L, BackupSnapshot(
                    sites = Site.entries.associateWith { BackupSiteSnapshot(it, savedSearches = listOf(it.id)) },
                    settings = BackupSettings.fromAppSettings(AppSettings(activeSite = Site.BLEP)),
                )),
                passphrase,
            )
        } finally {
            passphrase.fill('\u0000')
        }
        val store = TestBackupStore()
        openGeneral(TestDocuments(backup), store)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_unlock)
        compose.onNodeWithTag("backup_unlock_password").performTextInput("wrong")
        node(R.string.backup_unlock_action).performClick()
        waitForText(R.string.backup_unlock_failed)
        assertEquals(null, store.applied.get())
        compose.onNodeWithTag("backup_unlock_password").performTextInput("backup password")
        node(R.string.backup_unlock_action).performClick()

        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_settings_included).assertExists()
        node(R.string.backup_history_omitted).assertExists()
        node(R.string.backup_accounts_omitted).assertExists()
        compose.onNodeWithText(Site.E621.title).assertExists()
        compose.onNodeWithText(Site.BLEP.title).assertExists()
        node(R.string.backup_merge).assertIsSelected()
        node(R.string.backup_apply_settings).assertIsOff()
        node(R.string.backup_replace).performClick().assertIsSelected()
        node(R.string.backup_apply_settings).assertIsOn()
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_restore_complete)
        assertEquals(Site.BLEP, store.applied.get()?.activeSite)
    }

    private fun openGeneral(documents: TestDocuments, store: TestBackupStore = TestBackupStore()) {
        val flow = BackupRestoreViewModel(BackupRestoreCoordinator(store), documents) {}
        compose.setContent {
            MaterialTheme {
                var section by remember { mutableStateOf<SettingsSection?>(null) }
                val scope = rememberCoroutineScope()
                val preferences = remember {
                    PreferenceController(scope, { SitePreferences() }, { _, _, updated -> updated }, { Credentials.ANONYMOUS }, { 0L }) {}
                }
                AccountScreen(
                    account = AccountUiState(), safeOnly = true, loginOnly = false, section = section,
                    openSection = { section = it }, login = { _, _ -> }, logout = {}, setSafeOnly = {},
                    tagDisplay = AppSettings().contentFor(Site.E621).tagDisplay, updateTags = {}, mediaPreferences = MediaPreferences(),
                    updateMediaPreferences = {}, cornerRadiusScale = 1f, updateCornerRadiusScale = {},
                    persistCornerRadiusScale = {}, preferences = preferences, galleryDisplays = GalleryDisplayState(),
                    galleryPage = null, openGalleryPage = {}, updateGlobalGalleryDisplay = {},
                    saveGalleryPageDisplay = { _, _, _ -> }, checkOnStartup = false, setCheckOnStartup = {},
                    about = {}, site = Site.E621, recordBrowsingHistory = true, setRecordBrowsingHistory = {},
                    historyPosts = emptyList(), hasHistory = false, onRemoveHistory = {}, onClearBrowsingHistory = {},
                    backupActions = { BackupSettingsSection(flow) },
                )
                BackupRestoreDialogs(flow, chooseDocument = { flow.exportDocument(uri) }, openDocument = { flow.importDocument(uri) })
                BackupRestoreFeedback(flow)
            }
        }
        node(R.string.settings_general).performScrollTo().performClick()
    }

    private fun node(id: Int) = compose.onNodeWithText(context.getString(id))

    private fun waitForText(id: Int) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class TestDocuments(private val raw: String = "") : BackupDocuments {
        val written = AtomicReference<String?>()
        override suspend fun read(uri: Uri): String = raw
        override suspend fun write(uri: Uri, backup: String) { written.set(backup) }
    }

    private class TestBackupStore : BackupRestoreStore {
        val applied = AtomicReference<BackupSettings?>()
        override suspend fun readLibrary(site: Site, includeHistory: Boolean) =
            BackupSiteSnapshot(site, browsingHistory = if (includeHistory) emptyList() else null)
        override suspend fun readAllSavedSearches(site: Site): List<String> = emptyList()
        override suspend fun readSavedSearches(site: Site, scope: String?): List<String> = emptyList()
        override suspend fun readSettings(): BackupSettings = BackupSettings.fromAppSettings(AppSettings())
        override suspend fun readCredentials(site: Site): Credentials? = null
        override suspend fun replaceLibrary(before: BackupSiteSnapshot, after: BackupSiteSnapshot) = Unit
        override suspend fun restorePreferences(settings: BackupSettings?, savedSearches: Map<Site, BackupSavedSearches>) {
            applied.set(settings)
        }
        override suspend fun saveCredentials(site: Site, credentials: Credentials) = Unit
    }
}
