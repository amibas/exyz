package net.exyz.app.ui.account

import android.app.Application
import android.icu.text.ListFormatter
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.exyz.app.ExyzApp
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.SiteSessionHost
import net.exyz.app.data.BackupAccount
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupRestoreBasis
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreStore
import net.exyz.app.data.BackupSavedSearches
import net.exyz.app.data.BackupSettings
import net.exyz.app.data.BackupSiteSnapshot
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadSelection
import net.exyz.app.data.DownloadSettingsReload
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.RestoreCategory
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.RestoreOptions
import net.exyz.app.data.RestoreStatus
import net.exyz.app.data.RestoreTarget
import net.exyz.app.data.accountScope
import net.exyz.app.data.backupObject
import net.exyz.app.data.downloadKey
import net.exyz.app.data.encodeBackup
import net.exyz.app.data.encodeSiteSnapshot
import net.exyz.app.data.inspectBackup
import net.exyz.app.data.libraryCategories
import net.exyz.app.data.plan
import net.exyz.app.data.toBackupJson
import net.exyz.app.data.writeBackupJson
import net.exyz.app.model.AppSettings
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.FeedViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BackupRestoreSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val appContainer get() = (context.applicationContext as ExyzApp).appContainer
    private val uri = Uri.parse("content://net.exyz.app.test/backup.json")
    private val session = SiteSessionHost(
        createSession = { appContainer.createSiteSession(it) },
        releaseSession = SiteSessionContainer::release,
    )

    @After
    fun clearSession() = instrumentation.runOnMainSync { session.clear() }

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
    fun encryptedImportRetriesThenReplaceRefreshesTheOpenSessionAndDownloadEngine() = withLiveStore { store ->
        val restored = library(721L)
        val restoredDownload = DownloadPreferences(1, DownloadLocation.PRIVATE, wifiOnly = true, showNotification = false, saveNotes = false)
        val downloads = (context.applicationContext as net.exyz.app.ExyzApp).appContainer.downloadCoordinator
        runBlocking {
            store.seedLibrary(library(720L))
            seedPreferences(BackupSettings.fromAppSettings(AppSettings(
                downloadPreferences = DownloadPreferences(location = DownloadLocation.PICTURES),
            )), emptyMap(), Site.entries.toSet())
            downloads.initialize()
        }
        val passphrase = "backup password".toCharArray()
        val backup = try {
            encodeBackup(
                BackupPayload(1_800_000_000_000L, BackupSnapshot(
                    sites = Site.entries.associateWith { BackupSiteSnapshot(it) } + (Site.E621 to restored),
                    settings = BackupSettings.fromAppSettings(AppSettings(
                        activeSite = Site.BLEP,
                        galleryDisplay = GalleryDisplaySettings(columns = -1, imageHeightPercent = 0),
                        cornerRadiusScale = 7f,
                        downloadPreferences = restoredDownload,
                    )),
                )),
                passphrase,
            )
        } finally {
            passphrase.fill('\u0000')
        }
        val resumePreview = CompletableDeferred<Unit>()
        val slowStore = object : BackupRestoreStore by store {
            override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot {
                resumePreview.await()
                return store.readLibraryForRestore(site, category)
            }
        }
        openGeneral(TestDocuments(backup), slowStore, observeLibrary = true)
        waitForLibrary("720|folder-720|folder-720|pool-720|720|720|artist_720|")
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_unlock)
        compose.onNodeWithTag("backup_unlock_password").performTextInput("wrong")
        val unlock = node(R.string.backup_unlock_action)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        unlock.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForText(R.string.backup_unlock_failed)
        unlock.assertIsFocused().assertIsNotEnabled()
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onAllNodes(polite and hasAnyAncestor(isDialog())).assertCountEquals(1)
        compose.onNodeWithTag("backup_live_library").assertTextEquals("720|folder-720|folder-720|pool-720|720|720|artist_720|")
        compose.onNodeWithTag("backup_unlock_password").performTextInput("backup password")
        try {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            unlock.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            val size = unlock.fetchSemanticsNode().size
            unlock.performSemanticsAction(SemanticsActions.OnClick)
            val busy = SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription, context.getString(R.string.backup_unlocking),
            )
            compose.onNode(busy and polite).assertIsNotEnabled().assertIsFocused()
            compose.onAllNodes(polite and hasAnyAncestor(isDialog())).assertCountEquals(1)
            assertEquals(size, unlock.fetchSemanticsNode().size)
            unlock.performSemanticsAction(SemanticsActions.OnClick)
        } finally {
            resumePreview.complete(Unit)
        }

        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_settings_included).assertExists()
        node(R.string.backup_history_included).assertExists()
        node(R.string.backup_accounts_omitted).assertExists()
        compose.onNodeWithText(Site.E621.title).assertExists()
        compose.onNodeWithText(Site.BLEP.title).assertExists()
        node(R.string.backup_merge).assertIsSelected()
        node(R.string.backup_apply_settings).assertIsOff()
        node(R.string.backup_replace).performClick().assertIsSelected()
        node(R.string.backup_apply_settings).assertIsOn()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_restore_complete)
        waitForLibrary("721|folder-721|folder-721|pool-721|721|721|artist_721|search-721")
        compose.onNodeWithTag("backup_live_display").assertTextEquals("0|70|1.5")
        val settingsRow = context.getString(
            R.string.backup_result_row,
            context.getString(R.string.settings),
            context.getString(R.string.backup_result_restored),
        )
        val downloadsRow = context.getString(
            R.string.backup_result_row,
            context.getString(R.string.backup_result_downloads),
            context.getString(R.string.backup_result_restored),
        )
        compose.onNodeWithText(settingsRow).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(downloadsRow).performScrollTo().assertIsDisplayed()
        val downloadPost = restored.bookmarks.bookmarks.single().post.copy(id = 722L, original = "https://localhost:1/722.jpg")
        runBlocking {
            assertEquals(Site.BLEP, store.readSettings().activeSite)
            assertEquals(restoredDownload, store.readSettings().download)
            try {
                downloads.start(downloadPost)
                assertEquals(DownloadLocation.PRIVATE, downloads.record(downloadPost)?.location)
            } finally {
                downloads.cancel(DownloadSelection.Single(downloadKey(downloadPost)))
            }
        }
    }

    @Test
    fun downloadReloadFailureAfterSettingsCommitKeepsSavedSettingsAndReportsRuntimeUnknown() = withLiveStore { store ->
        val initial = DownloadPreferences(location = DownloadLocation.PICTURES)
        val restoredDownload = DownloadPreferences(1, DownloadLocation.PRIVATE, wifiOnly = true, showNotification = false, saveNotes = false)
        val downloads = appContainer.downloadCoordinator
        runBlocking { downloads.updateSettings(initial) }
        val failingReloadStore = object : BackupRestoreStore by store {
            var unavailable = true
            override suspend fun reloadDownloadSettings(): DownloadSettingsReload {
                if (unavailable) throw IOException("reload failed")
                return store.reloadDownloadSettings()
            }
        }
        val backup = encodeBackup(BackupPayload(123L, BackupSnapshot(
            settings = BackupSettings.fromAppSettings(AppSettings(downloadPreferences = restoredDownload)),
        )))
        try {
            openGeneral(TestDocuments(backup), failingReloadStore)
            node(R.string.backup_import).performScrollTo().performClick()
            waitForText(R.string.backup_restore_preview)
            node(R.string.backup_replace).performScrollTo().performClick()
            waitForEnabled(R.string.backup_restore_action)
            node(R.string.backup_restore_action).performClick()
            waitForText(R.string.backup_result_partial)
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.settings),
                context.getString(R.string.backup_result_restored),
            )).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.backup_result_downloads),
                context.getString(R.string.backup_result_unknown),
            )).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("reload failed", substring = true).assertDoesNotExist()

            val probe = library(725L).bookmarks.bookmarks.single().post.copy(id = 725L, original = "https://localhost:1/725.jpg")
            runBlocking {
                assertEquals(restoredDownload, store.readSettings().download)
                try {
                    downloads.start(probe)
                    assertEquals(DownloadLocation.PICTURES, downloads.record(probe)?.location)
                } finally {
                    downloads.cancel(DownloadSelection.Single(downloadKey(probe)))
                }
            }
            failingReloadStore.unavailable = false
            node(R.string.retry).performClick()
            waitForText(R.string.backup_result_finished)
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.backup_result_downloads),
                context.getString(R.string.backup_result_restored),
            )).performScrollTo().assertIsDisplayed()
            node(R.string.retry).assertDoesNotExist()
            node(R.string.close).performClick()
            val after = probe.copy(id = 728L, original = "https://localhost:1/728.jpg")
            runBlocking {
                assertEquals(restoredDownload, store.readSettings().download)
                try {
                    downloads.start(after)
                    assertEquals(DownloadLocation.PRIVATE, downloads.record(after)?.location)
                } finally {
                    downloads.cancel(DownloadSelection.Single(downloadKey(after)))
                }
            }
        } finally {
            runBlocking { downloads.updateSettings(initial) }
        }
    }

    @Test
    fun declinedSettingsPreserveStoredAndActiveDownloadBehavior() = withLiveStore { store ->
        val initial = DownloadPreferences(location = DownloadLocation.PICTURES)
        val incoming = DownloadPreferences(1, DownloadLocation.PRIVATE, wifiOnly = true, showNotification = false, saveNotes = false)
        val downloads = appContainer.downloadCoordinator
        runBlocking { downloads.updateSettings(initial) }
        val currentLibraries = runBlocking { Site.entries.associateWith { store.readLibrary(it, includeHistory = false) } }
        val backup = encodeBackup(BackupPayload(123L, BackupSnapshot(
            sites = currentLibraries,
            settings = BackupSettings.fromAppSettings(AppSettings(downloadPreferences = incoming)),
        )))
        try {
            openGeneral(TestDocuments(backup), store)
            node(R.string.backup_import).performScrollTo().performClick()
            waitForText(R.string.backup_restore_preview)
            node(R.string.backup_apply_settings).assertIsOff()
            waitForEnabled(R.string.backup_restore_action)
            node(R.string.backup_restore_action).performClick()
            waitForText(R.string.backup_result_unchanged)
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.settings),
                context.getString(R.string.backup_result_unselected),
            )).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.backup_result_downloads),
                context.getString(R.string.backup_result_unselected),
            )).performScrollTo().assertIsDisplayed()

            val probe = library(726L).bookmarks.bookmarks.single().post.copy(id = 726L, original = "https://localhost:1/726.jpg")
            runBlocking {
                assertEquals(initial, store.readSettings().download)
                try {
                    downloads.start(probe)
                    assertEquals(DownloadLocation.PICTURES, downloads.record(probe)?.location)
                } finally {
                    downloads.cancel(DownloadSelection.Single(downloadKey(probe)))
                }
            }
        } finally {
            runBlocking { downloads.updateSettings(initial) }
        }
    }

    @Test
    fun omittedSettingsPreserveStoredAndActiveDownloadBehavior() = withLiveStore { store ->
        val initial = DownloadPreferences(location = DownloadLocation.PICTURES)
        val downloads = appContainer.downloadCoordinator
        runBlocking { downloads.updateSettings(initial) }
        val currentLibraries = runBlocking { Site.entries.associateWith { store.readLibrary(it, includeHistory = false) } }
        val backup = encodeBackup(BackupPayload(123L, BackupSnapshot(sites = currentLibraries)))
        try {
            openGeneral(TestDocuments(backup), store)
            node(R.string.backup_import).performScrollTo().performClick()
            waitForText(R.string.backup_restore_preview)
            node(R.string.backup_replace).performScrollTo().performClick()
            node(R.string.backup_apply_settings).assertIsNotEnabled().assertIsOff()
            waitForEnabled(R.string.backup_restore_action)
            node(R.string.backup_restore_action).performClick()
            waitForText(R.string.backup_result_unchanged)
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.settings),
                context.getString(R.string.backup_result_omitted),
            )).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(
                R.string.backup_result_row,
                context.getString(R.string.backup_result_downloads),
                context.getString(R.string.backup_result_omitted),
            )).performScrollTo().assertIsDisplayed()

            val probe = library(727L).bookmarks.bookmarks.single().post.copy(id = 727L, original = "https://localhost:1/727.jpg")
            runBlocking {
                assertEquals(initial, store.readSettings().download)
                try {
                    downloads.start(probe)
                    assertEquals(DownloadLocation.PICTURES, downloads.record(probe)?.location)
                } finally {
                    downloads.cancel(DownloadSelection.Single(downloadKey(probe)))
                }
            }
        } finally {
            runBlocking { downloads.updateSettings(initial) }
        }
    }

    @Test
    fun previewNamesOmittedAndUnknownSitesAndReplaceKeepsOmittedSettings() = withLiveStore { store ->
        val keptContent = SiteContentSettings(safeOnly = false)
        val keptGuest = SitePreferences(blocked = "keep these filters")
        runBlocking {
            val settings = BackupSettings.fromAppSettings(
                AppSettings(siteContent = mapOf(Site.E621 to keptContent)), mapOf(Site.E621 to keptGuest),
            )
            seedPreferences(settings, emptyMap(), Site.entries.toSet())
        }
        val backup = writeBackupJson(backupObject(
            "schemaVersion" to 1, "exportedAt" to 123, "encrypted" to false,
            "payload" to backupObject(
                "sites" to backupObject(
                    Site.BLEP.id to encodeSiteSnapshot(Site.BLEP, BackupSiteSnapshot(Site.BLEP)),
                    "future-site" to backupObject(),
                ),
                "settings" to BackupSettings.fromAppSettings(
                    AppSettings(showNotes = false, siteContent = mapOf(Site.E621 to SiteContentSettings())),
                ).toBackupJson(),
            ),
        ))
        openGeneral(TestDocuments(backup), store)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        val omitted = ListFormatter.getInstance(context.resources.configuration.locales[0])
            .format(listOf(Site.E621.title, Site.FLOOFGENS.title))
        compose.onNodeWithText(context.getString(R.string.backup_sites_omitted, omitted)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.backup_sites_skipped, "future-site")).assertIsDisplayed()
        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_restore_complete)

        val applied = runBlocking { store.readSettings() }
        assertEquals(keptContent, applied.siteContent[Site.E621])
        assertEquals(keptGuest, applied.guestPreferences[Site.E621])
        assertFalse(applied.showNotes)
    }

    @Test
    fun replaceKeepsTheDisabledSettingsCheckboxUncheckedWhenSettingsWereOmitted() {
        openGeneral(TestDocuments(encodeBackup(BackupPayload(123, BackupSnapshot()))))
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_settings_omitted).assertExists()
        node(R.string.backup_apply_settings).assertIsNotEnabled().assertIsOff()
        node(R.string.backup_replace).performClick().assertIsSelected()
        node(R.string.backup_apply_settings).assertIsNotEnabled().assertIsOff()
    }

    @Test
    fun aFailedPreferencesWriteStillUpdatesTheOpenRoomLibrary() = withLiveStore { store ->
        val failingStore = object : BackupRestoreStore by store {
            override suspend fun restorePreferences(
                settings: BackupSettings?,
                savedSearches: Map<Site, BackupSavedSearches>,
                includedSites: Set<Site>,
                expected: BackupRestoreBasis,
                onCommitted: () -> Unit,
            ) {
                throw IOException("preference write failed")
            }
        }
        runBlocking { store.seedLibrary(library(730L)) }
        val imported = BackupSnapshot(sites = Site.entries.associateWith { BackupSiteSnapshot(it) } + (Site.E621 to library(731L)))
        openGeneral(TestDocuments(encodeBackup(BackupPayload(123, imported))), failingStore, observeLibrary = true)
        waitForLibrary("730|folder-730|folder-730|pool-730|730|730|artist_730|")
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_replace).performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_result_partial)
        waitForLibrary("731|folder-731|folder-731|pool-731|731|731|artist_731|")
        node(R.string.close).performClick()
        node(R.string.backup_import).assertIsEnabled()
    }

    @Test
    fun failedReadingProgressShowsCommittedBookmarksAndCloseKeepsThePartialLibrary() = withLiveStore { store ->
        runBlocking { store.seedLibrary(library(740L)) }
        val failingStore = object : BackupRestoreStore by store {
            override suspend fun replaceLibrary(
                category: RestoreCategory,
                before: BackupSiteSnapshot,
                after: BackupSiteSnapshot,
                mode: RestoreMode,
                onCommitted: () -> Unit,
            ) {
                if (category == RestoreCategory.READING_PROGRESS && after.site == Site.E621) throw IOException("private failure")
                store.replaceLibrary(category, before, after, mode, onCommitted)
            }
        }
        val sites = Site.entries.associateWith { BackupSiteSnapshot(it) } + (Site.E621 to library(741L))
        openGeneral(TestDocuments(encodeBackup(BackupPayload(123, BackupSnapshot(sites)))), failingStore, observeLibrary = true)
        waitForLibrary("740|folder-740|folder-740|pool-740|740|740|artist_740|")
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_result_partial)
        val partial = "741|folder-741|folder-741|pool-741|740|740|artist_740|"
        waitForLibrary(partial)
        val posts = context.resources.getQuantityString(R.plurals.backup_post_bookmark_count, 1, 1)
        val folders = context.resources.getQuantityString(R.plurals.backup_bookmark_folder_count, 1, 1)
        val bookmarks = context.getString(R.string.backup_result_bookmark_counts, posts, folders)
        val progress = context.resources.getQuantityString(R.plurals.backup_reading_progress_count, 1, 1)
        compose.onNodeWithText(context.getString(R.string.backup_result_row, bookmarks, context.getString(R.string.backup_result_restored)))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.backup_result_row, progress, context.getString(R.string.backup_result_failed)))
            .performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.backup_result_row, context.getString(R.string.backup_result_artists),
            context.getString(R.string.backup_result_pending)))[0].performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("private failure", substring = true).assertDoesNotExist()
        node(R.string.close).performClick()
        node(R.string.backup_result_partial).assertDoesNotExist()
        node(R.string.backup_import).assertIsEnabled()
        waitForLibrary(partial)
        val actual = runBlocking { store.readLibrary(Site.E621, includeHistory = true) }
        assertEquals(library(741L).bookmarks, actual.bookmarks)
        assertEquals(library(740L).readingProgress, actual.readingProgress)
    }

    @Test
    fun retryReviewsPendingProgressAndKeepsPostEditsAndTheUnlockedOptions() = withLiveStore { store ->
        val site = Site.E621
        val failingStore = object : BackupRestoreStore by store {
            var fail = true
            override suspend fun replaceLibrary(
                category: RestoreCategory,
                before: BackupSiteSnapshot,
                after: BackupSiteSnapshot,
                mode: RestoreMode,
                onCommitted: () -> Unit,
            ) {
                if (category == RestoreCategory.READING_PROGRESS && fail) {
                    fail = false
                    throw IOException("private failure")
                }
                store.replaceLibrary(category, before, after, mode, onCommitted)
            }
        }
        val initial = runBlocking {
            store.seedLibrary(library(770))
            store.readSettings()
        }
        val sites = Site.entries.associateWith { BackupSiteSnapshot(it) } + (site to library(771))
        val payload = BackupPayload(123, BackupSnapshot(sites, settings = initial.copy(showNotes = !initial.showNotes)))
        val password = "retry password".toCharArray()
        val raw = try { encodeBackup(payload, password) } finally { password.fill('\u0000') }
        openGeneral(TestDocuments(raw), failingStore, observeLibrary = true)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_unlock)
        compose.onNodeWithTag("backup_unlock_password").performTextInput("retry password")
        node(R.string.backup_unlock_action).performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_apply_settings).performScrollTo().assertIsOn().performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_result_partial)
        waitForLibrary("771|folder-771|folder-771|pool-771|770|770|artist_770|")
        runBlocking {
            val current = store.readLibrary(site, true)
            store.replaceLibrary(RestoreCategory.POST_BOOKMARKS, current, library(772)) {}
            appContainer.siteLibraries(site).readingProgress.save(770L, 773L, 3, 10, { false })
        }
        node(R.string.retry).performClick()
        waitForText(R.string.backup_preview_changed_notice)
        node(R.string.backup_replace).assertIsSelected().assertIsNotEnabled()
        node(R.string.backup_apply_settings).assertIsOff().assertIsNotEnabled()
        val label = context.getString(R.string.backup_preview_category_reading_progress)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_update_same_count, label, 1, 1))
            .performScrollTo().assertIsDisplayed()
        assertEquals(773L, runBlocking { store.readLibrary(site, true).readingProgress.single().lastPostId })
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_result_finished)
        val folder = library(772).bookmarks.folders.single().folderId
        val query = library(771).savedSearches.single()
        for (value in listOf("retry password", folder, query, "private failure")) {
            compose.onNode(hasAnyAncestor(isDialog()) and hasText(value, substring = true)).assertDoesNotExist()
        }
        waitForLibrary("772|$folder|$folder|pool-771|771|771|artist_771|$query")
        node(R.string.close).performClick()
        node(R.string.backup_import).assertIsEnabled()
        runBlocking {
            assertEquals(initial.showNotes, store.readSettings().showNotes)
            assertEquals(library(772).bookmarks, store.readLibrary(site, true).bookmarks)
            assertEquals(library(771).readingProgress, store.readLibrary(site, true).readingProgress)
        }
    }

    @Test
    fun progressEditedAtCommitPausesReplaceAndClosingKeepsBothEdits() = withLiveStore { store ->
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val racing = object : BackupRestoreStore by store {
            override suspend fun replaceLibrary(
                category: RestoreCategory,
                before: BackupSiteSnapshot,
                after: BackupSiteSnapshot,
                mode: RestoreMode,
                onCommitted: () -> Unit,
            ) {
                if (category == RestoreCategory.READING_PROGRESS) {
                    reached.complete(Unit)
                    resume.await()
                }
                store.replaceLibrary(category, before, after, mode, onCommitted)
            }
        }
        runBlocking { store.seedLibrary(library(760)) }
        openGeneral(TestDocuments(partialBackup(library(761))), racing)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        try {
            compose.waitUntil(10_000) { reached.isCompleted }
            runBlocking { appContainer.siteLibraries(Site.E621).readingProgress.save(760L, 762L, 3, 10, { false }) }
        } finally {
            resume.complete(Unit)
        }
        waitForText(R.string.backup_preview_changed_notice)
        val posts = context.resources.getQuantityString(R.plurals.backup_post_bookmark_count, 1, 1)
        val folders = context.resources.getQuantityString(R.plurals.backup_bookmark_folder_count, 1, 1)
        val bookmarks = context.getString(R.string.backup_result_bookmark_counts, posts, folders)
        compose.onNodeWithText(context.getString(R.string.backup_result_row, bookmarks, context.getString(R.string.backup_result_restored)))
            .performScrollTo().assertIsDisplayed()
        val label = context.getString(R.string.backup_preview_category_reading_progress)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_update_same_count, label, 1, 1))
            .performScrollTo().assertIsDisplayed()
        node(R.string.close).performClick()
        node(R.string.backup_import).assertIsEnabled()
        val actual = runBlocking { store.readLibrary(Site.E621, includeHistory = true) }
        assertEquals(library(761).bookmarks, actual.bookmarks)
        assertEquals(762L, actual.readingProgress.single().lastPostId)
        assertEquals(library(760).artistSubscriptions, actual.artistSubscriptions)
    }

    @Test
    fun ordinarySignInWinsAtAccountCommitAndSwitchAfterApprovalCannotRetargetSearches() = withLiveStore { store ->
        val site = Site.E621
        val ordinary = CredentialStore(context, site)
        val settings = appContainer.settingsRepository
        val original = ordinary.load()
        val targetScope = "id:87563"
        val otherScope = "id:87564"
        val passphrase = "restore".toCharArray()
        runBlocking {
            val targetSearches = settings.savedSearches(site, targetScope)
            val otherSearches = settings.savedSearches(site, otherScope)
            try {
                ordinary.clear()
                settings.setSavedSearches(site, targetScope, listOf("first"))
                settings.setSavedSearches(site, otherScope, listOf("second"))
                val incoming = BackupSnapshot(
                    sites = Site.entries.associateWith { BackupSiteSnapshot(it, savedSearches = listOf("imported")) },
                    accounts = mapOf(site to BackupAccount(site, "incoming", "key", "87563")),
                )
                val racing = object : BackupRestoreStore by store {
                    var switchAtAccount = true
                    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
                        if (switchAtAccount) {
                            switchAtAccount = false
                            ordinary.save(Credentials("another", "local", "87564"))
                        }
                        store.saveCredentials(site, credentials, expected, onCommitted)
                    }

                    override suspend fun restorePreferences(
                        settings: BackupSettings?,
                        savedSearches: Map<Site, BackupSavedSearches>,
                        includedSites: Set<Site>,
                        expected: BackupRestoreBasis,
                        onCommitted: () -> Unit,
                    ) {
                        ordinary.save(Credentials("another", "rotated", "87564"))
                        store.restorePreferences(settings, savedSearches, includedSites, expected, onCommitted)
                    }
                }
                val coordinator = BackupRestoreCoordinator(racing)
                val file = coordinator.inspect(encodeBackup(BackupPayload(123, incoming), passphrase))
                val plan = coordinator.plan(coordinator.preview(file, passphrase), RestoreOptions(RestoreMode.REPLACE))
                val account = coordinator.restore(plan) {}
                assertTrue(account.needsConfirmation)
                assertEquals("local", store.readCredentials(site)?.key)
                val searches = coordinator.restore(account.plan, account.report) {}
                assertTrue(searches.needsConfirmation)
                assertEquals("rotated", store.readCredentials(site)?.key)
                assertEquals(otherScope, searches.plan.basis.sites.getValue(site).targetScope)
                assertEquals(listOf("first"), settings.savedSearches(site, targetScope))
                assertEquals(listOf("second"), settings.savedSearches(site, otherScope))
            } finally {
                passphrase.fill('\u0000')
                if (original == null) ordinary.clear() else ordinary.save(original)
                settings.setSavedSearches(site, targetScope, targetSearches)
                settings.setSavedSearches(site, otherScope, otherSearches)
            }
        }
    }

    @Test
    fun matchingSearchesAndSettingsStayGuardedThroughRepeatedPreferenceConflicts() = withLiveStore { store ->
        val repo = appContainer.settingsRepository
        runBlocking {
            val site = Site.E621
            val other = Site.BLEP
            val scope = store.readCredentials(site)?.accountScope()
            val otherScope = store.readCredentials(other)?.accountScope()
            val initial = store.readSettings()
            val backup = BackupSnapshot(
                sites = Site.entries.associateWith {
                    store.readLibrary(it, includeHistory = false).copy(savedSearches = when (it) {
                        site -> listOf("incoming")
                        other -> listOf("matching")
                        else -> emptyList()
                    })
                },
                settings = initial,
            )
            val file = encodeBackup(BackupPayload(123, backup))
            for (mode in RestoreMode.entries) {
                repo.saveDownloadPreferences(initial.download)
                repo.setSavedSearches(site, scope, listOf("original"))
                repo.setSavedSearches(other, otherScope, listOf("matching"))
                val racing = object : BackupRestoreStore by store {
                    var edit = 0
                    override suspend fun restorePreferences(
                        settings: BackupSettings?,
                        savedSearches: Map<Site, BackupSavedSearches>,
                        includedSites: Set<Site>,
                        expected: BackupRestoreBasis,
                        onCommitted: () -> Unit,
                    ) {
                        when (edit++) {
                            0 -> repo.setSavedSearches(other, otherScope, listOf("edited"))
                            1 -> repo.saveDownloadPreferences(initial.download.copy(wifiOnly = !initial.download.wifiOnly))
                        }
                        store.restorePreferences(settings, savedSearches, includedSites, expected, onCommitted)
                    }
                }
                val coordinator = BackupRestoreCoordinator(racing)
                val backupFile = coordinator.preview(coordinator.inspect(file))
                val approved = coordinator.plan(backupFile, RestoreOptions(mode, applySettings = true))
                val first = coordinator.restore(approved) {}
                assertTrue(first.needsConfirmation)
                val otherSearches = RestoreTarget(RestoreCategory.SAVED_SEARCHES, other)
                assertEquals(RestoreStatus.NOT_ATTEMPTED, first.report.outcomes.getValue(otherSearches).status)
                assertEquals(listOf("original"), repo.savedSearches(site, scope))
                assertEquals(listOf("edited"), repo.savedSearches(other, otherScope))
                val second = coordinator.restore(first.plan, first.report) {}
                assertTrue(second.needsConfirmation)
                assertEquals(RestoreStatus.NOT_ATTEMPTED, second.report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
                assertEquals(!initial.download.wifiOnly, store.readSettings().download.wifiOnly)
                assertEquals(listOf("original"), repo.savedSearches(site, scope))
                assertEquals(listOf("edited"), repo.savedSearches(other, otherScope))
                assertTrue(coordinator.restore(second.plan, second.report) {}.report.complete)
                assertEquals(initial.download, store.readSettings().download)
                val merged = mode == RestoreMode.MERGE
                assertEquals(if (merged) listOf("original", "incoming") else listOf("incoming"), repo.savedSearches(site, scope))
                assertEquals(if (merged) listOf("edited", "matching") else listOf("matching"), repo.savedSearches(other, otherScope))
            }
        }
    }

    @Test
    fun ordinarySettingsAndSearchWritesAtCommitInvalidateTheWholePreferencesEdit() = withLiveStore { store ->
        val repo = appContainer.settingsRepository
        val site = Site.E621
        runBlocking {
            val scope = store.readCredentials(site)?.accountScope()
            repo.setSavedSearches(site, scope, listOf("local"))
            val initial = store.readSettings()
            val backup = BackupSnapshot(
                sites = Site.entries.associateWith { BackupSiteSnapshot(it, savedSearches = listOf("backup")) },
                settings = initial.copy(showNotes = !initial.showNotes),
            )
            val racing = object : BackupRestoreStore by store {
                var edit = 0
                override suspend fun restorePreferences(
                    settings: BackupSettings?,
                    savedSearches: Map<Site, BackupSavedSearches>,
                    includedSites: Set<Site>,
                    expected: BackupRestoreBasis,
                    onCommitted: () -> Unit,
                ) {
                    when (edit++) {
                        0 -> repo.saveDownloadPreferences(initial.download.copy(wifiOnly = !initial.download.wifiOnly))
                        1 -> repo.setLocalPreferences(site, null, """{"blacklisted_tags":"fresh"}""")
                        2 -> repo.setSavedSearches(site, scope, listOf("edited"))
                    }
                    store.restorePreferences(settings, savedSearches, includedSites, expected, onCommitted)
                }
            }
            val coordinator = BackupRestoreCoordinator(racing)
            val prepared = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123, backup))))
            var run = coordinator.restore(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE))) {}
            assertTrue(run.needsConfirmation)
            assertEquals(!initial.download.wifiOnly, store.readSettings().download.wifiOnly)
            assertEquals(listOf("local"), repo.savedSearches(site, scope))
            run = coordinator.restore(run.plan, run.report) {}
            assertTrue(run.needsConfirmation)
            assertEquals("fresh", store.readSettings().guestPreferences[site]?.blocked)
            run = coordinator.restore(run.plan, run.report) {}
            assertTrue(run.needsConfirmation)
            assertEquals(listOf("edited"), repo.savedSearches(site, scope))
            assertEquals(initial.showNotes, store.readSettings().showNotes)
            assertTrue(coordinator.restore(run.plan, run.report) {}.report.complete)
            assertEquals(listOf("backup"), repo.savedSearches(site, scope))
            assertEquals(!initial.showNotes, store.readSettings().showNotes)
        }
    }

    private suspend fun seedPreferences(
        settings: BackupSettings?,
        searches: Map<Site, BackupSavedSearches>,
        sites: Set<Site>,
    ) {
        appContainer.settingsRepository.restoreBackupPreferences(settings, searches, sites)
        if (settings != null) appContainer.downloadCoordinator.reloadSettings()
    }

    private suspend fun LiveBackupStore.seedLibrary(snapshot: BackupSiteSnapshot) {
        val before = readLibrary(snapshot.site, includeHistory = true)
        for (category in libraryCategories) replaceLibrary(category, before, snapshot) {}
    }

    private fun liveStore(): LiveBackupStore = LiveBackupStore(
        context = context,
        settingsRepository = appContainer.settingsRepository,
        siteLibraries = appContainer::siteLibraries,
        downloadCoordinator = appContainer.downloadCoordinator,
    )

    private fun openGeneral(
        documents: TestDocuments,
        store: BackupRestoreStore = liveStore(),
        observeLibrary: Boolean = false,
    ) {
        val coordinator = BackupRestoreCoordinator(store)
        val flow = BackupRestoreViewModel(coordinator, documents) { result ->
            session.currentSite()?.let { activeSite ->
                val restored = result.sites[activeSite]
                if (restored != null) {
                    session.sessionFor(activeSite).session.reconcileAfterBackup(restored, coordinator::recheckSession)
                }
            }
        }
        compose.setContent {
            MaterialTheme {
                var section by remember { mutableStateOf<SettingsSection?>(null) }
                val model = remember { session.sessionFor(Site.E621) }
                val account by model.session.account.collectAsState()
                val appSettings by appContainer.settingsRepository.settings.collectAsState()
                val display = remember(appSettings) {
                    GalleryDisplayState(appSettings.galleryDisplay, appSettings.galleryPageDisplays)
                }
                val corner = appSettings.cornerRadiusScale
                val media = appSettings.mediaPreferences
                val safeOnly = appSettings.contentFor(Site.E621).safeOnly
                val tags = appSettings.contentFor(Site.E621).tagDisplay
                Box {
                    AccountScreen(
                        account = account, safeOnly = safeOnly, loginOnly = false, section = section,
                        openSection = { section = it }, login = { _, _ -> }, logout = {}, setSafeOnly = {},
                        tagDisplay = tags, updateTags = {}, mediaPreferences = media,
                        updateMediaPreferences = {},
                        downloadPreferences = appSettings.downloadPreferences,
                        onUpdateDownloadPreferences = {},
                        themeMode = appSettings.themeMode,
                        onSetThemeMode = {},
                        demoTheme = appSettings.demoTheme,
                        onSetDemoTheme = {},
                        bottomBarBlur = appSettings.bottomBarBlur,
                        onSetBottomBarBlur = {},
                        showBottomBar = appSettings.showBottomBar,
                        onSetShowBottomBar = {},
                        bottomBarShowLabels = appSettings.bottomBarShowLabels,
                        onSetBottomBarShowLabels = {},
                        predictiveBackAnimation = appSettings.predictiveBackAnimation,
                        onSetPredictiveBackAnimation = {},
                        cornerRadiusScale = corner, persistCornerRadiusScale = {}, preferences = model.session.preferences, galleryDisplays = display,
                        galleryPage = null, openGalleryPage = {}, updateGlobalGalleryDisplay = {},
                        saveGalleryPageDisplay = { _, _, _ -> }, checkOnStartup = false, setCheckOnStartup = {},
                        about = {}, site = Site.E621, recordBrowsingHistory = true, setRecordBrowsingHistory = {},
                        historyPosts = emptyList(), hasHistory = false, onRemoveHistory = {}, onClearBrowsingHistory = {},
                        backupActions = { BackupSettingsSection(flow) },
                    )
                    if (observeLibrary) {
                        LiveLibrary(model)
                        Text("${display.global.columns}|${display.global.imageHeightPercent}|$corner", Modifier.testTag("backup_live_display"))
                    }
                }
                BackupRestoreDialogs(flow, chooseDocument = { flow.exportDocument(uri) }, openDocument = { flow.importDocument(uri) })
                BackupRestoreFeedback(flow)
            }
        }
        node(R.string.settings_general).performScrollTo().performClick()
    }

    private fun partialBackup(vararg sites: BackupSiteSnapshot) = writeBackupJson(backupObject(
        "schemaVersion" to 1, "exportedAt" to 123L, "encrypted" to false,
        "payload" to backupObject(
            "sites" to backupObject(*sites.map { it.site.id to encodeSiteSnapshot(it.site, it) }.toTypedArray()),
        ),
    ))

    @Test
    fun previewSameCountReadingProgressChangeReportsTotalRemainsWithoutClaimingAllUpdated() = withLiveStore { store ->
        val localProgress = (1L..100L).map { id -> ReadingProgress(Site.E621, id, id * 10L, 1, 10, false, id) }
        val backupProgress = localProgress.mapIndexed { index, entry ->
            if (index == 0) entry.copy(lastPostId = 9_999L, lastPageIndex = 5, updatedAt = 200L) else entry
        }
        runBlocking {
            store.seedLibrary(BackupSiteSnapshot(Site.E621, readingProgress = localProgress, browsingHistory = emptyList()))
        }
        val backup = partialBackup(BackupSiteSnapshot(Site.E621, readingProgress = backupProgress))
        openGeneral(TestDocuments(backup), store)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        val label = context.getString(R.string.backup_preview_category_reading_progress)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_update_same_count, label, 100, 100))
            .performScrollTo().assertIsDisplayed()
        assertEquals(
            localProgress.toSet(),
            runBlocking { store.readLibrary(Site.E621, includeHistory = false).readingProgress.toSet() },
        )
    }

    @Test
    fun previewShowsActualChangesClearOmittedAndUnknownWithoutWriting() = withLiveStore { store ->
        val local = library(740L)
        runBlocking { store.seedLibrary(local) }
        val backup = partialBackup(
            BackupSiteSnapshot(Site.E621, poolBookmarks = local.poolBookmarks, browsingHistory = emptyList()),
            BackupSiteSnapshot(Site.BLEP, browsingHistory = null),
        )
        openGeneral(TestDocuments(backup), store)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_merge).assertIsSelected()
        val poolsLabel = context.getString(R.string.backup_preview_category_pool_bookmarks)
        val historyLabel = context.getString(R.string.backup_preview_category_browsing_history)
        compose.onAllNodesWithText(context.getString(R.string.backup_preview_impact_unchanged, poolsLabel, 1))
            .fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_omitted, historyLabel)).performScrollTo().assertIsDisplayed()

        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_clear, historyLabel, 1))
            .performScrollTo().assertIsDisplayed()
        assertEquals(local.bookmarks, runBlocking { store.readLibrary(Site.E621, includeHistory = false).bookmarks })
        assertEquals(local.browsingHistory, runBlocking { store.readLibrary(Site.E621, includeHistory = true).browsingHistory })
    }

    @Test
    fun previewReportsUnknownCountsWhenLocalLibraryCannotBeRead() = withLiveStore { store ->
        val unreadableStore = object : BackupRestoreStore by store {
            override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
                throw IOException("library unreadable")
            }

            override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot {
                throw IOException("library unreadable")
            }
        }
        val backup = partialBackup(library(745L))
        openGeneral(TestDocuments(backup), unreadableStore)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        compose.onNodeWithTag("backup_preview_unknown_notice").assertIsDisplayed()
        val postsLabel = context.getString(R.string.backup_preview_category_post_bookmarks)
        compose.onNodeWithText(context.getString(R.string.backup_preview_impact_unknown, postsLabel, 1))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun previewRefreshesObsoleteBasisBeforeCommittingRestore() = withLiveStore { store ->
        runBlocking { store.seedLibrary(library(750L)) }
        val backup = partialBackup(library(751L))
        openGeneral(TestDocuments(backup), store)
        node(R.string.backup_import).performScrollTo().performClick()
        waitForText(R.string.backup_restore_preview)
        node(R.string.backup_replace).performScrollTo().performClick()
        waitForEnabled(R.string.backup_restore_action)

        runBlocking { store.seedLibrary(library(752L)) }
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_preview_changed_notice)
        assertEquals(listOf(752L), runBlocking { store.readLibrary(Site.E621, includeHistory = false).bookmarks.bookmarks.map { it.post.id } })

        waitForEnabled(R.string.backup_restore_action)
        node(R.string.backup_restore_action).performClick()
        waitForText(R.string.backup_restore_complete)
        assertEquals(listOf(751L), runBlocking { store.readLibrary(Site.E621, includeHistory = false).bookmarks.bookmarks.map { it.post.id } })
    }

    private fun node(id: Int) = compose.onNodeWithText(context.getString(id))

    private fun waitForText(id: Int) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEnabled(id: Int) {
        val text = context.getString(id)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class TestDocuments(private val raw: String = "") : BackupDocuments {
        val written = AtomicReference<String?>()
        override suspend fun read(uri: Uri): String = raw
        override suspend fun write(uri: Uri, backup: String) { written.set(backup) }
    }

    private fun waitForLibrary(summary: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(summary).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("backup_live_library").assertTextEquals(summary)
    }

    @androidx.compose.runtime.Composable
    private fun LiveLibrary(model: SiteSessionContainer) {
        val posts by model.libraries.bookmarks.bookmarks.collectAsState()
        val folders by model.libraries.bookmarks.folders.collectAsState()
        val assignments by model.libraries.bookmarks.folderByPostId.collectAsState()
        val pools by model.libraries.poolBookmarks.bookmarks.collectAsState()
        val progress by model.libraries.readingProgress.progress.collectAsState()
        val history by model.libraries.browsingHistory.history.collectAsState()
        val subscriptions by model.libraries.artistSubscriptions.subscriptions.collectAsState()
        val scope = rememberCoroutineScope()
        val searchFeed = remember(model, scope) {
            FeedViewModel(
                siteSession = model.session,
                settingsRepository = appContainer.settingsRepository,
                page = GalleryPage.SEARCH,
                coroutineScope = scope,
            )
        }
        val searches by searchFeed.savedSearches.collectAsState()
        Text(listOf(
            posts.joinToString { it.id.toString() },
            folders.joinToString { it.folderId },
            posts.joinToString { assignments[it.id].orEmpty() },
            pools.joinToString { it.name },
            progress.joinToString { it.poolId.toString() },
            history.joinToString { it.postId.toString() },
            subscriptions.joinToString { it.artistTag },
            searches?.joinToString() ?: "unavailable",
        ).joinToString("|"), Modifier.testTag("backup_live_library"))
    }

    private fun withLiveStore(test: (LiveBackupStore) -> Unit) {
        val store = liveStore()
        val (settings, libraries, searches) = runBlocking {
            Triple(store.readSettings(), Site.entries.associateWith { store.readLibrary(it, includeHistory = true) },
                Site.entries.associateWith { site ->
                    val scope = store.readCredentials(site)?.accountScope()
                    BackupSavedSearches(scope, store.readSavedSearches(site, scope))
                })
        }
        try {
            runBlocking { seedPreferences(null, searches.mapValues { (_, value) -> value.copy(queries = emptyList()) }, searches.keys) }
            test(store)
        } finally {
            clearSession()
            runBlocking {
                libraries.values.forEach { store.seedLibrary(it) }
                seedPreferences(settings, searches, searches.keys)
            }
        }
    }

    private fun library(id: Long): BackupSiteSnapshot {
        val site = Site.E621
        val folder = BookmarkFolder(site, "folder-$id", "Folder $id", id)
        val post = Post(
            id = id, preview = "", sample = "", original = "", video = "", ext = "jpg", width = 20, height = 20,
            score = 0, favorites = 0, rating = "s", artists = emptyList(), tags = emptyList(), description = "",
            favorited = false, site = site,
        )
        return BackupSiteSnapshot(
            site, savedSearches = listOf("search-$id"),
            bookmarks = BookmarkLibrarySnapshot(site, listOf(folder), listOf(PostBookmark(post, folder.folderId))),
            poolBookmarks = listOf(PoolBookmark(site, id, "pool-$id", "", "series", 10, null, id, id)),
            readingProgress = listOf(ReadingProgress(site, id, id, 2, 10, false, id)),
            artistSubscriptions = listOf(ArtistSubscription(site, "artist_$id", id, id)),
            browsingHistory = listOf(BrowsingHistoryEntry(site, post, id)),
        )
    }
}
