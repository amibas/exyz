package net.exyz.app.ui

import android.os.Bundle
import android.app.Activity
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.model.SitePreferences
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import org.junit.Assert.*
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Checks deliberate Visits in Room and reports source-specific traversal for the sequence journeys. */
class PostNavigationCharacterizationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    @After fun detach() {
        callbacks?.let { (context.applicationContext as Application).unregisterActivityLifecycleCallbacks(it) }
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun label(id: Int) = context.getString(id)
    private fun evidence(name: String, value: Any?) {
        instrumentation.sendStatus(2, Bundle().apply { putString("postNavigation.$name", value.toString()) })
    }
    private fun awaitOne(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        return compose.onNode(matcher)
    }
    private fun waitText(text: String) = awaitOne(hasText(text))
    private fun waitDetail(id: Long) {
        waitText(label(R.string.hint_post)).assertIsDisplayed()
        awaitOne(hasText("#$id") and !hasClickAction()).assertIsDisplayed()
    }
    private fun open(id: Long) {
        awaitOne(hasText("#$id") and hasClickAction() and isEnabled()).performSemanticsAction(SemanticsActions.OnClick)
        waitDetail(id)
    }
    private fun back() = awaitOne(hasContentDescription(label(R.string.back))).assertIsDisplayed().performClick()
    private val verticalList = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private fun detailControl(text: String): SemanticsNodeInteraction {
        awaitOne(verticalList).performScrollToNode(hasText(text))
        return waitText(text).performScrollTo().assertIsDisplayed()
    }
    private fun neighborState(): String {
        val previous = label(R.string.previous_artwork)
        val next = label(R.string.next_artwork)
        detailControl(previous)
        fun enabled(text: String) = !compose.onNodeWithText(text).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        return "previous=${enabled(previous)},next=${enabled(next)}"
    }
    private fun related(id: Long) {
        val heading = label(R.string.artwork_related)
        detailControl(heading)
        // The same artist row can also contain this Post.
        val row = hasScrollToIndexAction() and hasAnySibling(hasText(heading))
        val card = hasContentDescription("#$id") and hasAnyAncestor(row) and hasClickAction()
        awaitOne(card).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        waitDetail(id)
    }
    private fun waitVisit(g: PostNavigationFixture, id: Long, after: Long = 1_000L) {
        compose.waitUntil(10_000) { g.history().any { it.postId == id && it.viewedAt > after } }
    }

    private fun search(paginated: Boolean) = PostNavigationFixture().use { g ->
        g.pageMode(paginated)
        g.subscribe()
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        assertEquals("previous=false,next=true", neighborState())
        assertEquals(listOf(11L to 1_001L), g.history().map { it.postId to it.viewedAt })
        assertTrue(g.subscriptions().single().readPostIds.isEmpty())
        assertTrue(g.progress().isEmpty())
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(12)
        waitVisit(g, 12)
        back()
        waitText("#11")
        val firstVisit = g.history().first { it.postId == 11L }.viewedAt
        val searchesBeforeRefresh = g.requests.count { "\"search\"" in it && "fox" in it }
        g.order = listOf(11, 13, 12, 14)
        awaitOne(verticalList).performScrollToIndex(0)
        awaitOne(verticalList).performTouchInput { swipeDown() }
        compose.waitUntil(10_000) { g.requests.count { "\"search\"" in it && "fox" in it } > searchesBeforeRefresh }
        waitText("#14")
        open(11)
        waitVisit(g, 11, after = firstVisit)
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(13)
        waitVisit(g, 13)
        assertEquals(listOf(13L to 1_004L, 11L to 1_003L, 12L to 1_002L), g.history().map { it.postId to it.viewedAt })
    }
    @Test fun searchContinuous() = search(false)
    @Test fun searchPaginated() = search(true)

    private fun searchPageBoundary(paginated: Boolean) = PostNavigationFixture().use { g ->
        g.pageMode(paginated)
        g.setPageSize(20)
        g.pagedSearch = true
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        waitText("#11")
        awaitOne(verticalList).performScrollToIndex(19)
        open(30)
        waitVisit(g, 30)
        assertEquals("previous=true,next=false", neighborState())
        if (paginated) assertFalse(g.requests.any { "fox" in it && "\"page\":2" in it })
        g.releaseSearch.countDown()
        back()
        if (paginated) {
            waitText(context.getString(R.string.gallery_page_number, 1)).assertIsDisplayed()
            awaitOne(hasText(label(R.string.gallery_next_page)) and isEnabled()).performSemanticsAction(SemanticsActions.OnClick)
        } else {
            awaitOne(hasText("#30") and hasClickAction())
            awaitOne(verticalList).performScrollToIndex(20)
            compose.waitUntil(10_000) { g.requests.any { "fox" in it && "\"page\":2" in it } }
            awaitOne(verticalList).performScrollToNode(hasText("#31"))
        }
        open(31)
        waitVisit(g, 31)
        assertEquals(if (paginated) "previous=false,next=true" else "previous=true,next=true", neighborState())
        val pages = g.requests.count { "\"search\"" in it && "fox" in it }
        detailControl(label(R.string.previous_artwork)).let { if (paginated) it.assertIsNotEnabled() else it.performClick() }
        if (!paginated) waitDetail(30)
        assertEquals(pages, g.requests.count { "\"search\"" in it && "fox" in it })
    }
    @Test fun paginatedSearchAtPageBoundary() = searchPageBoundary(true)
    @Test fun continuousSearchAtPageBoundary() = searchPageBoundary(false)

    @Test fun searchRefreshWhileCoveredKeepsOriginalOrderAndRechecksPolicy() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        assertEquals("previous=false,next=true", neighborState())
        g.delaySearchLimit = 21
        g.order = listOf(11, 13, 12, 14)
        g.setPageSize(21)
        compose.waitUntil(10_000) { g.searchStarted.count == 0L }
        compose.runOnIdle { g.filter("tag_12") }
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(13)
        assertEquals("previous=true,next=false", neighborState())
        g.releaseSearch.countDown()
        compose.waitUntil(10_000) { g.searchReturned.count == 0L }
        assertEquals("previous=true,next=false", neighborState())
        compose.runOnIdle { g.filter("tag_13") }
        waitText(label(R.string.filtered_post))
        compose.runOnIdle { g.filter("") }
        waitDetail(13)
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(12)
        assertEquals("previous=true,next=true", neighborState())
    }

    @Test fun searchRelatedOutsideRangeAndBackRestoresItsOwnSequence() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.order = listOf(11, 12)
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        open(11)
        related(13)
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitDetail(11)
        assertEquals("previous=false,next=true", neighborState())
        related(12)
        assertEquals("previous=true,next=false", neighborState())
        back()
        waitDetail(11)
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(12)
    }

    @Test fun independentSearchEntriesKeepTheirOpeningOrders() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        open(11)
        g.order = listOf(11, 13, 12)
        detailControl("tag 11").performClick()
        awaitOne(hasText("#11") and hasClickAction())
        open(11)
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
        back()
        waitText("#11")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitDetail(11)
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(12)
    }

    @Test fun historyNeighborRemovedBeforeClickCannotBeReopened() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory()
        g.start(AppRoute.History)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val action = detailControl(label(R.string.next_artwork)).assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            runBlocking { g.libraries.browsingHistory.remove(12) }
            action()
        }
        waitDetail(11)
        assertFalse(g.history().any { it.postId == 12L })
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(13)
        waitVisit(g, 13)
        assertEquals(listOf(13L, 11L), g.history().map { it.postId })
    }

    @Test fun browseSkipsNeighborHiddenByNewerCachedMetadata() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        compose.runOnIdle {
            val cache = g.session.session.postCache
            cache.put(g.post(12).copy(tags = listOf("newly_hidden")), cache.beginPoolRequest())
            g.filter("newly_hidden")
        }
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(13)
    }

    @Test fun historyTraversalKeepsItsOpeningOrder() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory()
        g.start(AppRoute.History)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        assertEquals("previous=false,next=true", neighborState())
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(12)
        waitVisit(g, 12)
        assertEquals(listOf(12L, 11L, 13L), g.history().map { it.postId })
        assertEquals("previous=true,next=true", neighborState())
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
        waitVisit(g, 13)
        assertEquals("previous=true,next=false", neighborState())
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(12)
        waitVisit(g, 12, after = 1_002L)
        assertEquals(listOf(12L to 1_004L, 13L to 1_003L, 11L to 1_001L), g.history().map { it.postId to it.viewedAt })
        back()
        open(12)
        assertEquals("previous=false,next=true", neighborState())
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
    }

    @Test fun historyRelatedAndPolicyUseTheOpeningSequence() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory()
        g.start(AppRoute.History)
        compose.setContent { g.Show() }
        open(11)
        related(13)
        assertEquals("previous=true,next=false", neighborState())
        back()
        waitDetail(11)
        compose.runOnIdle { g.filter("tag_12") }
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
        compose.runOnIdle { g.filter("") }
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(12)
        assertEquals("previous=true,next=true", neighborState())
    }

    @Test fun unrelatedHistoryPostHasNoNeighbors() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory(listOf(11, 12))
        g.start(AppRoute.History)
        compose.setContent { g.Show() }
        open(11)
        related(13)
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitDetail(11)
        assertEquals("previous=false,next=true", neighborState())
    }

    @Test fun coldHistoryDetailCannotBorrowTheLatestRecencyOrder() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory()
        g.start(AppRoute.History)
        g.start(AppRoute.PostDetail(12, PostDetailSource.HISTORY, sequenceId = "expired"))
        compose.setContent { g.Show() }
        waitDetail(12)
        assertEquals("previous=false,next=false", neighborState())
        back()
        open(12)
        assertEquals("previous=true,next=true", neighborState())
    }

    @Test fun bookmarkFolderMembershipAndDeletionAreObservable() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        val folder = g.seedFolder()
        g.start(AppRoute.Bookmarks)
        compose.setContent { g.Show() }
        waitText("Reading")
        compose.onNodeWithText("Reading").performClick()
        open(11)
        waitVisit(g, 11)
        evidence("folder.initial", neighborState())
        g.move(12)
        compose.waitForIdle()
        evidence("folder.neighborMoved", neighborState())
        g.move(11)
        compose.waitForIdle()
        evidence("folder.currentMoved", neighborState())
        g.deleteFolder(folder)
        compose.waitForIdle()
        evidence("folder.deleted", neighborState())
        evidence("folder.history", g.history().map { it.postId to it.viewedAt })
    }

    @Test fun deletedFolderWhileDetailIsRestored() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        val folder = g.seedFolder()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { g.ShowRestorable(AppRoute.Bookmarks) }
        waitText("Reading")
        compose.onNodeWithText("Reading").performClick()
        open(11)
        waitVisit(g, 11)
        g.deleteFolder(folder)
        compose.waitForIdle()
        val before = g.history()
        evidence("folder.restoreBefore", neighborState())
        restoration.emulateSavedInstanceStateRestore()
        waitDetail(11)
        evidence("folder.restoreAfter", "${neighborState()} historyBefore=$before historyAfter=${g.history()}")
    }

    @Test fun liveBrowseRefreshAndPolicyChanges() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val before = g.history()
        assertEquals("previous=false,next=true", neighborState())
        compose.runOnIdle { g.filter("tag_11") }
        waitText(label(R.string.filtered_post)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.next_artwork)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.previous_artwork)).assertDoesNotExist()
        assertTrue(g.progress().isEmpty())
        compose.runOnIdle { g.filter("tag_12") }
        waitDetail(11)
        assertEquals("previous=false,next=true", neighborState())
        assertEquals(before, g.history())
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
        waitVisit(g, 13)
        compose.runOnIdle { g.filter("") }
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(12)
        waitVisit(g, 12)
        back()
        waitText("#11")
        g.order = listOf(14, 11, 12)
        compose.onNodeWithContentDescription(label(R.string.refresh)).performClick()
        waitText("#14")
        open(11)
        waitVisit(g, 11, after = before.first().viewedAt)
        assertEquals("previous=true,next=true", neighborState())
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(14)
    }

    private fun refreshCoveredList(g: PostNavigationFixture, operation: String) {
        assertEquals("previous=false,next=true", neighborState())
        g.order = listOf(14, 11, 13, 12)
        if (operation == "popular") {
            compose.runOnIdle {
                g.session.session.safeOnly.value = false
                g.filter("", safe = false)
            }
        } else g.setPageSize(21)
        compose.waitUntil(10_000) { g.requests.count { "\"op\":\"$operation\"" in it } >= 2 }
        awaitOne(hasText(label(R.string.previous_artwork)) and isEnabled())
        assertEquals("previous=true,next=true", neighborState())
        detailControl(label(R.string.next_artwork)).assertIsEnabled().performClick()
        waitDetail(13)
        waitVisit(g, 13)
    }

    @Test fun browseDistinguishesEmptyResultsFromFilteredResultsAndRefreshes(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.order = emptyList()
        compose.setContent { g.Show() }
        waitText(label(R.string.empty_discovery)).assertIsDisplayed()
        g.order = listOf(11)
        compose.runOnIdle { g.filter("tag_11") }
        awaitOne(hasContentDescription(label(R.string.refresh))).performClick()
        waitText(label(R.string.filtered_page)).assertIsDisplayed()
        compose.onNodeWithText("#11").assertDoesNotExist()
        compose.runOnIdle { g.filter("") }
        open(11)
        waitVisit(g, 11)
        assertEquals("previous=false,next=false", neighborState())
        assertTrue(g.progress().isEmpty())
    }

    @Test fun coveredBrowseUsesTheListAfterARealRefresh() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        refreshCoveredList(g, "search")
        assertEquals(listOf(13L, 11L), g.history().map { it.postId })
    }

    @Test fun popularChangesNeighborsWhenTheSafetySettingReloadsTheBoard() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.Popular)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        refreshCoveredList(g, "popular")
    }

    @Test fun refreshedArtistListNeverWidensToAllAfterDeletion(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.subscribe()
        g.collaborators = setOf(11, 12, 14)
        val artists = g.libraries.artistSubscriptions
        runBlocking { artists.subscribe("second") }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { g.ShowRestorable(AppRoute.Subscriptions) }
        waitText("#11")
        compose.onNodeWithTag("subscriptions_filter_artist").performClick()
        compose.onNodeWithTag("subscriptions_filter_artist").assertIsSelected()
        open(12)
        waitVisit(g, 12)
        assertEquals("previous=true,next=true", neighborState())
        g.order = listOf(12, 14)
        g.setPageSize(21)
        awaitOne(hasText(label(R.string.next_artwork)) and !isEnabled())
        detailControl(label(R.string.previous_artwork)).performClick()
        waitDetail(14)
        waitVisit(g, 14)
        assertEquals("previous=false,next=true", neighborState())
        g.order = listOf(14, 12, 11)
        runBlocking { artists.unsubscribe("artist") }
        compose.waitUntil(10_000) { g.requests.any { "\"tags\":\"second " in it } }
        awaitOne(hasText(label(R.string.next_artwork)) and !isEnabled())
        restoration.emulateSavedInstanceStateRestore()
        waitDetail(14)
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitText("#11")
        compose.onNodeWithTag("subscriptions_filter_all").assertIsSelected()
        open(14)
        assertEquals("previous=false,next=true", neighborState())
    }

    @Test fun subscriptionOriginAndRelatedHaveObservableRecords() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.subscribe()
        g.start(AppRoute.Subscriptions)
        compose.setContent { g.Show() }
        waitText("#11")
        val before = g.subscriptions()
        open(11)
        waitVisit(g, 11)
        evidence("subscriptions.open", "before=$before after=${g.subscriptions()} neighbors=${neighborState()}")
        related(12)
        waitVisit(g, 12)
        evidence("subscriptions.related", "records=${g.subscriptions()} history=${g.history()} progress=${g.progress()}")
    }

    @Test fun favoritesRefreshWhileDetailIsCovered() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.signIn()
        g.start(AppRoute.Favorites)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        refreshCoveredList(g, "favorites")
        assertTrue(g.progress().isEmpty())
        assertTrue(g.subscriptions().isEmpty())
    }

    @Test fun profilePositionsAndNeighborsBelongToTheirOriginalTabs(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.setPageSize(60)
        g.order = (41L..61L).toList() + listOf(11L, 12L)
        g.publicFavorites = (71L..85L).toList() + listOf(11L, 13L)
        g.start(AppRoute.UserProfile(7))
        compose.setContent { g.Show() }
        waitText("#41")
        awaitOne(verticalList).performScrollToNode(hasText("#12"))
        open(11)
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(12)
        back()
        waitText("#11").assertIsDisplayed()
        waitText(label(R.string.user_profile_public_favorites)).performClick()
        waitText("#71")
        awaitOne(verticalList).performScrollToNode(hasText("#13"))
        open(11)
        related(12)
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitDetail(11)
        detailControl(label(R.string.next_artwork)).performClick()
        waitDetail(13)
        back()
        waitText("#11").assertIsDisplayed()
        waitText(label(R.string.user_profile_uploads)).performClick()
        waitText("#12").assertIsDisplayed()
        waitText(label(R.string.user_profile_public_favorites)).performClick()
        waitText("#13").assertIsDisplayed()
        open(11)
        assertEquals("previous=true,next=true", neighborState())
        g.privateFavorites = true
        g.setPageSize(21)
        awaitOne(hasText(label(R.string.next_artwork)) and !isEnabled())
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitText(label(R.string.user_profile_favorites_unavailable)).assertIsDisplayed()
        compose.onNodeWithText("#11").assertDoesNotExist()
    }
    @Test fun profileBookmarkPickerClosesWhenUploaderBecomesBlocked() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.order = listOf(11L)
        g.start(AppRoute.UserProfile(7))
        compose.setContent { g.Show() }
        waitText("#11")
        awaitOne(hasContentDescription(label(R.string.save))).performSemanticsAction(SemanticsActions.OnLongClick)
        waitText(label(R.string.bookmark_uncategorized)).assertIsDisplayed()
        compose.runOnIdle {
            g.session.session.preferences.restoreGuest(SitePreferences(1, "guest", safe = true, blocked = "userid:7", blockAuthors = true))
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(label(R.string.bookmark_uncategorized))).fetchSemanticsNodes().isEmpty() }
        assertTrue(runBlocking { g.libraries.bookmarks.readSnapshot().bookmarks.isEmpty() })
    }

    @Test fun downloadedDetailLoginWaitsForDeniedRemoteRevalidation() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedDownload()
        g.start(AppRoute.Downloads)
        compose.setContent { g.Show() }
        waitText("11.png")
        compose.onNodeWithContentDescription(label(R.string.more_actions)).performClick()
        waitText(label(R.string.download_view_details)).performClick()
        waitDetail(11)
        waitVisit(g, 11)
        compose.onNodeWithContentDescription(label(R.string.favorite)).performClick()
        waitText(label(R.string.username)).performTextInput("reader")
        val key = waitText(label(R.string.api_key))
        key.performTextInput("fixture-key")
        g.delayedId = 11
        g.missingId = 11
        key.performImeAction()
        compose.waitUntil(10_000) { g.requestStarted.count == 0L }
        compose.onNodeWithText(label(R.string.hint_post)).assertDoesNotExist()
        compose.onNodeWithText("11.png").assertDoesNotExist()
        g.releaseRequest.countDown()
        waitText("11.png").assertIsDisplayed()
        assertFalse(g.requests.any { "\"set_favorite\"" in it })
        assertEquals(listOf(11L to 1_001L), g.history().map { it.postId to it.viewedAt })
    }

    @Test fun downloadedDetailOpensUndownloadedRelatedAndSameArtistPosts(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedDownload()
        g.order = listOf(11, 12, 13, 14)
        g.filter("tag_13")
        g.start(AppRoute.Downloads)
        compose.setContent { g.Show() }
        waitText("11.png")
        compose.onNodeWithContentDescription(label(R.string.more_actions)).performClick()
        waitText(label(R.string.download_view_details)).performClick()
        waitDetail(11)
        waitVisit(g, 11)

        related(12)
        waitVisit(g, 12)
        assertEquals("previous=false,next=false", neighborState())
        back()
        waitDetail(11)

        // Only the same-artist row contains #14. Both rows must hide #13.
        detailControl(label(R.string.artwork_same_artist))
        val artistCard = awaitOne(hasContentDescription("#14") and hasClickAction())
        compose.onNodeWithContentDescription("#13").assertDoesNotExist()
        artistCard.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        waitDetail(14)
        waitVisit(g, 14)
        back()
        waitDetail(11)
        back()
        waitText("11.png").assertIsDisplayed()
    }

    @Test fun downloadDetailHasNoSourceRange() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedDownload()
        g.start(AppRoute.Downloads)
        compose.setContent { g.Show() }
        waitText("11.png")
        compose.onNodeWithContentDescription(label(R.string.more_actions)).performClick()
        waitText(label(R.string.download_view_details)).performClick()
        waitDetail(11)
        waitVisit(g, 11)
        assertEquals("previous=false,next=false", neighborState())
        assertTrue(g.subscriptions().isEmpty())
        assertTrue(g.progress().isEmpty())
    }

    @Test fun relatedBackAndExplicitUnwindProduceComparableHistory() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        related(12)
        waitVisit(g, 12)
        val beforeBack = g.history().associate { it.postId to it.viewedAt }
        assertEquals(mapOf(11L to 1_001L, 12L to 1_002L), beforeBack)
        val stackBeforeReselect = g.stack.toList()
        compose.runOnIdle { g.navigator.openRelatedPost(12) }
        waitDetail(12)
        assertEquals(stackBeforeReselect, g.stack.toList())
        assertEquals(beforeBack, g.history().associate { it.postId to it.viewedAt })
        evidence("related.currentReselection", "stackBefore=$stackBeforeReselect stackAfter=${g.stack.toList()} history=${g.history().associate { it.postId to it.viewedAt }}")
        back()
        waitDetail(11)
        evidence("related.back", "before=$beforeBack after=${g.history().associate { it.postId to it.viewedAt }}")
        assertEquals(beforeBack, g.history().associate { it.postId to it.viewedAt })
        related(12)
        waitVisit(g, 12, after = beforeBack.getValue(12L))
        related(11)
        waitVisit(g, 11, after = beforeBack.getValue(11L))
        assertEquals(listOf(11L to 1_004L, 12L to 1_003L), g.history().map { it.postId to it.viewedAt })
        evidence("related.explicitUnwind", g.history().map { it.postId to it.viewedAt })
        evidence("related.stack", g.stack.toList())
    }

    @Test fun relatedNeighborDuplicateAndNearestUnwind(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        detailControl(label(R.string.description_title))
        detailControl("Description for 11")
        detailControl(label(R.string.description_title)).performClick()
        compose.onNodeWithText("Description for 11").assertDoesNotExist()
        related(12)
        waitVisit(g, 12)
        detailControl("Description for 12")
        detailControl(label(R.string.description_title)).performClick()
        detailControl(label(R.string.previous_artwork)).assertIsEnabled().performClick()
        waitDetail(11)
        waitVisit(g, 11, after = 1_001L)
        assertEquals(listOf(11L to 1_003L, 12L to 1_002L), g.history().map { it.postId to it.viewedAt })
        detailControl("Description for 11")
        evidence("related.duplicate.stack", g.stack.toList())
        related(13)
        waitVisit(g, 13)
        related(11)
        waitVisit(g, 11, after = 1_003L)
        detailControl("Description for 11")
        evidence("related.duplicateUnwind.stack", g.stack.toList())
        evidence("related.duplicateUnwind.history", g.history().map { it.postId to it.viewedAt })
        val unwound = g.history()
        assertEquals(listOf(11L to 1_005L, 13L to 1_004L, 12L to 1_002L), unwound.map { it.postId to it.viewedAt })
        back()
        waitDetail(11)
        detailControl(label(R.string.description_title))
        compose.onNodeWithText("Description for 11").assertDoesNotExist()
        assertEquals(unwound, g.history())
        back()
        awaitOne(hasText("#11") and hasClickAction()).assertIsDisplayed()
        assertEquals(unwound, g.history())
    }

    @Test fun readerReturnAndPolicyCoveredOverlay() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val visited = g.history()
        assertTrue(g.progress().isEmpty())
        detailControl(context.getString(R.string.artwork_pool_id, 42)).performClick()
        waitText("Chapter").assertIsDisplayed()
        compose.waitUntil(10_000) { g.progress().any { it.poolId == 42L && it.lastPostId == 11L } }
        val readerProgress = g.progress()
        back()
        waitDetail(11)
        evidence("pool.return", "historyBefore=$visited historyAfter=${g.history()} readerProgress=$readerProgress afterProgress=${g.progress()}")
        assertEquals(visited, g.history())
        assertEquals(readerProgress, g.progress())
        detailControl(label(R.string.view_original)).performClick()
        awaitOne(hasContentDescription(label(R.string.close_image_viewer))).assertIsDisplayed()
        compose.runOnIdle { g.filter("tag_11") }
        waitText(label(R.string.filtered_post))
        compose.onNodeWithContentDescription(label(R.string.close_image_viewer)).assertDoesNotExist()
        evidence("overlay.hidden", "history=${g.history()} progress=${g.progress()}")
        compose.runOnIdle { g.filter("") }
        waitDetail(11)
        compose.onNodeWithContentDescription(label(R.string.close_image_viewer)).assertDoesNotExist()
        assertEquals(visited, g.history())
        assertEquals(readerProgress, g.progress())
    }

    @Test fun bookmarkPickerClosesWhenItsPostBecomesHidden(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedFolder()
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val history = g.history()
        awaitOne(hasContentDescription(label(R.string.unsave)) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .performSemanticsAction(SemanticsActions.OnLongClick)
        waitText(label(R.string.bookmark_move_to_folder)).assertIsDisplayed()
        compose.runOnIdle { g.filter("tag_11") }
        waitText(label(R.string.filtered_post)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.bookmark_move_to_folder)).assertDoesNotExist()
        compose.runOnIdle { g.filter("") }
        waitDetail(11)
        compose.onNodeWithText(label(R.string.bookmark_move_to_folder)).assertDoesNotExist()
        assertEquals(history, g.history())
        assertTrue(g.progress().isEmpty())
    }

    @Test fun permittedDetailWithoutItsSearchOrigin() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.PostDetail(11, PostDetailSource.SEARCH))
        compose.setContent { g.Show() }
        waitDetail(11)
        assertEquals("previous=false,next=false", neighborState())
        assertTrue(g.history().isEmpty())
    }

    @Test fun policyHidesDelayedDetailBeforeItBecomesVisible() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.delayedId = 91
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        waitText("#11")
        compose.runOnIdle { g.navigator.openPost(91, PostDetailSource.SEARCH) }
        compose.waitUntil(10_000) { g.requestStarted.count == 0L }
        compose.runOnIdle { g.filter("tag_91") }
        g.releaseRequest.countDown()
        waitText(label(R.string.filtered_post)).assertIsDisplayed()
        compose.onNodeWithText("#91").assertDoesNotExist()
        assertTrue(g.history().isEmpty())
        evidence("delayed.hidden", "history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
        compose.runOnIdle { g.filter("") }
        compose.waitForIdle()
        assertTrue(g.history().isEmpty())
        val needsRetry = compose.onNodeWithText(label(R.string.filtered_post)).isDisplayed()
        evidence("delayed.policyRelaxed", "needsRetry=$needsRetry history=${g.history()}")
        if (needsRetry) {
            waitText(label(R.string.retry)).performClick()
            waitVisit(g, 91)
        }
        waitDetail(91)
        assertEquals(listOf(91L to 1_001L), g.history().map { it.postId to it.viewedAt })
        assertTrue(g.progress().isEmpty())
    }

    @Test fun pendingOpeningFinishesOnceAfterActivityRecreation() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.delayedId = 91
        val activityClass = compose.activity.javaClass
        fun attach(activity: ComponentActivity) = activity.setContent { g.ShowActivity() }
        callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass == activityClass && activity is ComponentActivity) attach(activity)
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }.also { (context.applicationContext as Application).registerActivityLifecycleCallbacks(it) }
        compose.activityRule.scenario.onActivity { attach(it) }
        waitText("#11")
        compose.runOnIdle { g.activityNavigator.openPost(91, PostDetailSource.BROWSE) }
        compose.waitUntil(10_000) { g.requestStarted.count == 0L }
        assertTrue(g.history().isEmpty())
        compose.activityRule.scenario.recreate()
        g.releaseRequest.countDown()
        waitDetail(91)
        waitVisit(g, 91)
        assertEquals(listOf(91L to 1_001L), g.history().map { it.postId to it.viewedAt })
        compose.activityRule.scenario.recreate()
        waitDetail(91)
        assertEquals(listOf(91L to 1_001L), g.history().map { it.postId to it.viewedAt })
        assertTrue(g.progress().isEmpty())
    }

    @Test fun disabledHistoryStillAllowsVisibleDetail() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.recordHistory(false)
        compose.setContent { g.Show() }
        open(11)
        assertTrue(g.history().isEmpty())
        assertTrue(g.progress().isEmpty())
        back()
        waitText("#11")
        g.recordHistory(true)
        open(11)
        waitVisit(g, 11)
        assertEquals(listOf(11L to 1_001L), g.history().map { it.postId to it.viewedAt })
    }

    @Test fun failedMediaDoesNotUndoVisit() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.brokenMedia = true
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        awaitOne(hasContentDescription(label(R.string.retry_image))).assertIsDisplayed()
        assertEquals(listOf(11L to 1_001L), g.history().map { it.postId to it.viewedAt })
        assertTrue(g.progress().isEmpty())
    }

    @Test fun missingAndAbandonedDetailsDoNotWrite() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.missingId = 90
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        waitText("#11").assertIsDisplayed()
        compose.runOnIdle { g.navigator.openPost(90, PostDetailSource.SEARCH) }
        waitText(label(R.string.not_found)).assertIsDisplayed()
        assertTrue(g.history().isEmpty())
        back()
        waitText("#11").assertIsDisplayed()
        g.delayedId = 91
        compose.runOnIdle { g.navigator.openPost(91, PostDetailSource.SEARCH) }
        compose.waitUntil(10_000) { g.requestStarted.count == 0L }
        back()
        waitText("#11").assertIsDisplayed()
        g.releaseRequest.countDown()
        compose.waitForIdle()
        evidence("abandoned.records", "history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
        assertTrue(g.history().isEmpty())
        open(11)
        waitVisit(g, 11)
        assertEquals(listOf(11L to 1_001L), g.history().map { it.postId to it.viewedAt })
    }
}
