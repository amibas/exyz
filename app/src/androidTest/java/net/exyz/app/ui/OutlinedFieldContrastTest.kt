package net.exyz.app.ui

import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.state.DownloadFilter
import net.exyz.app.ui.gallery.BookmarkFolderPicker
import net.exyz.app.ui.search.DownloadSearch
import net.exyz.app.ui.theme.DemoTheme
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector

class OutlinedFieldContrastTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val failures = ErrorCollector()

    @Test fun downloadsPlaceholderAndOutline() {
        checkThemes("Downloads") {
            Surface { Column { DownloadSearch(DownloadFilter()) {} } }
        }
    }

    @Test fun newFolderLabelAndOutline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        checkThemes("New folder", open = {
            compose.onNodeWithText(context.getString(R.string.bookmark_new_folder)).performClick()
        }) {
            BookmarkFolderPicker(
                folders = emptyList(), title = "Folders", dismiss = {},
                createFolder = { error("Unexpected save") }, choose = { false },
            )
        }
    }

    private fun checkThemes(screen: String, open: () -> Unit = {}, content: @Composable () -> Unit) {
        val modes = listOf(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
        val cases = DemoTheme.entries.flatMap { theme -> modes.map { theme to it } }
        var current by mutableStateOf(cases.first())
        compose.setContent {
            ExyzTheme(demoTheme = current.first.name, themeMode = current.second, content = content)
        }
        open()
        val backgrounds = mutableSetOf<Color>()
        for (case in cases) {
            compose.runOnIdle { current = case }
            val field = compose.onNode(hasSetTextAction()).assertIsDisplayed().assertIsNotFocused()
            val pixels = field.captureToImage().toPixelMap()
            val w = pixels.width
            val h = pixels.height
            // The clear inset beside the straight left edge precedes both the icon and label.
            val background = pixels[w / 40, h / 2]
            backgrounds += background
            fun contrast(color: Color): Float {
                val a = color.luminance()
                val b = background.luminance()
                return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            }
            // Sample solid stroke and glyph cores, excluding antialiased fringes. The inner
            // rectangle skips the leading search icon, rounded ends and supporting space.
            val outline = (0 until w / 40).maxOf { x -> contrast(pixels[x, h / 2]) }
            val text = (h / 4 until h * 2 / 3).maxOf { y ->
                (w / 5 until w * 4 / 5).maxOf { x -> contrast(pixels[x, y]) }
            }
            val detail = "$screen $case ${w}x$h background=$background outline=$outline text=$text"
            Log.i("FieldContrast", detail)
            if (outline < 3f) failures.addError(AssertionError("Outline below 3:1. $detail"))
            if (text < 4.5f) failures.addError(AssertionError("Text below 4.5:1. $detail"))
        }
        check(backgrounds.size == cases.size) { "$screen captured only ${backgrounds.size} distinct backgrounds" }
    }
}
