package net.exyz.app.ui.post

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.TagDisplay
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ArtistSubscriptionTriggersTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val tagDisplay = TagDisplay(grouped = false, expanded = true, counts = false, actions = true, colors = false)

    @Test
    fun compactTagsDescribeOnlyKnownCategoriesEvenWithColorsOff() {
        compose.setContent {
            MaterialTheme {
                TagSections(
                    sections = listOf(
                        TagSection("artist", listOf("artist_one")),
                        TagSection("", listOf("plain_tag")),
                        TagSection("unrecognized", listOf("other_tag")),
                    ),
                    subscribedArtists = emptySet(),
                    onToggleArtistSubscription = {},
                )
            }
        }
        val category = context.getString(R.string.tag_artist)
        compose.onNodeWithText("artist one").assert(hasContentDescription(category, substring = true))
            .assertHasClickAction()
        compose.onNodeWithText(category).assertDoesNotExist()
        for (name in listOf("plain tag", "other tag")) {
            compose.onNodeWithText(name).assertHasClickAction()
                .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription))
        }
    }

    @Test
    fun artworkArtistSectionTogglesSubscriptionState() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        var subscribed by mutableStateOf(emptySet<String>())
        val toggles = mutableListOf<String>()
        val subscribe = context.getString(R.string.artist_subscribe)
        val subscribedLabel = context.getString(R.string.artist_subscribed)

        compose.setContent {
            MaterialTheme {
                ArtworkConnections(
                    post = post(10L, listOf("artist_one")),
                    safe = false,
                    rules = Blacklist(""),
                    showStats = false,
                    loadRelated = { emptyList() },
                    openPool = {},
                    open = {},
                    search = {},
                    cache = cache,
                    subscribedArtists = subscribed,
                    onToggleArtistSubscription = { tag ->
                        toggles += tag
                        subscribed = if (tag in subscribed) subscribed - tag else subscribed + tag
                    },
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(subscribe).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribedLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(listOf("artist_one"), toggles) }

        compose.onNodeWithText(subscribedLabel).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(listOf("artist_one", "artist_one"), toggles) }
    }

    @Test
    fun artworkArtistSectionSelectsEligibleArtistAfterPlaceholder() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        var subscribed by mutableStateOf(emptySet<String>())
        val toggles = mutableListOf<String>()
        val subscribe = context.getString(R.string.artist_subscribe)

        compose.setContent {
            MaterialTheme {
                ArtworkConnections(
                    post = post(12L, listOf("unknown_artist", "artist_two")),
                    safe = false,
                    rules = Blacklist(""),
                    showStats = false,
                    loadRelated = { emptyList() },
                    openPool = {},
                    open = {},
                    search = {},
                    cache = cache,
                    subscribedArtists = subscribed,
                    onToggleArtistSubscription = { tag ->
                        toggles += tag
                        subscribed = subscribed + tag
                    },
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(subscribe).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("artist_two"), toggles)
            assertEquals(setOf("artist_two"), subscribed)
        }
    }

    @Test
    fun artworkArtistSectionSkipsNonArtistMetaTagsForQueryAndSubscribe() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val queries = mutableListOf<String>()
        val toggles = mutableListOf<String>()
        val subscribe = context.getString(R.string.artist_subscribe)

        compose.setContent {
            MaterialTheme {
                ArtworkConnections(
                    post = post(6895438L, listOf("conditional_dnp", "third-party_edit", "kadath")),
                    safe = false,
                    rules = Blacklist(""),
                    showStats = false,
                    loadRelated = { query ->
                        queries += query
                        emptyList()
                    },
                    openPool = {},
                    open = {},
                    search = {},
                    cache = cache,
                    subscribedArtists = emptySet(),
                    onToggleArtistSubscription = { toggles += it },
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("kadath").assertIsDisplayed()
        compose.onNodeWithText("conditional_dnp").assertDoesNotExist()
        compose.onNodeWithText(subscribe).performClick()
        compose.runOnIdle {
            assertEquals(listOf("kadath -id:6895438"), queries)
            assertEquals(listOf("kadath"), toggles)
        }
    }

    @Test
    fun artworkArtistSectionSwitchesQueryAndSubscribeAcrossMultipleArtists() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)
        val queries = mutableListOf<String>()
        val searched = mutableListOf<String>()
        var subscribed by mutableStateOf(setOf("artist_one"))
        val toggles = mutableListOf<String>()
        val subscribe = context.getString(R.string.artist_subscribe)
        val subscribedLabel = context.getString(R.string.artist_subscribed)
        val viewArtist = context.getString(R.string.artwork_view_artist)

        compose.setContent {
            MaterialTheme {
                ArtworkConnections(
                    post = post(42L, listOf("conditional_dnp", "artist_one", "artist_two")),
                    safe = false,
                    rules = Blacklist(""),
                    showStats = false,
                    loadRelated = { query ->
                        queries += query
                        emptyList()
                    },
                    openPool = {},
                    open = {},
                    search = { searched += it },
                    cache = cache,
                    subscribedArtists = subscribed,
                    onToggleArtistSubscription = { tag ->
                        toggles += tag
                        subscribed = if (tag in subscribed) subscribed - tag else subscribed + tag
                    },
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribedLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("artist_one").assertIsDisplayed()
        compose.onNodeWithText("artist_two").assertIsDisplayed()
        compose.onNodeWithText("artist_two").performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(subscribe).performClick()
        compose.onNodeWithText(viewArtist).performClick()
        compose.runOnIdle {
            assertEquals(listOf("artist_one -id:42", "artist_two -id:42"), queries)
            assertEquals(listOf("artist_two"), toggles)
            assertEquals(listOf("artist_two"), searched)
        }
    }

    @Test
    fun artworkArtistSectionOmitsSubscribeForPlaceholderOnlyArtist() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = ArtworkConnectionsCache(scope)

        compose.setContent {
            MaterialTheme {
                ArtworkConnections(
                    post = post(11L, listOf("unknown_artist", "anonymous_artist")),
                    safe = false,
                    rules = Blacklist(""),
                    showStats = false,
                    loadRelated = { emptyList() },
                    openPool = {},
                    open = {},
                    search = {},
                    cache = cache,
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.artwork_same_artist)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.artist_subscribe)).assertDoesNotExist()
    }

    @Test
    fun longPressingArtistTagShowsAndTogglesSubscriptionAction() {
        var subscribed by mutableStateOf(emptySet<String>())
        val toggles = mutableListOf<String>()
        val artistTag = "artist_one"
        val displayName = "artist one"
        val subscribeToArtist = context.getString(R.string.artist_subscribe_tag)
        val unsubscribe = context.getString(R.string.artist_unsubscribe)

        compose.setContent {
            MaterialTheme {
                TagSections(
                    sections = listOf(TagSection("artist", listOf(artistTag))),
                    subscribedArtists = subscribed,
                    onToggleArtistSubscription = { tag ->
                        toggles += tag
                        subscribed = if (tag in subscribed) subscribed - tag else subscribed + tag
                    },
                )
            }
        }

        compose.onNodeWithText(displayName).performTouchInput { longClick() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(subscribeToArtist).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(subscribeToArtist).performClick()
        compose.runOnIdle { assertEquals(listOf(artistTag), toggles) }

        compose.onNodeWithText(displayName).performTouchInput { longClick() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(unsubscribe).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(unsubscribe).assertIsDisplayed()
        compose.onNodeWithText(subscribeToArtist).assertDoesNotExist()
    }

    @Test
    fun longPressingEachEligibleArtistOnCollaborativePostShowsSubscribeAndUnsubscribe() {
        var subscribed by mutableStateOf(emptySet<String>())
        val toggles = mutableListOf<String>()
        val subscribeToArtist = context.getString(R.string.artist_subscribe_tag)
        val unsubscribe = context.getString(R.string.artist_unsubscribe)

        compose.setContent {
            MaterialTheme {
                TagSections(
                    sections = listOf(TagSection("artist", listOf("artist_one", "artist_two"))),
                    subscribedArtists = subscribed,
                    onToggleArtistSubscription = { tag ->
                        toggles += tag
                        subscribed = if (tag in subscribed) subscribed - tag else subscribed + tag
                    },
                )
            }
        }

        for (artistTag in listOf("artist_one", "artist_two")) {
            val displayName = artistTag.replace('_', ' ')
            compose.onNodeWithText(displayName).performTouchInput { longClick() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(subscribeToArtist).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(subscribeToArtist).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(setOf(artistTag), subscribed) }

            compose.onNodeWithText(displayName).performTouchInput { longClick() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(unsubscribe).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(unsubscribe).assertIsDisplayed()
            compose.onNodeWithText(subscribeToArtist).assertDoesNotExist()
            compose.onNodeWithText(unsubscribe).performClick()
            compose.runOnIdle { assertEquals(emptySet<String>(), subscribed) }
        }
        compose.runOnIdle {
            assertEquals(listOf("artist_one", "artist_one", "artist_two", "artist_two"), toggles)
        }
    }

    @Test
    fun longPressingNonArtistTagOmitsSubscriptionAction() {
        val characterName = "character one"
        compose.setContent {
            MaterialTheme {
                TagSections(
                    sections = listOf(TagSection("character", listOf("character_one"))),
                    subscribedArtists = emptySet(),
                    onToggleArtistSubscription = {},
                )
            }
        }

        compose.onNodeWithText(characterName).performTouchInput { longClick() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.tag_wiki, characterName))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.artist_subscribe_tag)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.artist_unsubscribe)).assertDoesNotExist()
    }

    @Test
    fun longPressingPlaceholderArtistTagOmitsSubscriptionAction() {
        val placeholderName = "unknown artist"
        compose.setContent {
            MaterialTheme {
                TagSections(
                    sections = listOf(TagSection("artist", listOf("unknown_artist", "anonymous_artist"))),
                    subscribedArtists = emptySet(),
                    onToggleArtistSubscription = {},
                )
            }
        }

        compose.onNodeWithText(placeholderName).performTouchInput { longClick() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.tag_wiki, placeholderName))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.artist_subscribe_tag)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.artist_unsubscribe)).assertDoesNotExist()
    }

    @androidx.compose.runtime.Composable
    private fun TagSections(
        sections: List<TagSection>,
        subscribedArtists: Set<String>,
        onToggleArtistSubscription: (String) -> Unit,
    ) {
        val state = PostTags(
            sections = sections,
            expanded = remember { mutableStateOf(true) },
            folded = remember { mutableStateOf(emptyList()) },
            revealed = remember { mutableStateOf(emptyList()) },
            counts = emptyMap(),
            site = Site.E621,
        )
        LazyColumn {
            postTags(
                state = state,
                query = "",
                display = tagDisplay,
                update = {},
                search = {},
                subscribedArtists = subscribedArtists,
                onToggleArtistSubscription = onToggleArtistSubscription,
            )
        }
    }

    private fun post(id: Long, artists: List<String>) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
        video = "",
        ext = "png",
        width = 400,
        height = 400,
        score = 0,
        favorites = 0,
        rating = "s",
        artists = artists,
        tags = artists,
        description = "",
        favorited = false,
        site = Site.E621,
        relationshipsKnown = true,
    )
}
