package net.exyz.app.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import net.exyz.app.model.AppSettings
import net.exyz.app.model.DownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSaveNotesSettingsTest {
    private val saveNotesKey = booleanPreferencesKey("download_save_notes")

    @Test
    fun defaultsToEnabled() {
        assertEquals(true, DownloadPreferences().saveNotes)
        assertEquals(true, AppSettings().downloadPreferences.saveNotes)
        assertEquals(true, mutablePreferencesOf().readDownloadSaveNotes())
    }

    @Test
    fun storedValueRoundTrips() {
        assertEquals(false, mutablePreferencesOf(saveNotesKey to false).readDownloadSaveNotes())
        assertEquals(true, mutablePreferencesOf(saveNotesKey to true).readDownloadSaveNotes())
    }

    @Test
    fun appSettingsWriteAndReadRoundTripSaveNotes() {
        val preferences = mutablePreferencesOf()
        val disabled = AppSettings().copy(
            downloadPreferences = DownloadPreferences(saveNotes = false),
        )
        preferences.writeAppSettings(disabled)
        assertEquals(false, preferences.toAppSettings().downloadPreferences.saveNotes)

        val enabled = disabled.copy(
            downloadPreferences = disabled.downloadPreferences.copy(saveNotes = true),
        )
        preferences.writeAppSettings(enabled)
        assertEquals(true, preferences.toAppSettings().downloadPreferences.saveNotes)
    }
}
