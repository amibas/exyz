package net.exyz.app.ui.post

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import net.exyz.app.R
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection
import net.exyz.app.state.VoteState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CommentVoteControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editOnlyAppearsForVerifiedVisibleUnwarnedOwnerIncludingSticky() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resources = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }).resources
        var viewer by mutableStateOf<Long?>(null)
        var row by mutableStateOf(Comment(9, "Artist", 8, body = "Hi", createdAt = "", score = 10, hidden = false, isSticky = true))
        var edited = 0L
        compose.setContent {
            CompositionLocalProvider(LocalResources provides resources) {
                MaterialTheme {
                    CommentItem(row, Site.BLEP, { _, _ -> }, false, null, viewerId = viewer, edit = { edited = it })
                }
            }
        }
        compose.onNodeWithContentDescription("Edit comment #9").assertDoesNotExist()
        compose.runOnIdle { viewer = 8 }
        compose.onNodeWithContentDescription("Edit comment #9").performClick()
        compose.runOnIdle { assertEquals(9L, edited); row = row.copy(warningType = "warning") }
        compose.onNodeWithContentDescription("Edit comment #9").assertDoesNotExist()
        compose.runOnIdle { row = row.copy(warningType = null, hidden = true) }
        compose.onNodeWithContentDescription("Edit comment #9").assertDoesNotExist()
    }

    @Test fun english() = exercise(Locale.ENGLISH, "Withdraw upvote on comment 9", "Downvote comment 9")
    @Test fun chinese() = exercise(Locale.SIMPLIFIED_CHINESE, "撤回对评论 9 的赞", "踩评论 9")

    private fun exercise(locale: Locale, undo: String, down: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resources = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) }).resources
        var viewer by mutableStateOf<Long?>(null)
        var vote by mutableStateOf(VoteState(confirmed = Vote(10, VoteDirection.Up)))
        val taps = mutableListOf<VoteDirection>()
        val row = Comment(9, "Artist", 8, body = "Hi", createdAt = "", score = 10, hidden = false)
        compose.setContent {
            CompositionLocalProvider(LocalResources provides resources) {
                MaterialTheme {
                    CommentItem(row, Site.BLEP, { _, _ -> }, false, null, viewer, vote, { _, direction -> taps += direction }, {})
                }
            }
        }
        compose.onNodeWithContentDescription(down).assertDoesNotExist()
        compose.runOnIdle { viewer = 7 }
        compose.onNodeWithContentDescription(undo).assertIsSelected().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(down).assertIsNotSelected().performClick()
        compose.runOnIdle {
            assertEquals(listOf(VoteDirection.Up, VoteDirection.Down), taps)
            vote = vote.copy(optimistic = Vote(8, VoteDirection.Down))
        }
        compose.onNode(isSelected()).assertIsNotEnabled().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, resources.getString(R.string.vote_pending)),
        )
        compose.runOnIdle { viewer = 8 }
        compose.onNodeWithContentDescription(down).assertDoesNotExist()
    }
}
