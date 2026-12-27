package net.exyz.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class SitePaletteTest {
    @Test fun hexagonHasReadableLightAndDarkVariants() = checkPalette(DemoTheme.E621)

    @Test fun bloodlustHasReadableLightAndDarkVariants() = checkPalette(DemoTheme.BLEP)

    @Test fun mintyHasReadableLightAndDarkVariants() = checkPalette(DemoTheme.FLOOFGENS)

    private fun checkPalette(theme: DemoTheme) {
        for (dark in listOf(false, true)) with(paletteFor(theme, dark)) {
            assertTrue("$theme surface brightness does not match dark=$dark", (surface.luminance() < 0.5f) == dark)
            val surfaces = listOf(surface, surfaceContainerLowest, surfaceContainerLow,
                surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)
            for (base in surfaces) {
                for (text in listOf(onSurface, onSurfaceVariant, primary, secondary, tertiary, error)) {
                    checkContrast(text, base)
                }
                checkContrast(outline, base, 3f)
            }
            checkContrast(onPrimaryFixed, primaryFixed)
            checkContrast(onPrimaryFixedVariant, primaryFixedDim)
            checkContrast(onSecondaryFixed, secondaryFixed)
            checkContrast(onSecondaryFixedVariant, secondaryFixedDim)
            checkContrast(onTertiaryFixed, tertiaryFixed)
            checkContrast(onTertiaryFixedVariant, tertiaryFixedDim)
            checkContrast(onPrimary, primary)
            checkContrast(onSecondary, secondary)
            checkContrast(onTertiary, tertiary)
            checkContrast(onError, error)
            checkContrast(onPrimaryContainer, primaryContainer)
            checkContrast(onSecondaryContainer, secondaryContainer)
            checkContrast(onTertiaryContainer, tertiaryContainer)
            checkContrast(onErrorContainer, errorContainer)
            checkContrast(onSurfaceVariant, surfaceVariant)
            checkContrast(inverseOnSurface, inverseSurface)
            checkContrast(inversePrimary, inverseSurface)
        }
    }

    private fun checkContrast(foreground: Color, background: Color, minimum: Float = 4.5f) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$foreground on $background: $ratio < $minimum", ratio >= minimum)
    }
}
