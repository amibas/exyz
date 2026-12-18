package net.exyz.app.ui

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutTest {
    @Test fun navigationRailStartsAtMediumWidth() {
        assertFalse(AdaptiveLayout(DpSize(599.dp, 480.dp)).useNavigationRail)
        assertTrue(AdaptiveLayout(DpSize(600.dp, 480.dp)).useNavigationRail)
    }

    @Test fun compactHeightKeepsBottomNavigationAndSinglePane() {
        val compact = AdaptiveLayout(DpSize(900.dp, 479.dp))
        assertFalse(compact.useNavigationRail)
        assertFalse(compact.useArtworkTwoPaneLayout)
        assertFalse(compact.usesTwoPaneLayout(800.dp))

        val medium = AdaptiveLayout(DpSize(900.dp, 480.dp))
        assertTrue(medium.useNavigationRail)
        assertTrue(medium.useArtworkTwoPaneLayout)
        assertTrue(medium.usesTwoPaneLayout(800.dp))
    }

    @Test fun portraitAndSquareWindowsUseBottomNavigationAndSinglePane() {
        for (height in listOf(800.dp, 1280.dp)) {
            val layout = AdaptiveLayout(DpSize(800.dp, height))
            assertFalse(layout.useNavigationRail)
            assertFalse(layout.useArtworkTwoPaneLayout)
            assertFalse(layout.usesTwoPaneLayout(800.dp))
        }
    }

    @Test fun artworkUsesWindowWidthAndSearchUsesContentWidth() {
        val narrow = AdaptiveLayout(DpSize(719.dp, 500.dp))
        val wide = AdaptiveLayout(DpSize(720.dp, 500.dp))
        assertFalse(narrow.useArtworkTwoPaneLayout)
        assertTrue(wide.useArtworkTwoPaneLayout)

        val searchLayout = AdaptiveLayout(DpSize(840.dp, 600.dp))
        assertFalse(searchLayout.usesTwoPaneLayout(719.dp))
        assertTrue(searchLayout.usesTwoPaneLayout(720.dp))
    }
}
