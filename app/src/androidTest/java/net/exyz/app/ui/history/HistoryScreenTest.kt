package net.exyz.app.ui.history

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Blacklist
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.ui.navigation.GalleryTopBar
import net.exyz.app.ui.account.GalleryThumbnailSettings
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HistoryScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)

    private fun post(
        id: Long,
        artist: String,
        rating: String = "s",
        tags: List<String> = emptyList(),
    ) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "",
        video = "",
        ext = "jpg",
        width = 100,
        height = 100,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf(artist),
        tags = tags,
        description = "",
        favorited = false,
        site = Site.E621,
    )

    private fun entry(post: Post, viewedAt: Long) = BrowsingHistoryEntry(Site.E621, post, viewedAt)

    @Composable
    private fun HistoryScreenFixture(
        entries: List<BrowsingHistoryEntry>,
        safe: Boolean,
        rules: Blacklist,
        recordingEnabled: Boolean = true,
        onToggleRecording: (Boolean) -> Unit = {},
        onRemove: (Long) -> Unit = {},
        onClear: () -> Unit = {},
        onOpen: (Post) -> Unit = {},
    ) {
        HistoryScreen(
            posts = visibleHistoryPosts(entries, safe, rules),
            hasEntries = entries.isNotEmpty(),
            recordingEnabled = recordingEnabled,
            site = Site.E621,
            saved = emptySet(),
            states = rememberPostGridScrollStates(),
            display = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.GRID, columns = 3),
            showStats = false,
            pendingFavorites = emptySet(),
            onToggleRecording = onToggleRecording,
            onRemove = onRemove,
            onClear = onClear,
            onOpen = onOpen,
            onBookmark = {},
            onFavorite = {},
        )
    }

    @Test
    fun filtersEntriesDynamicallyWithoutDeletingHiddenRows() {
        val safePost = post(1, "Card One")
        val explicitPost = post(2, "Card Two", rating = "e")
        val blockedPost = post(3, "Card Three", tags = listOf("blocked_tag"))
        val entries = listOf(
            entry(safePost, 30),
            entry(explicitPost, 20),
            entry(blockedPost, 10),
        )
        var safe by mutableStateOf(true)
        var rules by mutableStateOf(Blacklist("blocked_tag"))
        val removed = mutableListOf<Long>()
        compose.setContent {
            MaterialTheme {
                HistoryScreenFixture(
                    entries = entries,
                    safe = safe,
                    rules = rules,
                    onRemove = { removed += it },
                )
            }
        }

        compose.onNodeWithText("Card One").assertIsDisplayed()
        compose.onNodeWithText("Card Two").assertDoesNotExist()
        compose.onNodeWithText("Card Three").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.history_filtered_empty)).assertDoesNotExist()

        compose.runOnIdle { safe = false }
        compose.onNodeWithText("Card Two").assertIsDisplayed()
        compose.onNodeWithText("Card Three").assertDoesNotExist()

        compose.runOnIdle { rules = Blacklist("") }
        compose.onNodeWithText("Card Three").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(3, entries.size)
            assertEquals(emptyList<Long>(), removed)
        }
    }

    @Test
    fun showsEmptyFilteredEmptyAndPausedStates() {
        var entries by mutableStateOf<List<BrowsingHistoryEntry>>(emptyList())
        var safe by mutableStateOf(true)
        var recording by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                HistoryScreenFixture(
                    entries = entries,
                    safe = safe,
                    rules = Blacklist(""),
                    recordingEnabled = recording,
                )
            }
        }
        compose.onNodeWithText(label(R.string.history_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.history_paused_notice)).assertIsDisplayed()

        compose.runOnIdle {
            entries = listOf(entry(post(1, "Hidden Artist", rating = "e"), 10))
            recording = true
        }
        compose.onNodeWithText(label(R.string.history_filtered_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.history_empty)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.history_paused_notice)).assertDoesNotExist()

        compose.runOnIdle { safe = false }
        compose.onNodeWithText("Hidden Artist").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.history_filtered_empty)).assertDoesNotExist()
    }

    @Test
    fun togglesRecordingRemovesSingleEntryAndConfirmsClear() {
        val entries = listOf(
            entry(post(1, "Card One"), 20),
            entry(post(2, "Card Two"), 10),
        )
        var recording by mutableStateOf(true)
        var removed: Long? = null
        var opened: Post? = null
        var cleared = 0
        compose.setContent {
            MaterialTheme {
                HistoryScreenFixture(
                    entries = entries,
                    safe = false,
                    rules = Blacklist(""),
                    recordingEnabled = recording,
                    onToggleRecording = { recording = it },
                    onRemove = { removed = it },
                    onClear = { cleared++ },
                    onOpen = { opened = it },
                )
            }
        }
        compose.onNodeWithTag("history_recording_switch").performClick()
        compose.runOnIdle { assertFalse(recording) }
        compose.onNodeWithText(label(R.string.history_paused_notice)).assertIsDisplayed()
        compose.onNodeWithTag("history_recording_switch").performClick()
        compose.runOnIdle { assertTrue(recording) }
        compose.onNodeWithText(label(R.string.history_paused_notice)).assertDoesNotExist()

        compose.onNodeWithContentDescription(context.getString(R.string.history_remove_entry, 2)).performClick()
        compose.runOnIdle {
            assertEquals(2L, removed)
            assertNull(opened)
        }

        compose.onNodeWithText(label(R.string.history_clear)).performClick()
        compose.onNodeWithText(label(R.string.history_clear_confirm_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(0, cleared) }

        compose.onNodeWithText(label(R.string.history_clear)).performClick()
        compose.onNodeWithText(label(R.string.history_clear_confirm_action)).performClick()
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test
    fun generalSettingsCanPauseRemoveOneAndClearAll() {
        var recording by mutableStateOf(true)
        var posts by mutableStateOf(listOf(post(1, "First"), post(2, "Second")))
        compose.setContent {
            MaterialTheme {
                Column {
                    HistorySettings(
                        site = Site.BLEP,
                        posts = posts,
                        hasEntries = posts.isNotEmpty(),
                        recordingEnabled = recording,
                        onToggleRecording = { recording = it },
                        onRemove = { id -> posts = posts.filterNot { it.id == id } },
                        onClear = { posts = emptyList() },
                    )
                }
            }
        }
        compose.onNodeWithTag("history_recording_switch").performClick()
        compose.onNodeWithText(label(R.string.history_paused_notice)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.history_manage)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.history_remove_entry, 2)).performClick()
        compose.runOnIdle { assertEquals(listOf(1L), posts.map { it.id }) }
        compose.onNodeWithText(label(R.string.close)).performClick()
        compose.onNodeWithText(label(R.string.history_clear)).performClick()
        compose.onNodeWithText(context.getString(R.string.history_clear_confirm_text, Site.BLEP.title)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(1L), posts.map { it.id }) }
        compose.onNodeWithText(label(R.string.history_clear_confirm_action)).performClick()
        compose.runOnIdle { assertTrue(posts.isEmpty()) }
    }

    @Test
    fun historyTopBarOffersQuickDisplaySettingsForHistoryPage() {
        var updated: GalleryDisplaySettings? = null
        compose.setContent {
            MaterialTheme {
                GalleryTopBar(
                    destination = Destination.History,
                    hint = R.string.hint_history,
                    openDrawer = {},
                    showMenu = false,
                    section = null,
                    settingsPage = null,
                    closeSection = {},
                    today = null,
                    refresh = null,
                    manageSubscriptions = null,
                    display = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.MASONRY),
                    useGlobal = false,
                    updateDisplay = { updated = it },
                    updateUseGlobal = {},
                )
            }
        }
        compose.onNodeWithContentDescription(label(R.string.gallery_quick_settings_desc)).performClick()
        compose.onNodeWithText(label(R.string.gallery_quick_settings)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.gallery_view_list)).performClick()
        compose.runOnIdle { assertEquals(GalleryLayoutMode.LIST, updated?.layoutMode) }
    }

    @Test
    fun perPageGallerySettingsIncludeHistory() {
        val pages = mutableListOf<GalleryPage>()
        compose.setContent {
            MaterialTheme {
                GalleryThumbnailSettings(
                    display = GalleryDisplayState(global = GalleryDisplaySettings()),
                    updateGlobal = {},
                    openPage = { pages += it },
                    done = {},
                )
            }
        }
        compose.onNodeWithText(label(R.string.history)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(GalleryPage.HISTORY), pages) }
    }
}
