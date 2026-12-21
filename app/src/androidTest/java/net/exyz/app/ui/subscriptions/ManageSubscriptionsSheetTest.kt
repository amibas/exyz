package net.exyz.app.ui.subscriptions

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ManageSubscriptionsSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun typingRequestsSuggestionsAndSelectingSuggestionSubscribes() {
        var suggestions by mutableStateOf(emptyList<String>())
        val prefixes = mutableListOf<String>()
        val subscribed = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                ManageSubscriptionsSheetContent(
                    site = Site.E621,
                    subscriptions = emptyList(),
                    suggestions = suggestions,
                    suggestionsLoading = false,
                    onArtistPrefixChange = { prefix ->
                        prefixes += prefix
                        suggestions = if (prefix.isBlank()) emptyList() else listOf("kupu")
                    },
                    onSubscribe = { subscribed += it },
                    onUnsubscribe = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_manage)).assertIsDisplayed()
        composeRule.onNodeWithTag("manage_artist_input").performTextInput("kupu")
        composeRule.runOnIdle { assertEquals(listOf("kupu"), prefixes) }
        composeRule.onNodeWithTag("manage_suggestion_kupu").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(listOf("kupu"), subscribed)
            assertEquals(listOf("kupu", ""), prefixes)
        }
        composeRule.onNodeWithTag("manage_suggestion_kupu").assertDoesNotExist()
    }

    @Test
    fun submittingBlankAndPlaceholderTagsShowsInlineErrorWithoutSubscribing() {
        val subscribed = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                ManageSubscriptionsSheetContent(
                    site = Site.BLEP,
                    subscriptions = emptyList(),
                    suggestions = emptyList(),
                    suggestionsLoading = false,
                    onArtistPrefixChange = {},
                    onSubscribe = { subscribed += it },
                    onUnsubscribe = {},
                )
            }
        }
        composeRule.onNodeWithTag("manage_add_artist").performClick()
        composeRule.onNodeWithTag("manage_artist_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_artist_error_blank)).assertIsDisplayed()

        composeRule.onNodeWithTag("manage_artist_input").performTextInput("unknown_artist")
        composeRule.onNodeWithTag("manage_artist_error", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("manage_add_artist").performClick()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_artist_error_placeholder)).assertIsDisplayed()

        composeRule.onNodeWithTag("manage_artist_input").performTextClearance()
        composeRule.onNodeWithTag("manage_artist_input").performTextInput("anonymous_artist")
        composeRule.onNodeWithTag("manage_add_artist").performClick()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_artist_error_placeholder)).assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(subscribed.isEmpty()) }
    }

    @Test
    fun manualSubmitNormalizesAndSubscribesArtist() {
        val subscribed = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                ManageSubscriptionsSheetContent(
                    site = Site.E621,
                    subscriptions = emptyList(),
                    suggestions = emptyList(),
                    suggestionsLoading = false,
                    onArtistPrefixChange = {},
                    onSubscribe = { subscribed += it },
                    onUnsubscribe = {},
                )
            }
        }
        composeRule.onNodeWithTag("manage_artist_input").performTextInput("  Some Artist ")
        composeRule.onNodeWithTag("manage_add_artist").performClick()
        composeRule.runOnIdle { assertEquals(listOf("some_artist"), subscribed) }
    }

    @Test
    fun listsSubscribedArtistsAndUnsubscribesInOneTap() {
        val unsubscribed = mutableListOf<String>()
        composeRule.setContent {
            MaterialTheme {
                ManageSubscriptionsSheetContent(
                    site = Site.E621,
                    subscriptions = listOf("artist_one", "artist_two"),
                    suggestions = emptyList(),
                    suggestionsLoading = false,
                    onArtistPrefixChange = {},
                    onSubscribe = {},
                    onUnsubscribe = { unsubscribed += it },
                )
            }
        }
        composeRule.onNodeWithText("artist one").assertIsDisplayed()
        composeRule.onNodeWithText("artist two").assertIsDisplayed()
        composeRule.onNodeWithTag("manage_unsubscribe_artist_one").performClick()
        composeRule.runOnIdle { assertEquals(listOf("artist_one"), unsubscribed) }
    }

    @Test
    fun showsEmptyHintWhenNoArtistsSubscribed() {
        composeRule.setContent {
            MaterialTheme {
                ManageSubscriptionsSheetContent(
                    site = Site.E621,
                    subscriptions = emptyList(),
                    suggestions = emptyList(),
                    suggestionsLoading = false,
                    onArtistPrefixChange = {},
                    onSubscribe = {},
                    onUnsubscribe = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_subscribed_empty)).assertIsDisplayed()
    }
}
