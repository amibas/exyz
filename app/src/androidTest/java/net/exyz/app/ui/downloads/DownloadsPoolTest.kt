package net.exyz.app.ui.downloads

import net.exyz.app.model.PoolReadingPolicy
import android.text.format.Formatter
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import net.exyz.app.model.Blacklist
import net.exyz.app.model.ReadingProgress
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.DownloadGrouping
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.data.DownloadPauseReason
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.PoolMembership
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Site
import net.exyz.app.ui.theme.ExyzTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DownloadsPoolTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun galleryDownloadsReadsRoomNotesAndMissingNotesWithoutAnySiteRequest() {
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads()
            val restoration = StateRestorationTester(compose)
            restoration.setContent { gallery.Show(AppRoute.Downloads) }
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Local chapter").fetchSemanticsNodes().isNotEmpty() }
            // Feed initialization is independent of the strict Downloads reader.
            compose.runOnIdle { gallery.requests.clear() }
            compose.onNodeWithText("Local chapter").performClick()
            val note = context.getString(R.string.note_item, 65)
            compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note).performClick()
            compose.onNodeWithText("Saved translation").assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).performClick()
            compose.waitUntil(8_000) { gallery.progress().lastPostId == 66L }
            val before = gallery.progress()
            restoration.emulateSavedInstanceStateRestore()
            val number = context.getString(R.string.artwork_page_number, 66, 100)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(number).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(number).assertIsDisplayed()
            val open = SemanticsMatcher("Open local page") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == context.getString(R.string.open_image)
            }
            compose.waitUntil(8_000) { compose.onAllNodes(open).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).performSemanticsAction(SemanticsActions.OnClick)
            val close = context.getString(R.string.close_image_viewer)
            compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(R.string.retry_notes)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.download_refresh_notes)).assertDoesNotExist()
            compose.onNodeWithContentDescription(close).performClick()
            assertEquals(before, gallery.progress())
            compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Local chapter").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(gallery.requests.toString(), gallery.requests.isEmpty())
        }
    }
    @Test
    fun downloadedPoolReaderShowsCachedNoticeUntilAccessIsDenied() {
        PoolGalleryFixture().use { gallery ->
            gallery.openOfflineAccount()
            gallery.seedDownloads()
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Local chapter").fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle { gallery.requests.clear() }
            compose.onNodeWithText("Local chapter").performClick()
            val note = context.getString(R.string.note_item, 65)
            compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(note).fetchSemanticsNodes().isNotEmpty() }
            val notice = context.getString(R.string.pref_cached_filter)
            compose.onNodeWithText(notice).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.artwork_next_page)).assertIsNotEnabled()
            compose.waitUntil(5_000) { gallery.progress().updatedAt > 1L }
            val progress = gallery.progress()
            assertEquals(65L, progress.lastPostId)
            assertTrue(gallery.requests.toString(), gallery.requests.isEmpty())

            compose.runOnIdle { gallery.denyAccess() }
            val denied = context.getString(R.string.denied)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(denied).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(denied).assertIsDisplayed()
            compose.onNodeWithContentDescription(note).assertDoesNotExist()
            compose.onNodeWithText(notice).assertDoesNotExist()
            assertEquals(progress, gallery.progress())
        }
    }

    @Test
    fun poolCardShowsFailureCountAndInlineActionsWhileBodyOpensReader() {
        val records = listOf(
            record(101L, DownloadState.DONE, "First", 0).copy(location = DownloadLocation.PRIVATE),
            record(102L, DownloadState.FAILED, "Second", 1),
            record(103L, DownloadState.DONE, "Third", 2),
        )
        val group = DownloadPoolGroup(
            site = Site.E621,
            poolId = 48L,
            name = "Forest Walk",
            records = records,
            matchCount = records.size,
        )
        var opened = 0
        var details = 0
        var retried = 0
        var exported = 0
        var deleted = 0
        compose.setContent {
            ExyzTheme {
                DownloadPoolRow(
                    group = group,
                    speed = 0L,
                    canRead = true,
                    onOpen = { opened++ },
                    onViewDetails = { details++ },
                    onRetryFailed = { retried++ },
                    onExport = { exported++ },
                    exportEnabled = true,
                    onDelete = { deleted++ },
                    mediaAllowed = { true },
                )
            }
        }

        val summary = context.resources.getQuantityString(R.plurals.download_pool_summary_failed, 1, 2, 3, 1)
        compose.onNode(hasText("Forest Walk") and hasText(summary)).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.onAllNodes(hasClickAction()).assertCountEquals(4)
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_failed, 1)).performClick()
        compose.runOnIdle { assertEquals(1, retried) }
        compose.onNodeWithText(context.getString(R.string.download_view_details)).performClick()
        compose.runOnIdle { assertEquals(1, details) }
        compose.onNodeWithText("Forest Walk").performClick()
        compose.runOnIdle { assertEquals(1, opened) }

        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNode(hasText(context.getString(R.string.download_pool_retry_failed_action)))
            .assertIsDisplayed()
        compose.onNode(
            hasText(context.getString(R.string.download_view_details)) and hasAnyAncestor(isPopup()),
        ).performClick()
        compose.runOnIdle { assertEquals(2, details) }
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_failed_action)).performClick()
        compose.runOnIdle {
            assertEquals(2, retried)
            assertEquals(0, deleted)
        }
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_export)).performClick()
        compose.runOnIdle { assertEquals(1, exported) }
    }

    @Test
    fun poolCardOverflowAlwaysIncludesViewDetailsWithoutFailures() {
        val records = listOf(
            record(101L, DownloadState.DONE, "First", 0),
            record(102L, DownloadState.DONE, "Second", 1),
        )
        val group = DownloadPoolGroup(
            site = Site.E621,
            poolId = 48L,
            name = "Forest Walk",
            records = records,
            matchCount = records.size,
        )
        compose.setContent {
            ExyzTheme {
                DownloadPoolRow(
                    group, 0L, canRead = true, onOpen = {}, onViewDetails = {}, onRetryFailed = {},
                    onExport = {}, exportEnabled = true, onDelete = {},
                    mediaAllowed = { true },
                )
            }
        }

        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.download_pool_summary, 2, 2, 2))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_failed_action))
            .assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_view_details)).assertDoesNotExist()

        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNode(
            hasText(context.getString(R.string.download_view_details)) and hasAnyAncestor(isPopup()),
        ).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_failed_action))
            .assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_export)).assertDoesNotExist()
    }

    @Test
    fun activeSearchSkipsAnUnavailableMatchAndRespectsRevocation() {
        val records = listOf(
            record(101, DownloadState.DONE, "Shared", 0),
            record(103, DownloadState.DONE, "Shared", 2),
        ).associateBy { it.key }
        var revoked by mutableStateOf(emptySet<Long>())
        val opened = mutableListOf<Pair<Long, Long>>()
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    Site.E621, DownloadFilter(query = "Shared"), PoolReadingPolicy(true, Blacklist(""), offlineOnly = true, revokedIds = revoked), remember { SnackbarHostState() },
                    onOpenDetails = {}, onOpenPool = { pool, post -> opened += pool to post },
                    readingProgress = emptyMap(), allRecords = records, speeds = emptyMap(),
                    displayUri = { item ->
                        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
                        item.localUri.takeIf { item.postId != 101L }
                    },
                )
            }
        }
        fun openWithAction(label: Int) {
            val action = context.getString(label)
            val row = hasText("Forest Walk") and SemanticsMatcher(action) {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == action
            }
            compose.waitUntil(5_000) { compose.onAllNodes(row).fetchSemanticsNodes().size == 1 }
            compose.onNode(row).performClick()
        }
        openWithAction(R.string.open_reader)
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf(48L to 103L), opened)
            revoked = setOf(103L)
        }
        openWithAction(R.string.download_view_details)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.download_pool_read)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.download_pool_read)).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(48L to 103L), opened) }
    }

    @Test
    fun downloadsResumesUnfilteredAndJumpsToAnActiveSearchMatch() {
        val records = listOf(
            record(101, DownloadState.DONE, "First", 0),
            record(103, DownloadState.DONE, "Third", 2),
        ).associateBy { it.key }
        var filter by mutableStateOf(DownloadFilter())
        val opened = mutableListOf<Pair<Long, Long>>()
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    Site.E621, filter, PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), remember { SnackbarHostState() },
                    onOpenDetails = {}, onOpenPool = { pool, post -> opened += pool to post },
                    readingProgress = mapOf(48L to ReadingProgress(Site.E621, 48, 103, 2, 3, false, 10)),
                    allRecords = records, speeds = emptyMap(),
                )
            }
        }
        compose.onNodeWithText("Forest Walk").performClick()
        compose.waitUntil(5000) { opened.size == 1 }
        compose.runOnIdle { filter = DownloadFilter(query = "First") }
        compose.onNodeWithText("Forest Walk").performClick()
        compose.waitUntil(5000) { opened.size == 2 }
        compose.runOnIdle {
            assertEquals(listOf(48L to 103L, 48L to 101L), opened)
            filter = DownloadFilter(query = "other")
        }
        compose.onNodeWithText("Forest Walk").assertDoesNotExist()
        compose.runOnIdle { filter = DownloadFilter(grouping = DownloadGrouping.SINGLE) }
        compose.onNodeWithText("Forest Walk").assertDoesNotExist()
    }

    @Test
    fun sharedPostAppearsInBothPoolsAndSearchOpensSelectedPool() {
        val shared = record(101, DownloadState.DONE, "Shared", 1).copy(
            standalone = true,
            memberships = listOf(
                PoolMembership(48, "Forest Walk", 1, 3),
                PoolMembership(49, "River Walk", 0, 2),
            ),
        )
        var filter by mutableStateOf(DownloadFilter())
        val opened = mutableListOf<Pair<Long, Long>>()
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    Site.E621, filter, PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), remember { SnackbarHostState() },
                    onOpenDetails = {}, onOpenPool = { pool, post -> opened += pool to post },
                    readingProgress = emptyMap(), allRecords = mapOf(shared.key to shared), speeds = emptyMap(),
                )
            }
        }
        compose.onNodeWithText("Forest Walk").assertIsDisplayed()
        compose.onNodeWithText("River Walk").assertIsDisplayed()
        compose.onNodeWithText("Shared").assertIsDisplayed()
        compose.runOnIdle { filter = DownloadFilter(query = "River Walk") }
        compose.onNodeWithText("Forest Walk").assertDoesNotExist()
        compose.onNodeWithText("River Walk").performClick()
        compose.waitUntil(5000) { opened.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(49L to 101L), opened) }
    }

    @Test
    fun sharedPoolDeletionExplainsRetainedMediaAndHiddenPageCannotBeExported() {
        val shared = record(101, DownloadState.DONE, "Hidden", 0).copy(
            rating = "e",
            location = DownloadLocation.PRIVATE,
            memberships = listOf(
                PoolMembership(48, "Forest Walk", 0, 1),
                PoolMembership(49, "River Walk", 0, 1),
            ),
        )
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    Site.E621, DownloadFilter(), PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), remember { SnackbarHostState() },
                    onOpenDetails = {}, onOpenPool = { _, _ -> error("Hidden page opened") },
                    readingProgress = emptyMap(), allRecords = mapOf(shared.key to shared), speeds = emptyMap(),
                )
            }
        }
        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(context.getString(R.string.download_export)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_delete_pool_retained, shared.filename), substring = true)
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
        compose.onNodeWithText("Forest Walk").performClick()
        compose.onNodeWithText(context.getString(R.string.download_pool_read)).assertIsNotEnabled()
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_share_file)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_export)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_delete_message, shared.filename))
            .assertIsDisplayed()
    }

    @Test
    fun failedAndFilteredPoolsStayManageableAndReadIsDisabled() {
        var records by mutableStateOf(listOf(
            record(101, DownloadState.DOWNLOADING, "First", 0),
            record(102, DownloadState.FAILED, "Second", 1),
        ).associateBy { it.key })
        compose.setContent {
            ExyzTheme {
                DownloadsScreenContent(
                    Site.E621, DownloadFilter(), PoolReadingPolicy(true, Blacklist(""), offlineOnly = true), remember { SnackbarHostState() },
                    onOpenDetails = {}, onOpenPool = { _, _ -> error("No readable post") },
                    readingProgress = emptyMap(), allRecords = records, speeds = emptyMap(),
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_failed, 1)).assertIsDisplayed()
        compose.onNodeWithText("Forest Walk").performClick()
        compose.onNodeWithText(context.getString(R.string.download_pool_read)).assertIsNotEnabled()
        compose.runOnIdle {
            records = listOf(record(101, DownloadState.DONE, "First", 0).copy(rating = "e")).associateBy { it.key }
        }
        compose.onNodeWithText(context.getString(R.string.download_pool_read)).assertIsNotEnabled()
    }

    @Test
    fun poolDetailsListsItemsInOrderAndTriggersHeaderAndPerItemActions() {
        var records by mutableStateOf(
            listOf(
                record(101L, DownloadState.DONE, "First", 0).copy(location = DownloadLocation.PRIVATE),
                record(102L, DownloadState.FAILED, "Second", 1).copy(location = DownloadLocation.PRIVATE),
                record(103L, DownloadState.DOWNLOADING, "Third", 2),
            ),
        )
        var readPool = 0
        var retryAll = 0
        var exportedPool = 0
        var exportedId: Long? = null
        var sharedId: Long? = null
        var retriedId: Long? = null
        var cancelledId: Long? = null
        var deletedId: Long? = null
        compose.setContent {
            ExyzTheme {
                PoolDownloadDetailsView(
                    title = "Forest Walk",
                    records = records,
                    speeds = emptyMap(),
                    mediaAllowed = { true },
                    onBack = {},
                    onReadPool = { readPool++ },
                    onRetryAllFailed = { retryAll++ },
                    onExportPool = { exportedPool++ },
                    onExport = { exportedId = it.postId },
                    exportEnabled = true,
                    onShare = { sharedId = it.postId },
                    onRetry = { retriedId = it.postId },
                    onCancel = { cancelledId = it.postId },
                    onOpen = {},
                    onOpenExternal = {},
                    onDetails = {},
                    onDelete = { removed ->
                        deletedId = removed.postId
                        records = records.filterNot { it.key == removed.key }
                    },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.download_pool_details_title))
            .assertIsDisplayed()
        val tops = listOf("First", "Second", "Third").map { title ->
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top
        }
        assertTrue(tops == tops.sorted())
        compose.onNodeWithText(context.getString(R.string.download_status_done)).assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.download_pool_read)).performClick()
        compose.runOnIdle { assertEquals(1, readPool) }
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_all_failed)).performClick()
        compose.runOnIdle { assertEquals(1, retryAll) }
        val exportLabel = context.getString(R.string.download_export)
        compose.onNodeWithText(exportLabel).performClick()
        compose.runOnIdle { assertEquals(1, exportedPool) }

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[0].performClick()
        compose.onNode(hasText(exportLabel) and hasAnyAncestor(isPopup())).performClick()
        compose.runOnIdle { assertEquals(101L, exportedId) }
        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(context.getString(R.string.download_share_file)).performClick()
        compose.runOnIdle { assertEquals(101L, sharedId) }

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[1].performClick()
        compose.onNodeWithText(context.getString(R.string.download_retry)).performClick()
        compose.runOnIdle { assertEquals(102L, retriedId) }

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[0].performClick()
        compose.onNodeWithText(context.getString(R.string.download_delete)).performClick()
        compose.runOnIdle { assertEquals(101L, deletedId) }
        compose.waitForIdle()
        compose.onNodeWithText("First").assertDoesNotExist()

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[1].performClick()
        compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(103L, cancelledId) }
    }

    @Test
    fun publicOnlyPoolOffersShareForCompletedMembersAndNoExportOrRetry() {
        var sharedId: Long? = null
        val size = 1_200_000L
        compose.setContent {
            ExyzTheme {
                PoolDownloadDetailsView(
                    title = "Forest Walk",
                    records = listOf(record(101L, DownloadState.DONE, "First", 0).copy(totalBytes = size)),
                    speeds = emptyMap(),
                    mediaAllowed = { true },
                    onBack = {},
                    onReadPool = {},
                    onRetryAllFailed = {},
                    onExportPool = {},
                    onExport = {},
                    exportEnabled = true,
                    onShare = { sharedId = it.postId },
                    onRetry = {},
                    onCancel = {},
                    onOpen = {},
                    onOpenExternal = {},
                    onDetails = {},
                    onDelete = {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.download_pool_retry_all_failed)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_pool_read)).assertIsDisplayed()
        val completed = context.getString(R.string.download_status_done)
        val formattedSize = Formatter.formatShortFileSize(context, size)
        compose.onNodeWithText("$completed · $formattedSize").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.download_export)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.download_export)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.download_share_file)).performClick()
        compose.runOnIdle { assertEquals(101L, sharedId) }
    }

    @Test
    fun pausedDownloadsShowWaitingToRetryInPoolDetailsAndPoolCard() {
        val paused = record(101L, DownloadState.DOWNLOADING, "First", 0).copy(
            progress = 0.81f,
            pauseReason = DownloadPauseReason.WAITING_TO_RETRY,
        )
        val group = DownloadPoolGroup(
            site = Site.E621,
            poolId = 48L,
            name = "Forest Walk",
            records = listOf(paused),
            matchCount = 1,
        )
        compose.setContent {
            ExyzTheme {
                androidx.compose.foundation.layout.Column {
                    DownloadPoolRow(
                        group = group,
                        speed = 0L,
                        canRead = group.records.any { it.state == DownloadState.DONE },
                        onOpen = {},
                        onViewDetails = {},
                        onRetryFailed = {},
                        onExport = {},
                        exportEnabled = true,
                        onDelete = {},
                        mediaAllowed = { true },
                    )
                    PoolDownloadDetailsView(
                        title = "Forest Walk",
                        records = listOf(paused),
                        speeds = emptyMap(),
                        mediaAllowed = { true },
                        onBack = {},
                        onReadPool = {},
                        onRetryAllFailed = {},
                        onExportPool = {},
                        onExport = {},
                        exportEnabled = true,
                        onShare = {},
                        onRetry = {},
                        onCancel = {},
                        onOpen = {},
                        onOpenExternal = {},
                        onDetails = {},
                        onDelete = {},
                    )
                }
            }
        }
        val retryLabel = context.getString(R.string.download_paused_retry)
        val summary = context.resources.getQuantityString(R.plurals.download_pool_summary, 0, 0, 1)
        compose.onNodeWithText("$summary · $retryLabel").assertIsDisplayed()
        compose.onNodeWithText("$retryLabel · 81%").assertIsDisplayed()
    }

    @Test
    fun completedSingleImageMenuRefreshesNotes() {
        val single = record(201L, DownloadState.DONE, "Single", 0).copy(
            filename = "e621_201_single.jpg",
            relativePath = "singles/e621_201_single.jpg",
            poolId = null,
            poolName = null,
            poolPosition = null,
            poolPostCount = null,
            standalone = true,
            memberships = emptyList(),
        )
        var refreshedId: Long? = null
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
                    allRecords = mapOf(single.key to single),
                    speeds = emptyMap(),
                    noteActions = DownloadNoteActions(
                        refreshPost = { record ->
                            refreshedId = record.postId
                            OfflineNotesRefreshResult(updated = 1)
                        },
                        refreshPool = { OfflineNotesRefreshResult(skipped = 1) },
                    ),
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
        compose.onNode(
            hasText(context.getString(R.string.download_refresh_notes)) and hasAnyAncestor(isPopup()),
        ).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(201L, refreshedId) }
    }

    @Test
    fun poolCardAndDetailsOfferRefreshNotesActions() {
        val records = listOf(
            record(101L, DownloadState.DONE, "First", 0),
            record(102L, DownloadState.DONE, "Second", 1),
        )
        val group = DownloadPoolGroup(
            site = Site.E621,
            poolId = 48L,
            name = "Forest Walk",
            records = records,
            matchCount = records.size,
        )
        var poolRefresh = 0
        var itemRefresh: Long? = null
        compose.setContent {
            ExyzTheme {
                androidx.compose.foundation.layout.Column {
                    DownloadPoolRow(
                        group = group,
                        speed = 0L,
                        canRead = group.records.any { it.state == DownloadState.DONE },
                        onOpen = {},
                        onViewDetails = {},
                        onRetryFailed = {},
                        onExport = {},
                        exportEnabled = true,
                        onDelete = {},
                        mediaAllowed = { true },
                        onRefreshNotes = { poolRefresh++ },
                    )
                    PoolDownloadDetailsView(
                        title = "Forest Walk",
                        records = records,
                        speeds = emptyMap(),
                        mediaAllowed = { true },
                        onBack = {},
                        onReadPool = {},
                        onRetryAllFailed = {},
                        onExportPool = {},
                        onExport = {},
                        exportEnabled = true,
                        onShare = {},
                        onRetry = {},
                        onCancel = {},
                        onOpen = {},
                        onOpenExternal = {},
                        onDetails = {},
                        onDelete = {},
                        onRefreshNotes = { itemRefresh = it.postId },
                        onRefreshPoolNotes = { poolRefresh++ },
                    )
                }
            }
        }
        val refreshLabel = context.getString(R.string.download_refresh_notes)

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[0].performClick()
        compose.onNode(hasText(refreshLabel) and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, poolRefresh) }

        compose.onNodeWithText(refreshLabel).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(2, poolRefresh) }

        compose.onAllNodesWithContentDescription(context.getString(R.string.more_actions))[1].performClick()
        compose.onNode(hasText(refreshLabel) and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(101L, itemRefresh) }
    }

    private fun record(
        postId: Long,
        state: DownloadState,
        artist: String,
        position: Int,
    ) = DownloadRecord(
        site = "e621",
        postId = postId,
        filename = "00${position + 1}_e621_${postId}_${artist.lowercase()}.jpg",
        mime = "image/jpeg",
        sourceUrl = "https://static.example.org/$postId.jpg",
        artists = listOf(artist),
        ext = "jpg",
        location = DownloadLocation.DOWNLOADS,
        state = state,
        relativePath = "pools/e621_48_Forest_Walk/00${position + 1}_e621_${postId}_${artist.lowercase()}.jpg",
        createdAt = postId,
        updatedAt = postId,
        poolId = 48L,
        poolName = "Forest Walk",
        poolPosition = position,
        rating = "s",
        localUri = if (state == DownloadState.DONE) "file:///pool/$postId.jpg" else null,
    )
}
