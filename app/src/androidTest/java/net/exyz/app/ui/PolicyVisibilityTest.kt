package net.exyz.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PolicyVisibilityTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val note = context.getString(R.string.note_item, 65)
    private val close = context.getString(R.string.close_image_viewer)
    private val view = hasText(context.getString(R.string.download_view)) and hasAnyAncestor(isPopup())

    private fun menu() = compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()

    private fun waitForText(text: String) = compose.onNodeWithText(text).also {
        compose.waitUntil(8000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun localEditsLeaveSearchIntactAndDismissCoveredFullscreenNote() {
        PoolGalleryFixture().use { gallery ->
            compose.setContent { gallery.Show(AppRoute.Search("comic")) }
            waitForText("#65").assertIsDisplayed()
            compose.runOnIdle {
                gallery.requests.clear()
                gallery.setFilter("comic_page")
            }
            waitForText("#66").assertIsDisplayed()
            compose.onNodeWithText("#65").assertDoesNotExist()
            compose.runOnIdle { gallery.setFilter("comic_page", blockAuthors = true) }
            compose.onNodeWithText("#66").assertIsDisplayed()
            compose.runOnIdle { gallery.setFilter() }
            waitForText("#65").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
            waitForText(context.getString(R.string.view_original)).performScrollTo().performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note).performClick()
            compose.onNodeWithText("Live translation").assertIsDisplayed()
            compose.runOnIdle { gallery.setFilter("comic_page") }
            waitForText(context.getString(R.string.filtered_post)).assertIsDisplayed()
            compose.onNodeWithContentDescription(close).assertDoesNotExist()
            compose.onNodeWithContentDescription(note).assertDoesNotExist()
            compose.onNodeWithText("Live translation").assertDoesNotExist()
            compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
            waitForText("#66").assertIsDisplayed()
            compose.onNodeWithText("#65").assertDoesNotExist()
            compose.runOnIdle { gallery.setFilter() }
            waitForText("#65").assertIsDisplayed()
            assertTrue(gallery.requests.toString(), gallery.requests.none { "\"search\"" in it || "\"pools\"" in it })
        }
    }

    @Test fun hidingMostOfAPoolBatchDoesNotLoadAnotherOne() {
        PoolGalleryFixture().use { gallery ->
            gallery.orderReady.complete(Unit)
            compose.setContent { gallery.Show(AppRoute.PoolDetail(42)) }
            waitForText("#2").assertIsDisplayed()
            compose.runOnIdle {
                gallery.requests.clear()
                gallery.setFilter("id:2..100")
            }
            compose.onNodeWithText("#1").assertIsDisplayed()
            compose.onNodeWithText("#2").assertDoesNotExist()
            compose.runOnIdle { gallery.setFilter() }
            waitForText("#2").assertIsDisplayed()
            assertTrue(gallery.requests.toString(), gallery.requests.isEmpty())
        }
    }

    @Test fun browserCoversHideAndReturnFromLocalCandidates() {
        PoolGalleryFixture().use { gallery ->
            compose.setContent { gallery.Show(AppRoute.Pools) }
            val cover = context.getString(R.string.pools_cover_description, "Online chapter")
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(cover).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                gallery.requests.clear()
                gallery.setFilter("rating:s", blockAuthors = true)
            }
            compose.onNodeWithContentDescription(cover).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.pools_cover_placeholder)).assertIsDisplayed()
            compose.runOnIdle { gallery.setFilter() }
            compose.onNodeWithContentDescription(cover).assertIsDisplayed()
            assertTrue(gallery.requests.toString(), gallery.requests.isEmpty())
        }
    }

    @Test fun missingRatingLosesMediaAccessWhenSafetyTightens() {
        PoolGalleryFixture().use { gallery ->
            gallery.disableSafeMode()
            gallery.seedSingle(rating = null)
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            waitForText("65.png")
            menu()
            compose.onNode(view).performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle { gallery.setFilter(safe = true) }
            compose.onNodeWithContentDescription(close).assertDoesNotExist()
            menu()
            compose.onNode(view).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.download_delete)).assertIsDisplayed()
        }
    }

    @Test fun localSessionSafetyClosesTheViewerBeforeSettingsPersistence() {
        PoolGalleryFixture().use { gallery ->
            gallery.disableSafeMode()
            gallery.seedSingle(rating = "e")
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            waitForText("65.png")
            menu()
            compose.onNode(view).performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle { gallery.setLocalSafety(true) }
            compose.onNodeWithContentDescription(close).assertDoesNotExist()
            menu()
            compose.onNode(view).assertDoesNotExist()
            compose.runOnIdle { gallery.setLocalSafety(false) }
            compose.onNode(view).assertIsDisplayed()
        }
    }

    @Test fun missingTagsKeepTheDownloadManageableWithoutExposingItsMedia() {
        PoolGalleryFixture().use { gallery ->
            gallery.seedSingle(tags = emptyList())
            gallery.setFilter("wolf")
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            waitForText("65.png")
            menu()
            compose.onNode(view).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.download_share_file)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.download_delete)).assertIsDisplayed()
            compose.runOnIdle { gallery.setFilter() }
            compose.onNode(view).assertIsDisplayed()
        }
    }

    @Test fun blockedDownloadLosesItsViewerAndNoteUntilExplicitlyReopened() {
        PoolGalleryFixture().use { gallery ->
            gallery.seedSingle()
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            compose.waitUntil(8000) { compose.onAllNodesWithText("65.png").fetchSemanticsNodes().isNotEmpty() }
            menu()
            compose.onNode(view).performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note).performClick()
            compose.onNodeWithText("Saved translation").assertIsDisplayed()
            val before = gallery.librarySnapshot()
            compose.runOnIdle {
                gallery.requests.clear()
                gallery.setFilter("comic")
            }
            compose.onNodeWithText("Saved translation").assertDoesNotExist()
            compose.onNodeWithContentDescription(note).assertDoesNotExist()
            compose.onNodeWithContentDescription(close).assertDoesNotExist()
            compose.runOnIdle { gallery.setFilter() }
            compose.onNodeWithContentDescription(close).assertDoesNotExist()
            menu()
            compose.onNode(view).assertIsDisplayed()
            assertEquals(before, gallery.librarySnapshot())
            assertTrue(gallery.requests.toString(), gallery.requests.isEmpty())
        }
    }
}
