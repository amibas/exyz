package net.exyz.app.ui.account

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.ExyzApp
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.SiteSessionContainer
import net.exyz.app.blockUnverifiedStorage
import net.exyz.app.data.BackupAccount
import net.exyz.app.data.BackupPayload
import net.exyz.app.data.BackupRestoreBasis
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreStore
import net.exyz.app.data.BackupSavedSearches
import net.exyz.app.data.BackupSiteSnapshot
import net.exyz.app.data.BackupSnapshot
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RestoreCategory
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.RestoreOptions
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.encodeBackup
import net.exyz.app.data.plan
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Site
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.ui.AdaptiveLayout
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.search.SearchScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BackupSessionRecoveryTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val appContainer get() = (context.applicationContext as ExyzApp).appContainer

    @Test
    fun damagedCredentialsStayUnavailableAndCanBeReadAfterStorageRecovers() = runBlocking {
        val site = Site.BLEP
        val store = CredentialStore(context, site)
        val before = store.loadForBackup()
        val prefs = context.getSharedPreferences("${site.id}_credentials", Context.MODE_PRIVATE)
        try {
            store.save(Credentials("reader", "private-key", "42"))
            val data = checkNotNull(prefs.getString("data", null))
            val iv = checkNotNull(prefs.getString("iv", null))
            assertTrue(prefs.edit().putString("data", "bad").commit())
            assertTrue(runCatching { store.loadForBackup() }.isFailure)
            assertEquals("bad", prefs.getString("data", null))
            assertEquals(iv, prefs.getString("iv", null))
            assertTrue(prefs.edit().remove("data").commit())
            assertTrue(runCatching { store.loadForBackup() }.isFailure)
            assertTrue(prefs.edit().putString("data", data).commit())
            assertEquals("reader", CredentialStore(context, site).loadForBackup()?.username)
        } finally {
            if (before == null) store.clear() else store.save(before)
        }
    }

    @Test
    fun accountSwitchAndScopedSearchesDoNotLeakAndUnavailableSearchesStayDistinctFromEmpty() = runBlocking {
        val site = Site.E621
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStoreFile = File(context.cacheDir, "backup_session_recovery_${System.nanoTime()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = ioScope) { dataStoreFile }
        val settings = SettingsRepository(dataStore, ioScope)
        val credStore = CredentialStore(context, site)
        val previousCreds = credStore.loadForBackup()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val native = fakePreferencesNative()
        val container = createContainer(site, credStore, settings, native, scope)
        val live = LiveBackupStore(context, settings, appContainer::siteLibraries, appContainer.downloadCoordinator)
        val coordinator = BackupRestoreCoordinator(live)
        try {
            credStore.save(Credentials("alice", "alice-key", "1"))
            settings.setSavedSearches(site, "id:1", listOf("alice-tag"))
            settings.setSavedSearches(site, "id:2", listOf("bob-tag"))
            settings.setSavedSearches(Site.BLEP, null, listOf("blep-tag"))
            container.session.switchAccount(Credentials("alice", "alice-key", "1"))
            withTimeout(5_000) { container.session.preferences.state.first { it.ready } }

            val vm = FeedViewModel(container.session, settings, page = GalleryPage.SEARCH, queryRequired = true, coroutineScope = scope)
            withTimeout(5_000) { vm.savedSearches.first { it == listOf("alice-tag") } }

            val backup = prepareAccountBackup(site, live, BackupAccount(site, "bob", "bob-key", "2"), listOf("bob-restored"))
            val plan = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE))
            val run = coordinator.restore(plan) { result ->
                container.session.reconcileAfterBackup(result.sites.getValue(site), coordinator::recheckSession)
            }
            assertTrue(run.report.complete)
            assertEquals("bob", credStore.loadForBackup()?.username)
            assertEquals("bob", container.session.account.value.username)
            assertEquals(listOf("bob-restored"), withTimeout(5_000) { vm.savedSearches.first { it == listOf("bob-restored") } })
            assertEquals(listOf("alice-tag"), settings.savedSearches(site, "id:1"))
            assertFalse(vm.savedSearches.value.orEmpty().contains("alice-tag"))
            assertFalse(vm.savedSearches.value.orEmpty().contains("blep-tag"))

            val bobKey = stringPreferencesKey("saved_searches:e621:id:2")
            dataStore.edit { it[bobKey] = "malformed-json" }
            vm.loadScopedSearches()
            withTimeout(5_000) { vm.savedSearches.first { it == null } }
            assertNull(vm.savedSearches.value)
            vm.saveSearch("should-not-overwrite")
            assertEquals("malformed-json", dataStore.data.first()[bobKey])

            compose.setContent {
                MaterialTheme {
                    val state by vm.state.collectAsState()
                    SearchScreen(
                        model = vm,
                        searchState = state,
                        adaptiveLayout = remember { AdaptiveLayout(DpSize(400.dp, 800.dp)) },
                        safeOnly = true,
                        openMenu = {},
                        display = GalleryDisplaySettings(),
                        useGlobal = true,
                        updateDisplay = {},
                        updateUseGlobal = {},
                        sidePaneVisible = false,
                        onSidePaneVisibleChange = {},
                        gesturesEnabled = true,
                        snackbarHost = {},
                        results = {},
                        onSavedDrawerOpen = {},
                    )
                }
            }
            compose.onNodeWithContentDescription(context.getString(R.string.open_saved_searches)).performClick()
            waitForText(R.string.saved_searches_unavailable)
            compose.onNodeWithText(context.getString(R.string.empty_saved_searches)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.retry)).assertIsDisplayed()

            settings.setSavedSearches(site, "id:2", emptyList())
            compose.onNodeWithText(context.getString(R.string.retry)).performClick()
            waitForText(R.string.empty_saved_searches)
            assertEquals(emptyList<String>(), vm.savedSearches.value)
        } finally {
            compose.runOnIdle { container.release() }
            scope.cancel()
            ioScope.cancel()
            dataStoreFile.delete()
            if (previousCreds == null) credStore.clear() else credStore.save(previousCreds)
        }
    }

    @Test
    fun corruptOtherSiteGuestPreferencesDoNotGateActiveSiteRecovery() = runBlocking {
        val site = Site.E621
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStoreFile = File(context.cacheDir, "backup_session_guest_iso_${System.nanoTime()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = ioScope) { dataStoreFile }
        val settings = SettingsRepository(dataStore, ioScope)
        val credStore = CredentialStore(context, site)
        val previousCreds = credStore.loadForBackup()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val container = createContainer(site, credStore, settings, fakePreferencesNative(), scope)
        val live = LiveBackupStore(context, settings, appContainer::siteLibraries, appContainer.downloadCoordinator)
        val coordinator = BackupRestoreCoordinator(live)
        try {
            credStore.save(Credentials("alice", "alice-key", "1"))
            settings.setLocalPreferences(Site.BLEP, null, "{corrupt-json")
            settings.setSavedSearches(site, "id:1", listOf("kept"))

            val rechecked = coordinator.recheckSession(site)
            assertTrue(rechecked.credentialsReadable)
            assertEquals("alice", rechecked.credentials?.username)
            assertEquals(true, rechecked.safeOnly)
            assertEquals(listOf("kept"), rechecked.savedSearches)

            container.session.blockUnverifiedStorage(settings, credStore::loadForBackup)
            container.session.recheckSession()
            val ready = withTimeout(5_000) { container.session.preferences.state.first { it.filterReady } }
            assertFalse(ready.storageBlocked)
            assertEquals("alice", container.session.account.value.username)
        } finally {
            compose.runOnIdle { container.release() }
            scope.cancel()
            ioScope.cancel()
            dataStoreFile.delete()
            if (previousCreds == null) credStore.clear() else credStore.save(previousCreds)
        }
    }

    @Test
    fun failureBeforeCredentialWriteGatesOpenViewsAcrossCloseAndRecoversWithoutRepeatingRestore() = runBlocking {
        val site = Site.E621
        val settings = appContainer.settingsRepository
        val credStore = CredentialStore(context, site)
        val previousCreds = credStore.loadForBackup()
        val previousPrefs = context.getSharedPreferences("${site.id}_credentials", Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val container = createContainer(site, credStore, settings, fakePreferencesNative(), scope)
        val writes = AtomicInteger(0)
        val live = LiveBackupStore(context, settings, appContainer::siteLibraries, appContainer.downloadCoordinator)
        val tracking = object : BackupRestoreStore by live {
            override suspend fun replaceLibrary(
                category: RestoreCategory,
                before: BackupSiteSnapshot,
                after: BackupSiteSnapshot,
                mode: RestoreMode,
                onCommitted: () -> Unit,
            ) {
                writes.incrementAndGet()
                live.replaceLibrary(category, before, after, mode, onCommitted)
            }

            override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
                writes.incrementAndGet()
                live.saveCredentials(site, credentials, expected, onCommitted)
            }

            override suspend fun restorePreferences(
                settings: net.exyz.app.data.BackupSettings?,
                savedSearches: Map<Site, BackupSavedSearches>,
                includedSites: Set<Site>,
                expected: BackupRestoreBasis,
                onCommitted: () -> Unit,
            ) {
                writes.incrementAndGet()
                live.restorePreferences(settings, savedSearches, includedSites, expected, onCommitted)
            }
        }
        val coordinator = BackupRestoreCoordinator(tracking)
        val backupJson = run {
            val passphrase = "recovery-pass".toCharArray()
            try {
                encodeBackup(
                    BackupPayload(
                        123L,
                        BackupSnapshot(
                            sites = Site.entries.associateWith(::BackupSiteSnapshot),
                            accounts = mapOf(site to BackupAccount(site, "bob", "bob-key", "2")),
                        ),
                    ),
                    passphrase,
                )
            } finally {
                passphrase.fill('\u0000')
            }
        }
        val uri = Uri.parse("content://net.exyz.app.test/recovery.json")
        val docs = object : BackupDocuments {
            override suspend fun read(uri: Uri): String = backupJson
            override suspend fun write(uri: Uri, backup: String) = error("unused")
        }
        val flow = BackupRestoreViewModel(coordinator, docs) { result ->
            result.sites[site]?.let { restored ->
                container.session.reconcileAfterBackup(restored, coordinator::recheckSession)
            }
        }
        try {
            credStore.save(Credentials("alice", "alice-key", "1"))
            val savedData = checkNotNull(previousPrefs.getString("data", null))
            container.session.switchAccount(Credentials("alice", "alice-key", "1"))
            withTimeout(5_000) { container.session.preferences.state.first { it.ready } }
            assertTrue(previousPrefs.edit().putString("data", "corrupted-ciphertext").commit())

            compose.setContent {
                MaterialTheme {
                    val prefState by container.session.preferences.state.collectAsState()
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize()) {
                            if (prefState.storageBlocked) {
                                ReaderPreferenceGate(prefState, container.session::recheckSession) {}
                            } else {
                                Text("CONTENT_VISIBLE")
                            }
                            BackupRestoreDialogs(flow, chooseDocument = {}, openDocument = { flow.importDocument(uri) })
                            BackupRestoreFeedback(flow)
                        }
                    }
                }
            }
            compose.onNodeWithText("CONTENT_VISIBLE").assertIsDisplayed()
            compose.runOnIdle {
                flow.showImportPicker()
                flow.pickerLaunched()
                flow.importDocument(uri)
            }
            waitForText(R.string.backup_unlock)
            compose.runOnIdle {
                flow.unlock("recovery-pass".toCharArray())
            }
            waitForText(R.string.backup_restore_preview)
            waitForEnabled(R.string.backup_restore_action)
            compose.onNodeWithText(context.getString(R.string.backup_restore_action)).performClick()

            waitForText(R.string.backup_result_stopped)
            assertEquals(0, writes.get())
            assertEquals("corrupted-ciphertext", previousPrefs.getString("data", null))
            compose.onNodeWithText("CONTENT_VISIBLE").assertDoesNotExist()

            compose.onNodeWithText(context.getString(R.string.close)).performClick()
            waitForText(R.string.session_storage_unavailable)
            compose.onNodeWithText("CONTENT_VISIBLE").assertDoesNotExist()

            compose.onNodeWithText(context.getString(R.string.retry)).performClick()
            waitForText(R.string.session_storage_unavailable)
            assertEquals(0, writes.get())

            assertTrue(previousPrefs.edit().putString("data", savedData).commit())
            compose.onNodeWithText(context.getString(R.string.retry)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("CONTENT_VISIBLE").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("alice", container.session.account.value.username)
            assertTrue(container.session.isFilterPolicyReady())
            assertEquals(0, writes.get())
        } finally {
            compose.runOnIdle { container.release() }
            scope.cancel()
            if (previousCreds == null) credStore.clear() else credStore.save(previousCreds)
        }
    }

    private suspend fun prepareAccountBackup(
        site: Site,
        store: LiveBackupStore,
        account: BackupAccount,
        savedSearches: List<String>,
    ) = run {
        val passphrase = "recovery-pass".toCharArray()
        try {
            val sites = Site.entries.associateWith { entry ->
                val current = store.readLibrary(entry, includeHistory = false)
                if (entry == site) current.copy(savedSearches = savedSearches) else current
            }
            val raw = encodeBackup(
                BackupPayload(
                    123L,
                    BackupSnapshot(
                        sites = sites,
                        accounts = mapOf(site to account),
                    ),
                ),
                passphrase,
            )
            val coordinator = BackupRestoreCoordinator(store)
            coordinator.preview(coordinator.inspect(raw), passphrase)
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private fun createContainer(
        site: Site,
        credentialStore: CredentialStore,
        settings: SettingsRepository,
        native: NativeClient,
        scope: CoroutineScope,
    ) = SiteSessionContainer(
        site = site,
        credentialStore = credentialStore,
        libraries = appContainer.siteLibraries(site),
        galleryGateway = GalleryGateway(site, native),
        commentGateway = CommentGateway(site, native),
        preferencesGateway = PreferencesGateway(site, settings, native),
        offlineNotesRepository = OfflineNotesRepository(RoomOfflineNotesStore(appContainer.database.offlineNoteDao()), site),
        notesCache = NotesCache(),
        accountSession = GalleryAccountSession(),
        scope = scope,
    )

    private fun fakePreferencesNative() = NativeClient(object : NativeBridgeTransport {
        override fun request(
            requestId: Long,
            siteId: String,
            opJson: String,
            username: String,
            apiKey: String,
        ): String {
            val id = if (username == "bob") 2 else 1
            return """{"ok":{"id":$id,"name":"$username","enable_safe_mode":false,"blacklisted_tags":"$username-rule"}}"""
        }

        override fun cancel(requestId: Long) = Unit
    })

    private fun waitForText(id: Int) {
        val text = context.getString(id)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEnabled(id: Int) {
        val text = context.getString(id)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
