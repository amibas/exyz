package net.exyz.app.ui.subscriptions

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.state.SubscriptionsFeedUiState
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SubscriptionsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun emptyStateShowsGuidanceAndAddArtistAction() {
        var manageClicks = 0
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    subscriptions = emptyList(),
                    state = SubscriptionsFeedUiState(),
                    posts = emptyList(),
                    rawPosts = emptyList(),
                    saved = emptySet(),
                    states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(),
                    showStats = true,
                    pendingFavorites = emptySet(),
                    onSelectArtist = {},
                    onRefresh = {},
                    onLoadMore = {},
                    onRetry = {},
                    onOpen = {},
                    onBookmark = {},
                    onFavorite = {},
                    onManageSubscriptions = { manageClicks++ },
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_empty_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_empty_hint)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_add_artist)).performClick()
        composeRule.runOnIdle { assertEquals(1, manageClicks) }
    }

    @Test
    fun emptyStateAddArtistOpensManageSubscriptions() {
        var showManage by mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                if (showManage) {
                    ManageSubscriptionsSheetContent(
                        site = Site.E621,
                        subscriptions = emptyList(),
                        suggestions = emptyList(),
                        suggestionsLoading = false,
                        onArtistPrefixChange = {},
                        onSubscribe = {},
                        onUnsubscribe = {},
                    )
                } else {
                    SubscriptionsScreen(
                        subscriptions = emptyList(),
                        state = SubscriptionsFeedUiState(),
                        posts = emptyList(),
                        rawPosts = emptyList(),
                        saved = emptySet(),
                        states = rememberPostGridScrollStates(),
                        display = GalleryDisplaySettings(),
                        showStats = true,
                        pendingFavorites = emptySet(),
                        onSelectArtist = {},
                        onRefresh = {},
                        onLoadMore = {},
                        onRetry = {},
                        onOpen = {},
                        onBookmark = {},
                        onFavorite = {},
                        onManageSubscriptions = { showManage = true },
                    )
                }
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_add_artist)).performClick()
        composeRule.runOnIdle { assertEquals(true, showManage) }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_manage)).assertIsDisplayed()
        composeRule.onNodeWithTag("manage_artist_input").assertIsDisplayed()
    }

    @Test
    fun filterStripShowsAllAndArtistsAndSwitchesSelection() {
        val selected = mutableListOf<String?>()
        var state by mutableStateOf(
            SubscriptionsFeedUiState(selectedArtist = null, endReached = true, hasLoaded = true),
        )
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    subscriptions = listOf("artist_one", "artist_two"),
                    state = state,
                    posts = emptyList(),
                    rawPosts = emptyList(),
                    saved = emptySet(),
                    states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(),
                    showStats = true,
                    pendingFavorites = emptySet(),
                    onSelectArtist = {
                        selected += it
                        state = state.copy(selectedArtist = it)
                    },
                    onRefresh = {},
                    onLoadMore = {},
                    onRetry = {},
                    onOpen = {},
                    onBookmark = {},
                    onFavorite = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_all_artists)).assertIsDisplayed()
        composeRule.onNodeWithText("artist one").assertIsDisplayed()
        composeRule.onNodeWithText("artist two").assertIsDisplayed()
        composeRule.onNodeWithTag("subscriptions_filter_artist_one").performClick()
        composeRule.runOnIdle { assertEquals(listOf("artist_one"), selected) }
        composeRule.onNodeWithTag("subscriptions_filter_all").performClick()
        composeRule.runOnIdle { assertEquals(listOf("artist_one", null), selected) }
    }

    @Test
    fun feedRendersPostsAndOpensTappedPost() {
        val first = post(1, "Card One")
        val second = post(2, "Card Two")
        var opened: Post? = null
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    subscriptions = listOf("artist_one"),
                    state = SubscriptionsFeedUiState(
                        posts = listOf(second, first),
                        page = 1,
                        endReached = true,
                        hasLoaded = true,
                    ),
                    posts = listOf(second, first),
                    rawPosts = listOf(second, first),
                    saved = emptySet(),
                    states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(),
                    showStats = true,
                    pendingFavorites = emptySet(),
                    onSelectArtist = {},
                    onRefresh = {},
                    onLoadMore = {},
                    onRetry = {},
                    onOpen = { opened = it },
                    onBookmark = {},
                    onFavorite = {},
                )
            }
        }
        composeRule.onNodeWithText("Card One").assertIsDisplayed()
        composeRule.onNodeWithText("Card Two").assertIsDisplayed()
        composeRule.onNodeWithText("Card One").performClick()
        composeRule.runOnIdle { assertEquals(1L, opened?.id) }
    }

    @Test
    fun loadMoreErrorShowsRetryThatRetriesFailedPage() {
        var retries = 0
        val loaded = post(2, "Card Two")
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    subscriptions = listOf("artist_one"),
                    state = SubscriptionsFeedUiState(
                        posts = listOf(loaded),
                        page = 1,
                        error = R.string.network_error,
                        hasLoaded = true,
                    ),
                    posts = listOf(loaded),
                    rawPosts = listOf(loaded),
                    saved = emptySet(),
                    states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(),
                    showStats = true,
                    pendingFavorites = emptySet(),
                    onSelectArtist = {},
                    onRefresh = {},
                    onLoadMore = {},
                    onRetry = { retries++ },
                    onOpen = {},
                    onBookmark = {},
                    onFavorite = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.network_error)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    private fun post(id: Long, artist: String) = Post(
        id = id,
        preview = "https://img.example.org/$id-preview.jpg",
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = listOf(artist),
        tags = emptyList(),
        description = "",
        favorited = false,
        site = Site.E621,
    )
}
