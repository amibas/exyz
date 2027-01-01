package net.exyz.app.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import net.exyz.app.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowNotesSettingsTest {
    private val showNotesKey = booleanPreferencesKey("show_notes")

    @Test
    fun defaultsToEnabled() {
        assertEquals(true, AppSettings().showNotes)
        assertEquals(true, mutablePreferencesOf().readShowNotes())
    }

    @Test
    fun storedValueRoundTrips() {
        assertEquals(false, mutablePreferencesOf(showNotesKey to false).readShowNotes())
        assertEquals(true, mutablePreferencesOf(showNotesKey to true).readShowNotes())
    }
}
