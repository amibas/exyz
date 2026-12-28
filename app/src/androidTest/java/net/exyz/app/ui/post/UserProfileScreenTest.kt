package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import net.exyz.app.model.UserProfile
import net.exyz.app.state.UserProfileState
import net.exyz.app.ui.navigation.ProfileTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class UserProfileScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun profileTabsSwitchContentAndExposeSelectedState() {
        var tab by mutableStateOf(ProfileTab.UPLOADS)
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(
                    UserProfileState(profile = UserProfile(id = 17, name = "Reader"), loading = false),
                    null, Site.E621, back = {}, retry = {}, login = {},
                    tab = tab, selectTab = { tab = it },
                    uploads = { Text("Upload grid") }, favorites = { Text("Favorites grid") },
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).performClick()
        compose.onNodeWithText("Favorites grid").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        )
        compose.onNodeWithText(context.getString(R.string.user_profile_uploads)).performClick()
        compose.onNodeWithText("Upload grid").assertIsDisplayed()
    }

    @Test
    fun uploaderAndCommentTargetsUseIdsAndLeaveUnknownAccountsPassive() {
        val opened = mutableListOf<Long>()
        val open: (Long, String) -> Unit = { id, _ -> opened += id }
        compose.setContent {
            MaterialTheme {
                Column {
                    ProfileLink(R.string.user_profile_uploader, 7, "Artist", open)
                    ProfileLink(R.string.user_profile_uploader, 0, "Unknown", open)
                    ProfileLink(R.string.user_profile_creator, 8, "Unsupported", null)
                    CommentItem(Comment(1, "Reader", 9, body = "Text", createdAt = "", score = 0, hidden = false), Site.BLEP, open, quoteEnabled = false, quote = null)
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Artist")).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Unknown")).assertHasNoClickAction()
        compose.onNodeWithText(context.getString(R.string.user_profile_creator, "Unsupported")).assertHasNoClickAction()
        compose.onNodeWithText("Reader").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.user_profile_open, "Reader")).assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(7L, 9L, 9L), opened) }
    }

    @Test
    fun profileActionsAndAnnouncementsUseBothLocales() {
        for ((locale, expected) in listOf(Locale.ENGLISH to "Open Reader’s profile", Locale.CHINESE to "查看Reader的用户资料")) {
            val configuration = android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(configuration)
            assertEquals(expected, localized.getString(R.string.user_profile_open, "Reader"))
        }
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(
                    UserProfileState(loading = false, error = R.string.user_profile_unavailable), null, Site.E621,
                    back = {}, retry = {}, login = {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_unavailable))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun uploadsReturnToScrolledPositionAfterOpeningPost() {
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            var detail by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            MaterialTheme {
                if (detail) Button(onClick = { detail = false }) { Text("Return") }
                else holder.SaveableStateProvider("profile") {
                    UserProfileScreen(
                        UserProfileState(UserProfile(7, "Reader"), loading = false), null, Site.E621,
                        back = {}, retry = {}, login = {}, uploads = {
                            val scroll = rememberLazyListState()
                            LazyColumn(state = scroll, modifier = Modifier.testTag("uploads")) {
                                items((1..100).toList()) { id ->
                                    Button(onClick = { detail = true }) { Text("Post $id") }
                                }
                            }
                        },
                    )
                }
            }
        }
        compose.onNodeWithTag("uploads").performScrollToNode(hasText("Post 50"))
        compose.onNodeWithText("Post 50").performClick()
        compose.onNodeWithText("Return").performClick()
        compose.onNodeWithText("Post 50").assertIsDisplayed()
    }

    @Test
    fun retryReplacesUnavailableStateWithCanonicalNameAndKnownCounts() {
        val state = mutableStateOf(UserProfileState(loading = false, error = R.string.limited, retryBlocked = true))
        var backed = false
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(state.value, "Old", Site.FLOOFGENS, back = { backed = true }, retry = {
                    state.value = UserProfileState(UserProfile(7, "Current", isBanned = true, commentCount = 0), loading = false)
                }, login = {})
            }
        }
        compose.onNodeWithText(context.getString(R.string.retry)).assertIsNotEnabled()
        compose.runOnIdle { state.value = UserProfileState(loading = false, error = R.string.user_profile_unavailable) }
        compose.onNodeWithText(context.getString(R.string.user_profile_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.onNodeWithText("Current").assertIsDisplayed()
        compose.onNodeWithText("Old").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.user_profile_banned)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_comment_count, 0)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_upload_count, 0)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.runOnIdle { assertEquals(true, backed) }
    }
}
