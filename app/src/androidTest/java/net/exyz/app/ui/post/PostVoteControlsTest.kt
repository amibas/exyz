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
import net.exyz.app.R
import net.exyz.app.model.Vote
import net.exyz.app.model.VoteDirection
import net.exyz.app.state.VoteState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class PostVoteControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun englishPostVote() = exercise(Locale.ENGLISH, "Withdraw upvote on post 12", "Downvote post 12")
    @Test fun chinesePostVote() = exercise(Locale.SIMPLIFIED_CHINESE, "撤回对作品 12 的赞", "踩作品 12")

    private fun exercise(locale: Locale, undo: String, down: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val resources = context.createConfigurationContext(configuration).resources
        var visible by mutableStateOf(true)
        var voting by mutableStateOf(false)
        var vote by mutableStateOf(VoteState(confirmed = Vote(10, VoteDirection.Up)))
        val taps = mutableListOf<VoteDirection>()
        compose.setContent {
            CompositionLocalProvider(LocalResources provides resources) {
                MaterialTheme {
                    PostStatistics(12, 10, 4, visible, voting, vote, { taps += it }, {})
                }
            }
        }
        compose.onNodeWithText(resources.getString(R.string.score, 10)).assertIsDisplayed()
        compose.onNodeWithContentDescription(down).assertDoesNotExist()
        compose.runOnIdle { voting = true }
        compose.onNodeWithContentDescription(undo).assertIsSelected()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(down).assertIsNotSelected().performClick()
        compose.runOnIdle {
            assertEquals(listOf(VoteDirection.Up, VoteDirection.Down), taps)
            vote = vote.copy(optimistic = Vote(8, VoteDirection.Down))
        }
        compose.onNodeWithText(resources.getString(R.string.score, 8)).assertIsDisplayed()
        compose.onNode(isSelected()).assertIsNotEnabled().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, resources.getString(R.string.vote_pending)),
        )
        compose.runOnIdle { vote = VoteState(checking = true) }
        compose.onNodeWithContentDescription(down).assertIsNotEnabled()
        compose.runOnIdle { vote = VoteState() }
        compose.onNodeWithText(resources.getString(R.string.vote_unknown)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.vote_retry)).assertIsDisplayed().performClick()
        compose.runOnIdle { visible = false }
        compose.onNodeWithContentDescription(down).assertDoesNotExist()
        compose.onNodeWithText(resources.getString(R.string.score, 10)).assertDoesNotExist()
    }
}
