package net.exyz.app.ui.subscriptions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.SubscriptionUnreadState
import net.exyz.app.state.SubscriptionsFeed
import net.exyz.app.state.SubscriptionsFeedUiState
import net.exyz.app.ui.navigation.GalleryTopBar
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.navigation.Destination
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
        composeRule.onNodeWithText(context.getString(R.string.append_network)).assertIsDisplayed()
        val imageLabel = context.getString(R.string.retry_image)
        val pageRetry = composeRule.onNode(hasText(context.getString(R.string.retry)) and !hasContentDescription(imageLabel))
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithContentDescription(imageLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(imageLabel).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(0, retries) }
        pageRetry.assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun filteredEmptyStateShowsWhenBlacklistHidesAllFetchedPosts() {
        val hidden = post(1, "artist_one")
        composeRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    subscriptions = listOf("artist_one"),
                    state = SubscriptionsFeedUiState(
                        posts = listOf(hidden),
                        page = 1,
                        endReached = true,
                        hasLoaded = true,
                    ),
                    posts = emptyList(),
                    rawPosts = listOf(hidden),
                    saved = emptySet(),
                    states = rememberPostGridScrollStates(),
                    display = GalleryDisplaySettings(),
                    showStats = false,
                    pendingFavorites = emptySet(),
                    onSelectArtist = {},
                    onRefresh = {},
                    onLoadMore = {},
                    onRetry = {},
                    onOpen = {},
                    onBookmark = {},
                    onFavorite = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.filtered_page)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.subscriptions_empty)).assertDoesNotExist()
    }

    @Test
    fun topBarManageActionAndSheetMutationUpdateFilterStripAndFeedLive() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val feed = SubscriptionsFeed(
            scope = scope,
            site = Site.E621,
            searchPosts = { tags, _, _ ->
                buildList {
                    if ("artist_one" in tags) add(post(1, "artist_one"))
                    if ("second_artist" in tags) add(post(2, "second_artist"))
                }
            },
        )
        var subscriptions by mutableStateOf(listOf("artist_one"))
        var showManage by mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                LaunchedEffect(subscriptions) {
                    feed.onSubscriptionsChanged(subscriptions)
                }
                val state by feed.state.collectAsState()
                Box {
                    Column {
                        GalleryTopBar(
                            destination = Destination.Subscriptions,
                            hint = R.string.hint_subscriptions,
                            openDrawer = {},
                            showMenu = false,
                            section = null,
                            settingsPage = null,
                            closeSection = {},
                            today = null,
                            refresh = {},
                            manageSubscriptions = { showManage = true },
                            display = GalleryDisplaySettings(),
                            useGlobal = true,
                            updateDisplay = {},
                            updateUseGlobal = {},
                        )
                        SubscriptionsScreen(
                            subscriptions = subscriptions,
                            state = state,
                            posts = state.posts,
                            rawPosts = state.posts,
                            saved = emptySet(),
                            states = rememberPostGridScrollStates(),
                            display = GalleryDisplaySettings(),
                            showStats = false,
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
                    if (showManage) {
                        ManageSubscriptionsSheetContent(
                            site = Site.E621,
                            subscriptions = subscriptions,
                            suggestions = emptyList(),
                            suggestionsLoading = false,
                            onArtistPrefixChange = {},
                            onSubscribe = { tag ->
                                subscriptions = (subscriptions + tag).distinct()
                            },
                            onUnsubscribe = { tag ->
                                subscriptions = subscriptions - tag
                            },
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("subscriptions_filter_artist_one")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.subscriptions_manage))
            .performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("manage_artist_input").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("manage_artist_input").performTextInput("Second Artist")
        composeRule.onNodeWithTag("manage_add_artist").performClick()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("subscriptions_filter_second_artist")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(5_000) {
            feed.state.value.posts.map { it.id } == listOf(2L, 1L)
        }

        composeRule.onNodeWithTag("manage_unsubscribe_artist_one").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("subscriptions_filter_artist_one")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(5_000) {
            feed.state.value.posts.map { it.id } == listOf(2L)
        }
    }

    @Test
    fun displaysNewBadgeUnreadChipCountsAndMarkAllReadAction() {
        var unread by mutableStateOf(
            SubscriptionUnreadState(
                newPostIds = setOf(20L, 19L),
                countsByArtist = mapOf("artist_one" to 2),
            ),
        )
        var markAllClicks = 0
        val posts = listOf(post(20L, "artist_one"), post(10L, "artist_two"))

        composeRule.setContent {
            MaterialTheme {
                Column {
                    GalleryTopBar(
                        destination = Destination.Subscriptions,
                        hint = R.string.hint_subscriptions,
                        openDrawer = {},
                        showMenu = false,
                        section = null,
                        settingsPage = null,
                        closeSection = {},
                        today = null,
                        refresh = {},
                        manageSubscriptions = {},
                        markSubscriptionsRead = if (unread.totalNewPosts > 0) {
                            {
                                markAllClicks++
                                unread = SubscriptionUnreadState()
                            }
                        } else null,
                        display = GalleryDisplaySettings(),
                        useGlobal = true,
                        updateDisplay = {},
                        updateUseGlobal = {},
                    )
                    SubscriptionsScreen(
                        subscriptions = listOf("artist_one", "artist_two"),
                        state = SubscriptionsFeedUiState(
                            selectedArtist = null,
                            posts = posts,
                            endReached = true,
                            hasLoaded = true,
                        ),
                        posts = posts,
                        rawPosts = posts,
                        saved = emptySet(),
                        states = rememberPostGridScrollStates(),
                        display = GalleryDisplaySettings(),
                        showStats = false,
                        pendingFavorites = emptySet(),
                        onSelectArtist = {},
                        onRefresh = {},
                        onLoadMore = {},
                        onRetry = {},
                        onOpen = {},
                        onBookmark = {},
                        onFavorite = {},
                        unread = unread,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("subscriptions_unread_all", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("subscriptions_unread_artist_one", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("subscriptions_unread_artist_two", useUnmergedTree = true).fetchSemanticsNodes().let {
            assertEquals(0, it.size)
        }
        composeRule.onNodeWithTag("post_new_badge_20", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("post_new_badge_10", useUnmergedTree = true).fetchSemanticsNodes().let {
            assertEquals(0, it.size)
        }

        composeRule.onNodeWithContentDescription(context.getString(R.string.subscriptions_mark_all_read))
            .performClick()
        composeRule.runOnIdle { assertEquals(1, markAllClicks) }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("post_new_badge_20", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("subscriptions_unread_all", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun topBarOpensQuickSettingsForSubscriptionsAndUpdatesDisplayMode() {
        var useGlobal by mutableStateOf(true)
        var display by mutableStateOf(GalleryDisplaySettings(layoutMode = GalleryLayoutMode.MASONRY))

        composeRule.setContent {
            MaterialTheme {
                GalleryTopBar(
                    destination = Destination.Subscriptions,
                    hint = R.string.hint_subscriptions,
                    openDrawer = {},
                    showMenu = false,
                    section = null,
                    settingsPage = null,
                    closeSection = {},
                    today = null,
                    refresh = {},
                    manageSubscriptions = {},
                    display = display,
                    useGlobal = useGlobal,
                    updateDisplay = { display = it },
                    updateUseGlobal = { useGlobal = it },
                )
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(R.string.gallery_quick_settings_desc))
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithText(context.getString(R.string.gallery_quick_settings)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.gallery_view_list)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.gallery_page_size)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.gallery_paging)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.gallery_auto_hide_header)).assertDoesNotExist()

        composeRule.onNodeWithText(context.getString(R.string.gallery_use_global)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.gallery_view_list)).performClick()

        composeRule.runOnIdle {
            assertEquals(false, useGlobal)
            assertEquals(GalleryLayoutMode.LIST, display.layoutMode)
        }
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
