package net.exyz.app.ui.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.FavoriteFilter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibrarySearchTest {
    @get:Rule val compose = createComposeRule()

    private fun label(id: Int) = compose.onNodeWithText(
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id),
    )

    @Test fun safeFavoritesCanCombineSearchWithFormatAndReset() {
        var filter by mutableStateOf(FavoriteFilter())
        compose.setContent {
            MaterialTheme { Column(Modifier.fillMaxSize()) { FavoriteSearch(Site.BLEP, true, filter) { filter = it } } }
        }
        label(R.string.advanced_rating).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("fox")
        label(R.string.advanced_type).performClick()
        label(R.string.advanced_type_png).performClick()
        compose.runOnIdle { assertEquals("fav:!9 fox type:png rating:s", filter.searchTags(Site.BLEP, "a", "9", true)) }
        label(R.string.library_reset).performClick()
        compose.runOnIdle { assertFalse(filter.active) }
        label(R.string.advanced_type).assertIsDisplayed()
    }

    @Test fun clearingDownloadTextPreservesSelectedStateUntilReset() {
        var filter by mutableStateOf(DownloadFilter())
        compose.setContent { MaterialTheme { Column(Modifier.fillMaxSize()) { DownloadSearch(filter) { filter = it } } } }
        label(R.string.download_status).performClick()
        compose.waitForIdle()
        label(R.string.download_section_failed).performClick()
        compose.runOnIdle { assertEquals(net.exyz.app.data.DownloadState.FAILED, filter.state) }
        compose.onNode(hasSetTextAction()).performTextInput("#412")
        compose.onNodeWithContentDescription(InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.clear_search)).performClick()
        label(R.string.download_section_failed).assertIsDisplayed()
        compose.runOnIdle { assertTrue(filter.query.isEmpty()) }
        label(R.string.library_reset).performClick()
        label(R.string.download_status).assertIsDisplayed()
    }
}
