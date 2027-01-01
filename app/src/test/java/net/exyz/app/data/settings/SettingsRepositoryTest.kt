package net.exyz.app.data

import androidx.appcompat.app.AppCompatDelegate
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.changedGalleryDisplayPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SettingsRepositoryTest {
    @Test
    fun appearanceChangesSurviveReopeningAfterBlurChange() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryPreferencesDataStore()
            val repo = SettingsRepository(store, scope)
            repo.setThemeMode(AppCompatDelegate.MODE_NIGHT_NO)
            repo.setDemoTheme("AURORA")
            repo.setShowBottomBar(false)
            repo.setBottomBarShowLabels(false)
            repo.setPredictiveBackAnimation(false)
            repo.setCornerRadiusScale(.5f)
            repo.setBottomBarBlur(true)
            withTimeout(5_000) {
                repo.settings.first {
                    it.themeMode == AppCompatDelegate.MODE_NIGHT_NO && it.demoTheme == "AURORA" &&
                        !it.showBottomBar && !it.bottomBarShowLabels && !it.predictiveBackAnimation &&
                        it.cornerRadiusScale == .5f && it.bottomBarBlur
                }
            }
            val restored = SettingsRepository(store, scope).currentSettings()
            assertEquals(AppCompatDelegate.MODE_NIGHT_NO, restored.themeMode)
            assertEquals("AURORA", restored.demoTheme)
            assertFalse(restored.showBottomBar)
            assertFalse(restored.bottomBarShowLabels)
            assertFalse(restored.predictiveBackAnimation)
            assertEquals(.5f, restored.cornerRadiusScale, 0f)
            assertTrue(restored.bottomBarBlur)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun predictiveBackAnimationDefaultsOnAndSurvivesReopening() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryPreferencesDataStore()
            val repo = SettingsRepository(store, scope)
            assertTrue(repo.currentSettings().predictiveBackAnimation)
            repo.setPredictiveBackAnimation(false)
            withTimeout(5_000) { repo.settings.first { !it.predictiveBackAnimation } }
            assertFalse(SettingsRepository(store, scope).currentSettings().predictiveBackAnimation)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun corruptGuestPreferencesOnOtherSiteDoNotBlockSafeOnlyOrSessionSettings() = runBlocking {
        val fakeStore = InMemoryPreferencesDataStore(
            emptyPreferences().toMutablePreferences().apply {
                this[stringPreferencesKey("active_site")] = Site.BLEP.id
                this[booleanPreferencesKey("safe_only:${Site.E621.id}")] = false
                this[stringPreferencesKey("local_preferences:${Site.BLEP.id}:")] = "{not-json"
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            assertTrue(runCatching { repo.readBackupSettings() }.isFailure)
            assertFalse(repo.readSafeOnly(Site.E621))
            assertTrue(repo.readSafeOnly(Site.BLEP))
            val session = repo.readSessionSettings()
            assertEquals(Site.BLEP, session.activeSite)
            assertFalse(session.siteContent.getValue(Site.E621).safeOnly)
            assertTrue(session.guestPreferences.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateStateSurvivesRepositoryRecreationAndPortableSettingsRestore() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryPreferencesDataStore()
            val repo = SettingsRepository(store, scope)
            assertFalse(repo.currentSettings().checkUpdatesOnStartup)
            val local = UpdateCheckState(
                skippedUpdateVersion = "v1.0.0",
                lastUpdateCheckAtMillis = 1_800_000_000_000L,
                lastUpdateEtag = "W/\"release\"",
                cachedUpdateReleaseJson = "{\"tag\":\"v1.0.0\"}",
                updateRateLimitResetAtMillis = 1_800_000_060_000L,
            )
            repo.editUpdateCheckState { local }
            val reopened = SettingsRepository(store, scope)
            reopened.restoreBackupPreferences(
                repo.readBackupSettings().copy(checkUpdatesOnStartup = true), emptyMap(), Site.entries.toSet(),
            )
            assertTrue(reopened.readBackupSettings().checkUpdatesOnStartup)
            assertEquals(local, reopened.readUpdateCheckState())
            reopened.editUpdateCheckState { it.copy(skippedUpdateVersion = null) }
            assertEquals(local.copy(skippedUpdateVersion = null), repo.readUpdateCheckState())
        } finally {
            scope.cancel()
        }
    }
    @Test
    fun sameAccountKeepsIndependentSavedSearchesAcrossSites() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(InMemoryPreferencesDataStore(), scope)
            for (site in Site.entries) repo.setSavedSearches(site, "id:42", listOf(site.id))
            for (site in Site.entries) assertEquals(listOf(site.id), repo.savedSearches(site, "id:42"))
        } finally {
            scope.cancel()
        }
    }
    @Test
    fun startsLoadingThenTransitionsToReadyAndCurrentSettingsSuspends() = runBlocking {
        val gate = CompletableDeferred<Preferences>()
        val initial = emptyPreferences().toMutablePreferences().apply {
            this[stringPreferencesKey("active_site")] = Site.BLEP.id
        }
        val fakeStore = DeferredPreferencesDataStore(gate)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            assertEquals(SettingsLoadState.Loading, repo.settingsState.value)

            val pendingCurrent = async { repo.currentSettings() }
            assertFalse(pendingCurrent.isCompleted)

            gate.complete(initial)
            val resolved = withTimeout(2_000) { pendingCurrent.await() }
            assertEquals(Site.BLEP, resolved.activeSite)
            assertEquals(SettingsLoadState.Ready(resolved), repo.settingsState.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun readDownloadPreferencesPropagatesIoExceptionOnUnreadableDataStore() {
        val failingStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw IOException("disk unreadable")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                throw IOException("disk unreadable")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(dataStore = failingStore, scope = scope)
            assertThrows(IOException::class.java) {
                runBlocking { repo.readDownloadPreferences() }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun ioExceptionFallsBackToDefaultReadyAndLogsError() = runBlocking {
        var reportedError: IOException? = null
        val failingStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw IOException("disk unreadable")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                throw IOException("disk unreadable")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(
                dataStore = failingStore,
                scope = scope,
                onReadError = { reportedError = it },
            )
            val resolved = withTimeout(2_000) { repo.currentSettings() }
            assertEquals(emptyPreferences().toAppSettings(), resolved)
            assertEquals("disk unreadable", reportedError?.message)
            assertTrue(repo.settingsState.value is SettingsLoadState.Ready)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun editsSerializeThroughDataStoreWithoutClobbering() = runBlocking {
        val fakeStore = InMemoryPreferencesDataStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            withTimeout(2_000) { repo.currentSettings() }

            repo.edit { it.copy(showNotes = false) }
            repo.edit { it.copy(bottomBarBlur = false) }
            repo.edit { it.copy(cornerRadiusScale = 1.25f) }

            val updated = withTimeout(2_000) {
                repo.settingsState
                    .filterIsInstance<SettingsLoadState.Ready>()
                    .first { !it.settings.showNotes && !it.settings.bottomBarBlur && it.settings.cornerRadiusScale == 1.25f }
                    .settings
            }
            assertFalse(updated.showNotes)
            assertFalse(updated.bottomBarBlur)
            assertEquals(1.25f, updated.cornerRadiusScale, 0f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backupRestorePropagatesReactivelyAndDiffsPaginationChanges() = runBlocking {
        val fakeStore = InMemoryPreferencesDataStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            val before = withTimeout(2_000) { repo.currentSettings() }
            val beforeDisplay = GalleryDisplayState(before.galleryDisplay, before.galleryPageDisplays)

            val restoredGallery = before.galleryDisplay.copy(pageSize = 40, paginated = true)
            val backup = BackupSettings.fromAppSettings(
                before.copy(galleryDisplay = restoredGallery, activeSite = Site.BLEP),
                guestPreferences = emptyMap(),
            )
            repo.restoreBackupPreferences(
                backup = backup,
                savedSearches = emptyMap(),
                includedSites = setOf(Site.DEFAULT, Site.BLEP),
            )

            val after = withTimeout(2_000) {
                repo.settingsState
                    .filterIsInstance<SettingsLoadState.Ready>()
                    .first { it.settings.galleryDisplay.pageSize == 40 && it.settings.activeSite == Site.BLEP }
                    .settings
            }
            val afterDisplay = GalleryDisplayState(after.galleryDisplay, after.galleryPageDisplays)
            val changed = changedGalleryDisplayPages(beforeDisplay, afterDisplay)
            assertTrue(GalleryPage.BROWSE in changed)
            assertTrue(GalleryPage.SEARCH in changed)
            assertTrue(GalleryPage.SUBSCRIPTIONS in changed)
            assertTrue(GalleryPage.FAVORITES in changed)

            // Custom override on BROWSE should isolate changes to that page only.
            val customOnly = afterDisplay.copy(
                pages = mapOf(
                    GalleryPage.BROWSE to GalleryPageDisplay(
                        useGlobal = false,
                        custom = GalleryDisplaySettings(pageSize = 20, paginated = false),
                    )
                )
            )
            assertEquals(setOf(GalleryPage.BROWSE), changedGalleryDisplayPages(afterDisplay, customOnly))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun restoreBackupPreferencesGuardDetectsDownloadGuestSearchAndLocalScopeChanges() = runBlocking {
        val fakeStore = InMemoryPreferencesDataStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            val site = Site.E621
            val omitted = Site.FLOOFGENS
            val initial = repo.readBackupSettings().normalized()
            repo.setSavedSearches(site, null, listOf("guest-1"))
            repo.setSavedSearches(site, "id:42", listOf("acct-1"))
            val siteBasis = BackupSiteRestoreBasis(
                site = site,
                unreadableLibrary = emptySet(),
                library = BackupSiteSnapshot(site),
                desiredLibrary = BackupSiteSnapshot(site),
                credentialsReadable = true,
                localAccount = null,
                localScope = null,
                targetAccount = BackupAccount(site, "bob", "k", "42"),
                targetScope = "id:42",
                localSavedSearchesReadable = true,
                localSavedSearches = listOf("guest-1"),
                targetSavedSearchesReadable = true,
                targetSavedSearches = listOf("acct-1"),
                desiredSavedSearches = listOf("guest-1", "acct-1", "backup"),
            )
            val basis = BackupRestoreBasis(
                mode = RestoreMode.MERGE,
                sites = mapOf(site to siteBasis),
                settingsReadable = true,
                settings = initial,
            )
            val incoming = initial.copy(
                showNotes = false,
                siteContent = mapOf(site to SiteContentSettings(safeOnly = true)),
                guestPreferences = mapOf(site to SitePreferences(blocked = "restored")),
            )
            val searches = mapOf(site to BackupSavedSearches("id:42", listOf("guest-1", "acct-1", "backup")))

            // Omitted site content change does not conflict.
            repo.edit { it.copy(siteContent = mapOf(omitted to SiteContentSettings(safeOnly = false))) }
            withTimeout(2_000) {
                repo.settingsState.filterIsInstance<SettingsLoadState.Ready>()
                    .first { it.settings.contentFor(omitted).safeOnly.not() }
            }

            // Concurrent download preference edit conflicts.
            repo.saveDownloadPreferences(DownloadPreferences(wifiOnly = !initial.download.wifiOnly))
            assertThrows(RestoreConflict::class.java) {
                runBlocking { repo.restoreBackupPreferences(incoming, searches, setOf(site), basis) }
            }
            val afterDownload = basis.copy(settings = repo.readBackupSettings().normalized())

            // Concurrent guest preference edit conflicts.
            repo.setLocalPreferences(site, null, """{"blacklisted_tags":"local"}""")
            assertThrows(RestoreConflict::class.java) {
                runBlocking { repo.restoreBackupPreferences(incoming, searches, setOf(site), afterDownload) }
            }
            val afterGuest = afterDownload.copy(settings = repo.readBackupSettings().normalized())

            // Concurrent localScope saved search edit in Merge conflicts.
            repo.setSavedSearches(site, null, listOf("guest-1", "guest-2"))
            assertThrows(RestoreConflict::class.java) {
                runBlocking { repo.restoreBackupPreferences(incoming, searches, setOf(site), afterGuest) }
            }
            val afterLocalSearch = afterGuest.copy(
                sites = mapOf(site to siteBasis.copy(localSavedSearches = listOf("guest-1", "guest-2"))),
            )

            // Matching updated basis commits cleanly and leaves omitted site content intact.
            repo.restoreBackupPreferences(incoming, searches, setOf(site), afterLocalSearch)
            assertFalse(repo.readBackupSettings().showNotes)
            assertEquals("restored", repo.readBackupSettings().guestPreferences[site]?.blocked)
            assertFalse(repo.readBackupSettings().siteContent.getValue(omitted).safeOnly)
            assertEquals(listOf("guest-1", "acct-1", "backup"), repo.savedSearches(site, "id:42"))

            // Malformed saved search JSON cannot satisfy guard silently.
            fakeStore.updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stringPreferencesKey("saved_searches:${site.id}:id:42")] = "{bad-json"
                }
            }
            val malformed = runCatching {
                repo.restoreBackupPreferences(
                    backup = null,
                    savedSearches = searches,
                    includedSites = setOf(site),
                    expected = afterLocalSearch.copy(
                        sites = mapOf(site to siteBasis.copy(targetSavedSearches = emptyList())),
                    ),
                )
            }.exceptionOrNull()
            assertTrue(malformed != null && malformed !is RestoreConflict)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun restoreBackupPreferencesGuardReverifiesUnwrittenSettingsAndMatchingSites() = runBlocking {
        val fakeStore = InMemoryPreferencesDataStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = SettingsRepository(fakeStore, scope)
            val site = Site.E621
            val other = Site.BLEP
            val omitted = Site.FLOOFGENS
            val initial = repo.readBackupSettings().normalized()
            repo.setSavedSearches(site, null, listOf("local"))
            repo.setSavedSearches(other, null, listOf("matching"))
            fakeStore.updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stringPreferencesKey("local_preferences:${omitted.id}:")] = "{bad-json"
                }
            }
            fun siteBasis(target: Site, queries: List<String>) = BackupSiteRestoreBasis(
                site = target,
                unreadableLibrary = emptySet(),
                library = BackupSiteSnapshot(target),
                desiredLibrary = BackupSiteSnapshot(target),
                credentialsReadable = true,
                localAccount = null,
                localScope = null,
                targetAccount = null,
                targetScope = null,
                localSavedSearchesReadable = true,
                localSavedSearches = queries,
                targetSavedSearchesReadable = true,
                targetSavedSearches = queries,
                desiredSavedSearches = queries,
            )
            val basis = BackupRestoreBasis(
                mode = RestoreMode.REPLACE,
                sites = mapOf(
                    site to siteBasis(site, listOf("local")),
                    other to siteBasis(other, listOf("matching")),
                ),
                settingsReadable = true,
                settings = initial,
                verifySettings = initial,
                verifySearchSites = setOf(site, other),
            )
            val writeOnlySite = mapOf(site to BackupSavedSearches(null, listOf("incoming")))

            // Same-count edit on an unwritten matching site must stop the transaction.
            repo.setSavedSearches(other, null, listOf("edited"))
            assertThrows(RestoreConflict::class.java) {
                runBlocking { repo.restoreBackupPreferences(null, writeOnlySite, setOf(site, other), basis) }
            }
            assertEquals(listOf("local"), repo.savedSearches(site, null))

            val afterOther = basis.copy(sites = basis.sites + (other to siteBasis(other, listOf("edited"))))
            // Concurrent edit on unwritten matching settings must stop the transaction.
            repo.saveDownloadPreferences(initial.download.copy(wifiOnly = !initial.download.wifiOnly))
            assertThrows(RestoreConflict::class.java) {
                runBlocking { repo.restoreBackupPreferences(null, writeOnlySite, setOf(site, other), afterOther) }
            }
            assertEquals(listOf("local"), repo.savedSearches(site, null))

            // Once basis matches, only the written site commits; unwritten settings/other stay untouched,
            // and corrupt guest preferences on an omitted site do not block the guard.
            val currentDownload = repo.readDownloadPreferences()
            val afterSettings = afterOther.copy(settings = initial.copy(download = currentDownload))
            repo.restoreBackupPreferences(null, writeOnlySite, setOf(site, other), afterSettings)
            assertEquals(listOf("incoming"), repo.savedSearches(site, null))
            assertEquals(listOf("edited"), repo.savedSearches(other, null))
            assertEquals(currentDownload, repo.readDownloadPreferences())
        } finally {
            scope.cancel()
        }
    }

    private class DeferredPreferencesDataStore(
        private val gate: CompletableDeferred<Preferences>,
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences?>(null)
        private val mutex = Mutex()

        override val data: Flow<Preferences> = flow {
            val loaded = gate.await()
            state.value = loaded
            emit(loaded)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val next = transform(state.value ?: gate.await())
                state.value = next
                next
            }
    }

    private class InMemoryPreferencesDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val mutex = Mutex()

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val next = transform(state.value)
                state.value = next
                next
            }
    }
}