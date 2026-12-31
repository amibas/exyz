package net.exyz.app.ui

import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.state.DownloadFilter
import net.exyz.app.ui.gallery.BookmarkFolderPicker
import net.exyz.app.ui.search.DownloadSearch
import net.exyz.app.ui.theme.DemoTheme
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import kotlin.math.roundToInt

class OutlinedFieldContrastTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val failures = ErrorCollector()

    @Test fun downloadsPlaceholderAndOutline() {
        checkThemes(R.string.search_downloads, dialog = false) {
            // Match GalleryPageScaffold and DownloadsRoute, including the default scaffold background.
            Scaffold { padding -> Column(Modifier.padding(padding)) { DownloadSearch(DownloadFilter()) {} } }
        }
    }

    @Test fun newFolderLabelAndOutline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        checkThemes(R.string.bookmark_folder_name, dialog = true, open = {
            compose.onNodeWithText(context.getString(R.string.bookmark_new_folder)).performClick()
        }) {
            BookmarkFolderPicker(
                folders = emptyList(), title = "Folders", dismiss = {},
                createFolder = { error("Unexpected save") }, choose = { false },
            )
        }
    }

    private fun checkThemes(label: Int, dialog: Boolean, open: () -> Unit = {}, content: @Composable () -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val text = context.getString(label)
        val dp = context.resources.displayMetrics.density
        val modes = listOf(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
        val cases = DemoTheme.entries.flatMap { theme -> modes.map { theme to it } }
        var current by mutableStateOf(cases.first())
        compose.setContent {
            ExyzTheme(demoTheme = current.first.name, themeMode = current.second, content = content)
        }
        open()
        for (case in cases) {
            compose.runOnIdle { current = case }
            val field = compose.onNode(hasSetTextAction()).assertIsDisplayed().assertIsNotFocused()
            val bounds = field.fetchSemanticsNode().boundsInRoot
            val labelBounds = compose.onNodeWithText(text, useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            // Capture the surrounding window too. A field-only crop loses the outer background.
            val window = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            val origin = window.fetchSemanticsNode().boundsInRoot.topLeft
            val pixels = window.captureToImage().toPixelMap()
            val left = (bounds.left - origin.x).roundToInt()
            val right = (bounds.right - origin.x).roundToInt() - 1
            val mid = (labelBounds.center.y - origin.y).roundToInt()
            val detail = "$text $case ${pixels.width}x${pixels.height}"

            // At label height both sides are straight. Sample the centre of the 1 dp
            // unfocused stroke, with independent inside and outside comparisons per row.
            val inset = (3 * dp).roundToInt()
            for ((edge, inward) in listOf(left to 1, right to -1)) {
                val x = edge + inward * (dp / 2).toInt()
                val rows = mid - 2..mid + 2
                for (direction in listOf(-1, 1)) {
                    val bgX = edge + direction * inward * inset
                    val ratio = rows.minOf { y -> contrast(pixels[x, y], pixels[bgX, y]) }
                    val sample = "$detail stroke x=$x y=$mid background x=$bgX contrast=$ratio"
                    Log.i("FieldContrast", sample)
                    if (ratio < 3f) failures.addError(AssertionError("Outline below 3:1. $sample"))
                }
            }

            // Only inspect the actual Text node. Flat 2x2 ink patches exclude antialiased
            // fringes. Check the weakest core against the clear field inset on its row.
            var cores = 0
            var weakest = Float.POSITIVE_INFINITY
            val start = (labelBounds.left - origin.x).roundToInt()
            val end = (labelBounds.right - origin.x).roundToInt()
            val top = (labelBounds.top - origin.y).roundToInt()
            val bottom = (labelBounds.bottom - origin.y).roundToInt()
            for (y in top until bottom - 1) {
                val background = pixels[start - inset, y]
                for (x in start until end - 1) {
                    val ink = pixels[x, y]
                    if (ink == background || ink != pixels[x + 1, y] ||
                        ink != pixels[x, y + 1] || ink != pixels[x + 1, y + 1]) continue
                    cores++
                    weakest = minOf(weakest, contrast(ink, background))
                }
            }
            Log.i("FieldContrast", "$detail glyph cores=$cores contrast=$weakest")
            if (cores == 0) failures.addError(AssertionError("No glyph cores. $detail"))
            if (weakest < 4.5f) failures.addError(AssertionError("Text below 4.5:1 ($weakest). $detail"))
        }
    }

    private fun contrast(ink: Color, background: Color): Float {
        val a = ink.luminance()
        val b = background.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
}
