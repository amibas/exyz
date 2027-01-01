package net.exyz.app.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadLocationSettingsTest {
    private val locationKey = stringPreferencesKey("download_location")

    @Test
    fun freshInstallDefaultsToPrivateStorage() {
        assertEquals(DownloadLocation.PRIVATE, mutablePreferencesOf().readDownloadLocation())
        assertEquals(DownloadLocation.PRIVATE, DownloadPreferences().location)
    }

    @Test
    fun existingPublicStoragePreferencesArePreserved() {
        for (location in listOf(DownloadLocation.DOWNLOADS, DownloadLocation.PICTURES, DownloadLocation.MOVIES)) {
            val preferences = mutablePreferencesOf(locationKey to location.name)

            assertEquals(location, preferences.readDownloadLocation())
            assertEquals(location.name, preferences[locationKey])
        }
    }
}
