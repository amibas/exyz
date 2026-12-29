package net.exyz.app.ui.downloads

import net.exyz.app.model.PoolReadingPolicy
import android.net.Uri
import android.util.Base64
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Blacklist
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Note
import net.exyz.app.model.Site
import net.exyz.app.state.DownloadFilter
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class DownloadsOfflineNotesTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val tempFiles = mutableListOf<File>()

    @After
    fun deleteTempFiles() {
        tempFiles.forEach(File::delete)
        tempFiles.clear()
    }

    @Test
    fun downloadedImageViewerRendersOfflineNotesWithCardSteppingCopyAndShowHideToggle() {
        val record = record()
        val notes = listOf(
            Note(1, record.postId, 20, 20, 120, 120, true, "First translation"),
            Note(2, record.postId, 180, 180, 120, 120, true, "Second translation"),
        )
        var showNotes by mutableStateOf(true)
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    site = Site.E621,
                    filter = DownloadFilter(),
                    policy = PoolReadingPolicy(false, Blacklist(""), offlineOnly = true),
                    snackbar = remember { SnackbarHostState() },
                    onOpenDetails = {},
                    onOpenPool = { _, _ -> },
                    readingProgress = emptyMap(),
                    allRecords = mapOf(record.key to record),
                    speeds = emptyMap(),
                    noteActions = DownloadNoteActions(
                        loadOfflineNotes = { notes },
                        showNotes = showNotes,
                        onToggleShowNotes = { showNotes = it },
                    ),
                )
            }
        }

        openViewer(record)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.note_item, 1))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).performClick()
        compose.onNodeWithText("First translation").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.next_note)).performClick()
        compose.onNodeWithText("Second translation").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.copy_note)).performClick()
        compose.onNodeWithText(context.getString(R.string.note_copied)).assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.hide_notes)).performClick()
        compose.runOnIdle { assertFalse(showNotes) }
        compose.onNodeWithText("Second translation").assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 2))
            .assertDoesNotExist()

        compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
        compose.runOnIdle { assertTrue(showNotes) }
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 2)).performClick()
        compose.onNodeWithText("Second translation").assertIsDisplayed()
    }

    @Test
    fun viewerRefreshDownloadsNotesBackfillsLegacyMetadataAndRevealsThem() {
        val initial = record(width = null, height = null, hasNotes = null)
        var records by mutableStateOf(mapOf(initial.key to initial))
        var refreshedPostId: Long? = null
        val note = Note(1, initial.postId, 20, 20, 120, 120, true, "Backfilled translation")
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    site = Site.E621,
                    filter = DownloadFilter(),
                    policy = PoolReadingPolicy(false, Blacklist(""), offlineOnly = true),
                    snackbar = remember { SnackbarHostState() },
                    onOpenDetails = {},
                    onOpenPool = { _, _ -> },
                    readingProgress = emptyMap(),
                    allRecords = records,
                    speeds = emptyMap(),
                    noteActions = DownloadNoteActions(
                        refreshPost = { refreshed ->
                            refreshedPostId = refreshed.postId
                            val updated = initial.copy(width = 400, height = 400, hasNotes = true)
                            records = mapOf(updated.key to updated)
                            OfflineNotesRefreshResult(updated = 1)
                        },
                        loadOfflineNotes = { listOf(note) },
                        showNotes = true,
                        onToggleShowNotes = {},
                    ),
                )
            }
        }

        openViewer(initial)
        compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1))
            .assertDoesNotExist()

        compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.note_item, 1))
                .fetchSemanticsNodes().isNotEmpty()
        }
        val refreshedMessage = context.resources.getQuantityString(R.plurals.download_notes_refreshed, 1, 1)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(refreshedMessage).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(refreshedMessage).assertIsDisplayed()
        compose.runOnIdle { assertEquals(initial.postId, refreshedPostId) }
        compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).performClick()
        compose.onNodeWithText("Backfilled translation").assertIsDisplayed()
    }

    @Test
    fun downloadViewerUsesAndPersistsGlobalShowNotesSetting() {
        val record = record()
        val note = Note(1, record.postId, 20, 20, 120, 120, true, "Persisted toggle translation")
        val settings = (context.applicationContext as net.exyz.app.ExyzApp).appContainer.settingsRepository
        val original = runBlocking { settings.currentSettings().showNotes }
        settings.setShowNotes(false)
        try {
            compose.waitUntil(5_000) { !settings.settings.value.showNotes }
            compose.setContent {
                val appSettings by settings.settings.collectAsState()
                ExyzTheme {
                    DownloadsScreenContent(
                        site = Site.E621,
                        filter = DownloadFilter(),
                        policy = PoolReadingPolicy(false, Blacklist(""), offlineOnly = true),
                        snackbar = remember { SnackbarHostState() },
                        onOpenDetails = {},
                        onOpenPool = { _, _ -> },
                        readingProgress = emptyMap(),
                        allRecords = mapOf(record.key to record),
                        speeds = emptyMap(),
                        noteActions = DownloadNoteActions(
                            loadOfflineNotes = { listOf(note) },
                            showNotes = appSettings.showNotes,
                            onToggleShowNotes = settings::setShowNotes,
                        ),
                    )
                }
            }

            openViewer(record)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(context.getString(R.string.show_notes))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1))
                .assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.show_notes)).performClick()
            compose.waitUntil(5_000) { settings.settings.value.showNotes }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(context.getString(R.string.note_item, 1))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(context.getString(R.string.note_item, 1)).performClick()
            compose.onNodeWithText("Persisted toggle translation").assertIsDisplayed()
        } finally {
            settings.setShowNotes(original)
        }
    }

    private fun openViewer(record: DownloadRecord) {
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNode(
            hasText(context.getString(R.string.download_view)) and hasAnyAncestor(isPopup()),
        ).performClick()
        compose.waitForIdle()
    }

    private fun record(
        width: Int? = 400,
        height: Int? = 400,
        hasNotes: Boolean? = true,
    ): DownloadRecord {
        val file = File(context.cacheDir, "offline_notes_${System.nanoTime()}.png")
        file.writeBytes(Base64.decode(ONE_PIXEL_PNG, Base64.DEFAULT))
        tempFiles += file
        return DownloadRecord(
            site = Site.E621.id,
            postId = 201,
            filename = file.name,
            mime = "image/png",
            sourceUrl = "https://static.example.org/201.png",
            artists = listOf("Artist"),
            ext = "png",
            location = DownloadLocation.PRIVATE,
            state = DownloadState.DONE,
            localUri = Uri.fromFile(file).toString(),
            rating = "s",
            width = width,
            height = height,
            hasNotes = hasNotes,
        )
    }

    private companion object {
        const val ONE_PIXEL_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    }
}
