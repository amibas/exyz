package net.exyz.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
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
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.Site
import net.exyz.app.state.changedGalleryDisplayPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SettingsRepositoryTest {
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
