package net.exyz.app.data

import net.exyz.app.model.DownloadLocation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsPermissionTest {
    @Test
    fun privateStorageNeverRequiresLegacyStoragePermission() {
        for (sdk in listOf(26, 28, 29, 35)) {
            assertFalse(requiresLegacyStoragePermission(DownloadLocation.PRIVATE, sdk) {
                error("Private Storage must skip the legacy permission check")
            })
        }
    }

    @Test
    fun publicStorageRequiresLegacyPermissionOnApi28AndBelowUntilGranted() {
        for (location in listOf(DownloadLocation.DOWNLOADS, DownloadLocation.PICTURES, DownloadLocation.MOVIES)) {
            assertTrue(requiresLegacyStoragePermission(location, sdkInt = 28) { false })
            assertFalse(requiresLegacyStoragePermission(location, sdkInt = 28) { true })
            assertFalse(requiresLegacyStoragePermission(location, sdkInt = 29) { false })
        }
    }
}
