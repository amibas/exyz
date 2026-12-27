package net.exyz.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPathsTest {
    @Test
    fun floofgensUsesSiteScopedSingleAndPoolPaths() {
        assertEquals("singles/floofgens_119.jpg", DownloadPaths.singlePlan("floofgens", 119, null, "jpg").relativePath)
        val pool = DownloadPaths.poolPlan("floofgens", 119, null, "jpg", 48, "Forest", 1, 3)
        assertEquals("pools/floofgens_48_Forest/001_floofgens_119.jpg", pool.relativePath)
    }

    @Test
    fun singlesUseTheSinglesFolderWithoutTheLegacyPrefix() {
        val withArtist = DownloadPaths.singlePlan("e621", 119, "Artist Name", "jpg")
        assertEquals("e621_119_artist_name.jpg", withArtist.filename)
        assertEquals("singles/e621_119_artist_name.jpg", withArtist.relativePath)
        assertFalse(withArtist.filename.startsWith("exyz_"))

        val withoutArtist = DownloadPaths.singlePlan("blep", 7, null, "png")
        assertEquals("blep_7.png", withoutArtist.filename)
        assertEquals("singles/blep_7.png", withoutArtist.relativePath)
    }

    @Test
    fun poolsUseDedicatedFoldersAndOneBasedPaddedPageIndices() {
        val plan = DownloadPaths.poolPlan(
            site = "e621",
            postId = 119,
            artist = "Artist Name",
            ext = "jpg",
            poolId = 48,
            poolName = "Forest Walk",
            index = 1,
            indexWidth = DownloadPaths.indexWidth(15),
        )
        assertEquals("001_e621_119_artist_name.jpg", plan.filename)
        assertEquals("pools/e621_48_Forest_Walk/001_e621_119_artist_name.jpg", plan.relativePath)
    }

    @Test
    fun poolIndexWidthGrowsForLargePools() {
        assertEquals(3, DownloadPaths.indexWidth(1))
        assertEquals(3, DownloadPaths.indexWidth(999))
        assertEquals(4, DownloadPaths.indexWidth(1000))
        assertEquals(5, DownloadPaths.indexWidth(12000))
        assertEquals("0001", DownloadPaths.paddedIndex(1, DownloadPaths.indexWidth(1000)))
        assertEquals("001", DownloadPaths.paddedIndex(1, DownloadPaths.indexWidth(15)))
        assertEquals("001", DownloadPaths.paddedIndex(0, 3))
    }

    @Test
    fun poolNamesKeepSafeUnicodeAndCollapseFilesystemSeparators() {
        assertEquals("森林_散步", DownloadPaths.sanitizePoolName("  森林 / 散步??  "))
        assertEquals("e621_5_森林_散步", DownloadPaths.poolFolder("e621", 5, "森林 / 散步??"))
        assertEquals("a_b_c_d_e_f_g_h_i_j", DownloadPaths.sanitizePoolName("a<b>c:d\"e/f\\g|h?i*j"))
        assertEquals("Forest_Walk", DownloadPaths.sanitizePoolName("Forest   Walk"))
    }

    @Test
    fun emptySanitizedPoolNamesFallBackToSiteAndPoolId() {
        assertEquals("", DownloadPaths.sanitizePoolName(null))
        assertEquals("", DownloadPaths.sanitizePoolName("   "))
        assertEquals("", DownloadPaths.sanitizePoolName("??///"))
        assertEquals("e621_48", DownloadPaths.poolFolder("e621", 48, "??///"))
        assertEquals("e621_48", DownloadPaths.poolFolder("e621", 48, null))
    }

    @Test
    fun poolNamesAreLengthBounded() {
        val sanitized = DownloadPaths.sanitizePoolName("Forest ".repeat(100))
        assertTrue(sanitized.length <= 40)
        assertTrue(sanitized.isNotBlank())
        assertFalse(sanitized.contains(" "))
        assertFalse(sanitized.contains("/"))
    }
}
