package net.exyz.app.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import net.exyz.app.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsingHistorySettingsTest {
    private val recordHistoryKey = booleanPreferencesKey("record_browsing_history")

    @Test
    fun defaultsToEnabled() {
        assertTrue(AppSettings().recordBrowsingHistory)
        assertTrue(mutablePreferencesOf().readRecordBrowsingHistory())
    }

    @Test
    fun storedValueRoundTrips() {
        assertFalse(mutablePreferencesOf(recordHistoryKey to false).readRecordBrowsingHistory())
        assertTrue(mutablePreferencesOf(recordHistoryKey to true).readRecordBrowsingHistory())

        val storage = mutablePreferencesOf()
        storage.writeAppSettings(AppSettings(recordBrowsingHistory = false))
        assertEquals(false, storage[recordHistoryKey])
        assertFalse(storage.toAppSettings().recordBrowsingHistory)
    }
}
