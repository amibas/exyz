package net.exyz.app.ui.pools

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.exyz.app.R
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.data.ArtworkPool
import net.exyz.app.data.PoolDownloadFeedback
import net.exyz.app.data.PoolDownloadReady
import net.exyz.app.data.PoolStartResult
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site
import net.exyz.app.state.PoolDetailController
import net.exyz.app.ui.post.PoolDownloadAction
import net.exyz.app.ui.post.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class PoolDetailScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun coldDetailKeepsPage65UntilTheReaderChoosesAndSettlesPage66() {
        PoolGalleryFixture().use { gallery ->
            gallery.seedDownloads(includeSaved = false)
            gallery.timeout = true
            composeRule.setContent { gallery.Show(AppRoute.PoolDetail(42)) }
            val loading = context.getString(R.string.pool_detail_loading)
            composeRule.waitUntil(8_000) { composeRule.onAllNodesWithText(loading).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onAllNodesWithText("Saved chapter").onFirst().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.pool_detail_empty)).assertDoesNotExist()
            gallery.orderReady.complete(Unit)
            val resume = context.getString(R.string.pool_detail_continue_reading, 65, 100)
            composeRule.waitUntil(8_000) { composeRule.onAllNodes(hasText(resume) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText(resume).performClick()
            val alternative = context.getString(R.string.pool_detail_open_alternative, 66)
            composeRule.waitUntil(8_000) { composeRule.onAllNodesWithText(alternative).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText(context.getString(R.string.pool_detail_target_failed, 65)).assertIsDisplayed()
            assertEquals(65L, gallery.progress().lastPostId)
            composeRule.onNodeWithText(alternative).performClick()
            composeRule.waitUntil(8_000) { gallery.progress().lastPostId == 66L }
            composeRule.onNodeWithText(context.getString(R.string.artwork_page_number, 66, 100)).assertIsDisplayed()
            assertEquals(65, gallery.progress().lastPageIndex)
            assertFalse(gallery.progress().completed)
        }
    }
    @Test
    fun unresolvedBookmarkSummaryShowsSavedDetailsInsteadOfEmptyPool() {
        val summary = PoolSummary(19, "Saved hundred", "", "series", true, 100, emptyList(), summaryOnly = true)
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = postBatch { emptyList() })
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = summary,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    loadingPool = true,
                    back = {},
                    openPost = {},
                )
            }
        }
        composeRule.onAllNodesWithText("Saved hundred").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_loading)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_empty)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading)).assertIsNotEnabled()
    }

    @Test
    fun filteredFirstBatchKeepsLoadMoreAndStartReadingSearchesForward() {
        val queries = mutableListOf<String>()
        val pool = PoolSummary(20, "filtered_search", "", "series", true, 4, listOf(1, 2, 3, 4))
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                queries += query
                query.removePrefix("id:").split(",").map { raw ->
                    val id = raw.toLong()
                    post(id, rating = if (id >= 3L) "s" else "e")
                }
            },
            batchSize = 2,
        )
        var started: Long? = null
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(safe = true),
                    policy = PoolReadingPolicy(true, Blacklist("")),
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_load_more)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading))
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle {
            assertEquals(3L, started)
            assertEquals(listOf("id:1,2", "id:3,4"), queries)
        }
    }

    @Test
    fun continueReadingOnDistantPageKeepsGridScrollPosition() {
        val ids = (1L..100L).toList()
        val pool = PoolSummary(26, "long_pool", "", "series", true, 100, ids)
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                query.removePrefix("id:").split(",").map { post(it.toLong()) }
            },
            batchSize = 12,
        )
        var started: Long? = null
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 26, 65, 64, 100, false, 10)
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    readingProgress = progress,
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_continue_reading, 65, 100))
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle {
            assertEquals(65L, started)
            assertEquals((1L..12L) + (61L..72L), controller.state.value.visiblePosts.map(Post::id))
        }
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
    }

    @Test
    fun creatorOpensTheNumericAccountEvenWithAnOldName() {
        val pool = PoolSummary(9, "Pool", "", "series", true, 0, emptyList(), creatorName = "Old", creatorId = 77)
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = postBatch { emptyList() })
        var opened: Long? = null
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = {},
                    openProfile = { id, _ -> opened = id })
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.user_profile_creator, "Old")).performClick()
        composeRule.runOnIdle { assertEquals(77L, opened) }
    }

    @Test
    fun rendersHeaderMetadataAndCollapsibleRichDescription() {
        val pool = PoolSummary(
            id = 9,
            name = "chapter_one",
            description = "Intro paragraph\n[quote]Quoted line[/quote]\n[section,expanded=Notes]Section body[/section]",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(1, 2, 3),
            updatedAt = "2026-01-02T03:04:05Z",
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(1), post(2), post(3)) },
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = {})
            }
        }

        composeRule.onAllNodesWithText("chapter one").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pools_series)).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.pools_post_count, 3, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_updated, "").trim(), substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.description_title)).assertIsDisplayed()
        composeRule.onNodeWithText("Intro paragraph").assertIsDisplayed()
        composeRule.onNodeWithText("Quoted line").assertIsDisplayed()
        composeRule.onNodeWithText("Notes").assertIsDisplayed()
        composeRule.onNodeWithText("Section body").assertIsDisplayed()

        fun toggle(state: Int, action: Int) {
            val title = context.getString(R.string.description_title)
            val header = composeRule.onNodeWithText(title).assertTextEquals(title)
            val config = header.fetchSemanticsNode().config
            assertEquals(Role.Button, config[SemanticsProperties.Role])
            assertEquals(context.getString(state), config[SemanticsProperties.StateDescription])
            assertEquals(context.getString(action), config[SemanticsActions.OnClick].label)
            header.performClick()
        }
        toggle(R.string.description_expanded, R.string.tag_collapse)
        composeRule.onNodeWithText("Intro paragraph").assertDoesNotExist()
        toggle(R.string.description_collapsed, R.string.tag_expand)
        composeRule.onNodeWithText("Intro paragraph").assertIsDisplayed()
    }

    @Test
    fun rendersPostsInPoolOrderAndOpensArtworkDetail() {
        val pool = PoolSummary(
            id = 11,
            name = "ordered_pool",
            description = "",
            category = "collection",
            isActive = true,
            postCount = 3,
            postIds = listOf(3, 1, 2),
        )
        val posts = listOf(post(1), post(2), post(3))
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { posts },
        )
        var openedPost: Long? = null

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    display = GalleryDisplaySettings(
                        columns = 2,
                        imageHeightPercent = 70,
                        uniformImageHeight = true,
                    ),
                    back = {},
                    openPost = { openedPost = it.id },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pools_collection)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.description_title)).assertDoesNotExist()
        composeRule.onNodeWithText("Artist 3").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()

        val first = composeRule.onNodeWithText("Artist 3").fetchSemanticsNode().boundsInRoot
        val second = composeRule.onNodeWithText("Artist 1").fetchSemanticsNode().boundsInRoot
        val third = composeRule.onNodeWithText("Artist 2").fetchSemanticsNode().boundsInRoot
        assertComesBefore(first, second)
        assertComesBefore(second, third)

        composeRule.onNodeWithText("Artist 1").performClick()
        composeRule.runOnIdle { assertEquals(1L, openedPost) }
    }

    @Test
    fun offlineThumbnailsDoNotEnterBookmarkOrFolderMetadata() {
        val pool = PoolSummary(11, "offline", "", "series", true, 1, listOf(1))
        val portable = post(1).copy(preview = "", sample = "", original = "https://example.org/1.jpg")
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = postBatch { error("offline") })
        var bookmarked: Post? = null
        var picked: Post? = null
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool, Site.E621, controller, downloadAction(), back = {}, openPost = {},
                    localPosts = listOf(portable), localDisplayUris = mapOf(1L to "content://local/private"),
                    bookmark = { bookmarked = it }, chooseBookmarkFolder = { picked = it },
                )
            }
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.save)).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.save)).performTouchInput { longClick() }
        composeRule.runOnIdle {
            assertEquals(portable, bookmarked)
            assertEquals(portable, picked)
        }
    }
    @Test
    fun showsFilteredEmptyStateAndLoadsNextBatchWhenMoreRemain() {
        val pool = PoolSummary(
            id = 12,
            name = "filtered_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 2,
            postIds = listOf(1, 2),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { query ->
                query.removePrefix("id:").split(",").map { id ->
                    post(id.toLong(), rating = if (id == "1") "e" else "s")
                }
            },
            batchSize = 1,
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(safe = true),
                    policy = PoolReadingPolicy(true, Blacklist("")),
                    back = {},
                    openPost = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_filtered_partial)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_load_more)).performClick()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()
    }

    @Test
    fun laterFailureLeavesPartialGridUsableAndRetriesOnlyThatBatch() {
        val pool = PoolSummary(13, "chapters", "", "series", true, 2, listOf(1, 2))
        val queries = mutableListOf<String>()
        var opened: Long? = null
        val retryResult = CompletableDeferred<Unit>()
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), postBatch { query ->
            queries += query
            if (queries.size == 2) throw IOException("timeout")
            if (queries.size == 3) {
                retryResult.await()
                throw IOException("denied")
            }
            listOf(post(query.removePrefix("id:").toLong()))
        }, batchSize = 1)
        lateinit var input: InputModeManager
        composeRule.setContent {
            input = LocalInputModeManager.current
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = { opened = it.id })
            }
        }
        val summary = composeRule.onNodeWithText(context.getString(R.string.append_network))
        summary.assertIsDisplayed().performClick()
        composeRule.onNodeWithText(context.getString(R.string.network_error)).assertIsDisplayed()
        summary.performClick()
        composeRule.onNodeWithText("Artist 1").performClick()
        composeRule.runOnIdle { assertEquals(1L, opened) }
        val label = context.getString(R.string.retry)
        val retry = composeRule.onNodeWithText(label)
        composeRule.runOnIdle { check(input.requestInputMode(InputMode.Keyboard)) }
        retry.performSemanticsAction(SemanticsActions.RequestFocus) { check(it()) }.assertIsFocused()
        retry.performKeyInput { pressKey(Key.Enter) }
        composeRule.runOnIdle { assertEquals(listOf("id:1", "id:2", "id:2"), queries) }
        composeRule.onNodeWithContentDescription(label).assertIsFocused().assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.append_loading)).assertIsDisplayed()
        composeRule.runOnIdle { retryResult.complete(Unit) }
        composeRule.onNodeWithText(context.getString(R.string.append_denied)).assertIsDisplayed()
        retry.assertIsFocused().assertIsEnabled().performClick()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(listOf("id:1", "id:2", "id:2", "id:2"), queries) }
    }
    @Test
    fun showsRetryOnBatchErrorAndRetriesFailedBatch() {
        val pool = PoolSummary(
            id = 13,
            name = "retry_pool",
            description = "",
            category = "collection",
            isActive = true,
            postCount = 2,
            postIds = listOf(1, 2),
        )
        var fail = true
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch {
                if (fail) throw IOException("network")
                listOf(post(1), post(2))
            },
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = {})
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.network_error)).assertIsDisplayed()
        composeRule.runOnIdle { fail = false }
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.onNodeWithText("Artist 1").assertIsDisplayed()
        composeRule.onNodeWithText("Artist 2").assertIsDisplayed()
    }

    @Test
    fun disablesActionsForAnEmptyPool() {
        val pool = PoolSummary(
            id = 21,
            name = "empty_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 0,
            postIds = emptyList(),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { emptyList() },
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = {})
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading))
            .assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_download_pool))
            .assertIsNotEnabled()
    }

    @Test
    fun startReadingDisabledWhenAllPostsAreFilteredOut() {
        val pool = PoolSummary(
            id = 22,
            name = "filtered_start",
            description = "",
            category = "series",
            isActive = true,
            postCount = 2,
            postIds = listOf(1, 2),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(1, rating = "e"), post(2, rating = "q")) },
        )
        var started: Long? = null

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(safe = true),
                    policy = PoolReadingPolicy(true, Blacklist("")),
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading))
            .assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals(null, started) }
    }

    @Test
    fun startReadingLaunchesAtFirstVisiblePostInPoolOrder() {
        val pool = PoolSummary(
            id = 23,
            name = "start_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(3, 1, 2),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(3, rating = "e"), post(1), post(2)) },
        )
        var started: Long? = null

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(safe = true),
                    policy = PoolReadingPolicy(true, Blacklist("")),
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading))
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle { assertEquals(1L, started) }
    }

    @Test
    fun unfinishedProgressShowsContinueAndLaunchesSavedPage() {
        val pool = PoolSummary(
            id = 24,
            name = "resume_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(1, 2, 3),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(1), post(2), post(3)) },
        )
        var started: Long? = null
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 24, 2, 1, 3, false, 10)

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    readingProgress = progress,
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_continue_reading, 2, 3))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNode(androidx.compose.ui.test.isSelected(), useUnmergedTree = true).assertExists()
        composeRule.runOnIdle { assertEquals(2L, started) }
    }

    @Test
    fun offlineLabelKeepsOriginalPagePositionAndFilteredDownloadsShowTheRightEmptyState() {
        val summary = PoolSummary(25, "offline_pool", "", "series", true, 10, listOf(90))
        val controller = PoolDetailController(CoroutineScope(Dispatchers.Unconfined), loadBatch = postBatch { error("Offline") })
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 25, 90, 8, 10, false, 10)
        val filtered = androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = summary, site = Site.E621, controller = controller, downloadAction = downloadAction(),
                    readingProgress = progress, localPosts = if (filtered.value) emptyList() else listOf(post(90)),
                    localPositions = mapOf(90L to 8), localPagesFiltered = filtered.value,
                    back = {}, openPost = {},
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_continue_reading, 9, 10)).assertIsDisplayed()
        composeRule.runOnIdle { filtered.value = true }
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_filtered_all)).assertIsDisplayed()
    }

    @Test
    fun completedProgressShowsStartReadingAndRestartsAtFirstVisiblePage() {
        val pool = PoolSummary(
            id = 25,
            name = "completed_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(1, 2, 3),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(1), post(2), post(3)) },
        )
        var started: Long? = null
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 25, 3, 2, 3, true, 10)

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    readingProgress = progress,
                    back = {},
                    openPost = {},
                    onStartReading = { started = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading))
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(1L, started) }
    }

    @Test
    fun downloadPoolRunsWholePoolFlowIgnoresDuplicateTapsAndReportsQueuedFeedback() {
        val pool = PoolSummary(
            id = 31,
            name = "download_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 3,
            postIds = listOf(3, 1, 2),
        )
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = postBatch { listOf(post(1), post(2), post(3)) },
        )
        val gate = CompletableDeferred<Unit>()
        val queries = mutableListOf<String>()
        val feedbacks = mutableListOf<PoolDownloadFeedback>()
        var startCalls = 0
        var queued: Triple<Long, String, List<Long>>? = null
        val download = PoolDownloadAction(
            scope = CoroutineScope(Dispatchers.Unconfined),
            loadPool = { error("must reuse detail Pool metadata") },
            loadRelated = { query ->
                queries += query
                gate.await()
                listOf(post(2), post(1, rating = "e"), post(3, tags = listOf("fox")))
            },
            policy = { PoolReadingPolicy(true, Blacklist("fox")) },
            needsStoragePermission = { false },
            startPool = { ready ->
                startCalls++
                queued = Triple(ready.poolId, ready.pool.name, ready.posts.map { it.id })
                PoolStartResult(ready.posts.size, 0)
            },
            requestStoragePermission = { error("permission not required") },
            report = { feedbacks += it },
            io = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = download,
                    policy = PoolReadingPolicy(true, Blacklist("fox")),
                    back = {},
                    openPost = {},
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_download_pool)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_downloading_pool))
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.runOnIdle { download.download(pool.id, ArtworkPool(pool.name, pool.postIds)) }
        assertEquals(1, queries.size)

        composeRule.runOnIdle { gate.complete(Unit) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_download_pool))
            .assertIsEnabled()
            .assertIsDisplayed()
        composeRule.runOnIdle {
            assertFalse(download.loading)
            assertEquals(1, queries.size)
            assertEquals(1, startCalls)
            assertEquals(Triple(31L, "download_pool", listOf(2L)), queued)
            val feedback = feedbacks.single()
            assertEquals(R.plurals.download_pool_queued, feedback.messageRes)
            assertEquals(listOf(1), feedback.args)
            assertEquals(context.resources.getQuantityString(R.plurals.download_pool_queued, 1, 1), feedback.text(context.resources))
        }
    }

    @Test
    fun firstBatchTimeoutOffersTheVerifiedLocalTargetEvenWithoutGridResults() {
        val pool = PoolSummary(44, "Only", "", "series", true, 1, listOf(65))
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined), postBatch { throw java.net.SocketTimeoutException() },
            loadLocalEvidence = { mapOf(65L to net.exyz.app.model.PoolLocalEvidence.Complete("s", setOf("comic"))) },
        )
        var opened: Long? = null
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), back = {}, openPost = {}, onStartReading = { opened = it })
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_partial)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_start_reading)).assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(65L, opened) }
    }

    @Test
    fun omittedOnlyPageStillSupportsContinueAndExplicitRetry() {
        val pool = PoolSummary(44, "Only", "", "series", true, 1, listOf(65))
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 44, 65, 0, 1, false, 1)
        var confirmations = 0
        var opened: Long? = null
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined), postBatch { emptyList() },
            confirmSinglePost = { id, _ ->
                if (++confirmations == 1) net.exyz.app.model.PoolOnlineEvidence.TransientError()
                else net.exyz.app.model.PoolOnlineEvidence.Available(post(id))
            },
        )
        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(pool, Site.E621, controller, downloadAction(), readingProgress = progress,
                    back = {}, openPost = {}, onStartReading = { opened = it })
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_continue_reading, 1, 1)).assertIsEnabled().performClick()
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()
        composeRule.runOnIdle {
            assertEquals(2, confirmations)
            assertEquals(65L, opened)
        }
    }

    @Test
    fun timeoutRecoveryOffersRetryAndAlternativeWithoutSilentlyAdvancing() {
        val pool = PoolSummary(
            id = 44,
            name = "recovery_pool",
            description = "",
            category = "series",
            isActive = true,
            postCount = 100,
            postIds = (1L..100L).toList(),
        )
        val progress = net.exyz.app.model.ReadingProgress(Site.E621, 44, 65L, 64, 100, false, 10)
        var opened: Long? = null
        val controller = PoolDetailController(
            CoroutineScope(Dispatchers.Unconfined),
            loadBatch = { ids, _ ->
                if (65L in ids) {
                    net.exyz.app.state.PoolBatchFetchResult(
                        postsById = mapOf(66L to post(66L)),
                        failedIds = ids.filter { it != 66L }.toSet(),
                        error = net.exyz.app.data.BridgeException.Network("timeout"),
                    )
                } else {
                    net.exyz.app.state.PoolBatchFetchResult(postsById = ids.associateWith(::post))
                }
            },
            batchSize = 12,
        )

        composeRule.setContent {
            MaterialTheme {
                PoolDetailScreen(
                    pool = pool,
                    site = Site.E621,
                    controller = controller,
                    downloadAction = downloadAction(),
                    readingProgress = progress,
                    back = {},
                    openPost = {},
                    onStartReading = { opened = it },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_continue_reading, 65, 100))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.pool_detail_target_failed, 65))
            .assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(null, opened) }

        composeRule.onNodeWithText(context.getString(R.string.pool_detail_open_alternative, 66))
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(66L, opened) }
    }

    private fun downloadAction(
        loadPool: suspend (Long) -> ArtworkPool? = { null },
        loadRelated: suspend (String) -> List<Post> = { emptyList() },
        safe: Boolean = false,
        rules: Blacklist = Blacklist(""),
        needsStoragePermission: suspend (List<Post>) -> Boolean = { false },
        startPool: suspend (PoolDownloadReady) -> PoolStartResult = { PoolStartResult(0, 0) },
        requestStoragePermission: ((Boolean) -> Unit) -> Unit = { it(true) },
        report: (PoolDownloadFeedback) -> Unit = {},
    ) = PoolDownloadAction(
        scope = CoroutineScope(Dispatchers.Unconfined),
        loadPool = loadPool,
        loadRelated = loadRelated,
        policy = { PoolReadingPolicy(safe, rules) },
        needsStoragePermission = needsStoragePermission,
        startPool = startPool,
        requestStoragePermission = requestStoragePermission,
        report = report,
        io = Dispatchers.Unconfined,
    )

    private fun assertComesBefore(first: Rect, second: Rect) {
        val before = first.top < second.top - 1f ||
            (kotlin.math.abs(first.top - second.top) <= 1f && first.left < second.left)
        assertTrue("expected $first before $second", before)
    }

    private fun post(id: Long, rating: String = "s", tags: List<String> = emptyList()) = Post(
        id = id,
        preview = "",
        sample = "",
        original = "https://example.test/$id.png",
        video = "",
        ext = "png",
        width = 400,
        height = 400,
        score = 0,
        favorites = 0,
        rating = rating,
        artists = listOf("Artist $id"),
        tags = tags,
        description = "",
        favorited = false,
        site = Site.E621,
    )
}

internal fun postBatch(fetch: suspend (String) -> List<Post>): suspend (List<Long>, Long) -> net.exyz.app.state.PoolBatchFetchResult =
    { ids, _ -> net.exyz.app.state.PoolBatchFetchResult.from(ids, fetch(ids.joinToString(",", prefix = "id:")), Site.E621) }
