package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PostActionStateTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pendingFavoriteKeepsNameBlocksTapsAndLeavesBookmarkFolderAvailable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val post = Post(
            id = 42, preview = "", sample = "", original = "", video = "", ext = "png",
            width = 300, height = 300, score = 0, favorites = 0, rating = "s", artists = emptyList(),
            tags = emptyList(), description = "", favorited = true,
        )
        val display = GalleryDisplaySettings(
            bookmarkPlacement = ActionPlacement.IMAGE, favoritePlacement = ActionPlacement.IMAGE,
        )
        var pending by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        val events = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(240.dp)) {
                    PostCard(
                        post = post, saved = false, rank = null, display = display, previewSize = null,
                        favoritePending = pending, showStats = false, enabled = enabled,
                        open = { events += "open" }, bookmark = { events += "bookmark" },
                        favorite = { events += "favorite"; pending = true },
                        chooseBookmarkFolder = { events += "folder" },
                    )
                }
            }
        }
        val favorite = compose.onNodeWithContentDescription(context.getString(R.string.unfavorite))
        val bookmark = compose.onNodeWithContentDescription(context.getString(R.string.save))
        favorite.assertIsOn().performTouchInput { click() }
        favorite.assertIsNotEnabled().assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.post_action_pending)))
            .performTouchInput { click() }
        bookmark.assertIsOff().performTouchInput { longClick() }
        compose.runOnIdle { pending = false; enabled = false }
        bookmark.assertIsNotEnabled().performTouchInput { longClick() }
        favorite.assertIsNotEnabled().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.runOnIdle { enabled = true }
        favorite.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("favorite", "folder", "favorite"), events) }
    }
}
