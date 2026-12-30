package net.exyz.app.ui

import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Evidence is emitted as instrumentation status, including correction candidates, not asserted as contracts. */
class PostNavigationCharacterizationTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun label(id: Int) = context.getString(id)
    private fun evidence(name: String, value: Any?) {
        instrumentation.sendStatus(2, Bundle().apply { putString("postNavigation.$name", value.toString()) })
    }
    private fun waitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun open(id: Long) {
        waitText("#$id")
        compose.onNodeWithText("#$id").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(label(R.string.back)).fetchSemanticsNodes().isNotEmpty() }
        waitText("#$id")
    }
    private fun back() = compose.onNodeWithContentDescription(label(R.string.back)).performClick()
    private fun neighborState(): String {
        val previous = label(R.string.previous_artwork)
        val next = label(R.string.next_artwork)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(previous))
        fun enabled(text: String) = !compose.onNodeWithText(text).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        return "previous=${enabled(previous)},next=${enabled(next)}"
    }
    private fun related(id: Long) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label(R.string.artwork_related)))
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("#$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("#$id").performClick()
        waitText("#$id")
    }
    private fun waitVisit(g: PostNavigationFixture, id: Long) {
        compose.waitUntil(10_000) { g.history().any { it.postId == id && it.viewedAt > 1_000L } }
    }

    private fun search(paginated: Boolean) = PostNavigationFixture().use { g ->
        g.pageMode(paginated)
        g.subscribe()
        g.start(AppRoute.Search("fox"))
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        evidence("search.$paginated.neighbors", neighborState())
        evidence("search.$paginated.records", "history=${g.history().map { it.postId to it.viewedAt }} subscriptions=${g.subscriptions()} progress=${g.progress()}")
        back()
        waitText("#11")
        val requests = g.requests.size
        g.order = listOf(11, 13, 12)
        compose.onNodeWithContentDescription(label(R.string.refresh)).performClick()
        compose.waitUntil(10_000) { g.requests.size > requests }
        open(11)
        waitVisit(g, 11)
        evidence("search.$paginated.refreshed", neighborState())
        evidence("search.$paginated.reopen", g.history().map { it.postId to it.viewedAt })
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
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("#30"))
        open(30)
        waitVisit(g, 30)
        evidence("searchBoundary.$paginated.lastFirstPage", neighborState())
        back()
        waitText("#30")
        if (paginated) {
            compose.onAllNodesWithText(label(R.string.gallery_next_page))[0].performClick()
        } else {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
            compose.waitUntil(10_000) { g.requests.any { "\"search\"" in it && "\"page\":2" in it } }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("#31"))
        }
        waitText("#31")
        open(31)
        waitVisit(g, 31)
        evidence("searchBoundary.$paginated.firstSecondPage", "neighbors=${neighborState()} requests=${g.requests.filter { "\"search\"" in it }} history=${g.history().map { it.postId to it.viewedAt }}")
    }
    @Test fun paginatedSearchAtPageBoundary() = searchPageBoundary(true)
    @Test fun continuousSearchAtPageBoundary() = searchPageBoundary(false)

    @Test fun historyTraversalKeepsItsOpeningOrder() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedHistory()
        g.start(AppRoute.History)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        evidence("history.before", "${neighborState()} rows=${g.history().map { it.postId to it.viewedAt }}")
        compose.onNodeWithText(label(R.string.next_artwork)).performClick()
        waitText("#12")
        waitVisit(g, 12)
        evidence("history.after", "${neighborState()} rows=${g.history().map { it.postId to it.viewedAt }}")
        assertEquals(12L, g.history().first().postId)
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
        waitText("#11")
        evidence("folder.restoreAfter", "${neighborState()} historyBefore=$before historyAfter=${g.history()}")
    }

    @Test fun liveBrowseRefreshAndPolicyChanges() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val before = g.history()
        evidence("browse.initial", neighborState())
        compose.runOnIdle { g.filter("tag_12") }
        evidence("browse.hiddenNeighbor", neighborState())
        compose.runOnIdle { g.filter("tag_11") }
        waitText(label(R.string.filtered_post))
        evidence("browse.hiddenCurrent", "history=${g.history()} progress=${g.progress()}")
        compose.runOnIdle { g.filter("") }
        waitText("#11")
        evidence("browse.revealed", neighborState())
        evidence("browse.revealHistoryUnchanged", before == g.history())
        back()
        waitText("#11")
        g.order = listOf(13, 11, 12)
        val requests = g.requests.size
        compose.onNodeWithContentDescription(label(R.string.refresh)).performClick()
        compose.waitUntil(10_000) { g.requests.size > requests }
        waitText("#13")
        open(11)
        evidence("browse.refreshed", neighborState())
    }

    @Test fun coveredBrowseUsesTheListAfterARealRefresh() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        evidence("coveredBrowse.before", neighborState())
        val searchCount = g.requests.count { "\"search\"" in it }
        g.order = listOf(11, 13, 12)
        g.setPageSize(21)
        compose.waitUntil(10_000) { g.requests.count { "\"search\"" in it } > searchCount }
        compose.waitForIdle()
        evidence("coveredBrowse.afterRefresh", neighborState())
        compose.onNodeWithText(label(R.string.next_artwork)).performClick()
        compose.waitUntil(10_000) { (g.stack.lastOrNull() as? AppRoute.PostDetail)?.postId != 11L }
        evidence("coveredBrowse.next", "stack=${g.stack.toList()} history=${g.history()}")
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
        evidence("favorites.before", neighborState())
        val calls = g.requests.count { "\"favorites\"" in it }
        g.order = listOf(11, 13, 12)
        g.setPageSize(21)
        compose.waitUntil(10_000) { g.requests.count { "\"favorites\"" in it } > calls }
        compose.waitForIdle()
        evidence("favorites.refreshed", neighborState())
        compose.onNodeWithText(label(R.string.next_artwork)).performClick()
        compose.waitUntil(10_000) { (g.stack.lastOrNull() as? AppRoute.PostDetail)?.postId != 11L }
        evidence("favorites.next", "stack=${g.stack.toList()} history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
    }

    @Test fun profileAndDownloadOriginsAreIndependent() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.UserProfile(7))
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        evidence("profile.neighbors", neighborState())
        evidence("profile.records", "subscriptions=${g.subscriptions()} progress=${g.progress()}")
    }
    @Test fun downloadDetailHasNoSourceRange() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedDownload()
        g.start(AppRoute.Downloads)
        compose.setContent { g.Show() }
        waitText("11.png")
        compose.onNodeWithContentDescription(label(R.string.more_actions)).performClick()
        compose.onNodeWithText(label(R.string.download_view_details)).performClick()
        waitText("#11")
        waitVisit(g, 11)
        evidence("download.neighbors", neighborState())
        evidence("download.records", "subscriptions=${g.subscriptions()} progress=${g.progress()}")
    }

    @Test fun relatedBackAndExplicitUnwindProduceComparableHistory() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        related(12)
        waitVisit(g, 12)
        val beforeBack = g.history().associate { it.postId to it.viewedAt }
        val stackBeforeReselect = g.stack.toList()
        compose.runOnIdle { AppNavigator(g.stack).openRelatedPost(12) }
        evidence("related.currentReselection", "stackBefore=$stackBeforeReselect stackAfter=${g.stack.toList()} history=${g.history().associate { it.postId to it.viewedAt }}")
        back()
        waitText("#11")
        evidence("related.back", "before=$beforeBack after=${g.history().associate { it.postId to it.viewedAt }}")
        related(12)
        waitText("#12")
        related(11)
        waitText("#11")
        evidence("related.explicitUnwind", g.history().map { it.postId to it.viewedAt })
        evidence("related.stack", g.stack.toList())
    }

    @Test fun relatedNeighborDuplicateAndNearestUnwind() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        related(12)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label(R.string.previous_artwork)))
        compose.onNodeWithText(label(R.string.previous_artwork)).performClick()
        waitText("#11")
        related(13)
        related(11)
        evidence("related.duplicateUnwind.stack", g.stack.toList())
        evidence("related.duplicateUnwind.history", g.history().map { it.postId to it.viewedAt })
    }

    @Test fun readerReturnAndPolicyCoveredOverlay() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        compose.setContent { g.Show() }
        open(11)
        waitVisit(g, 11)
        val visited = g.history()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.artwork_pool_id, 42)))
        compose.onNodeWithText(context.getString(R.string.artwork_pool_id, 42)).performClick()
        compose.waitUntil(10_000) { g.progress().any { it.poolId == 42L } }
        val readerProgress = g.progress()
        back()
        waitText("#11")
        evidence("pool.return", "historyBefore=$visited historyAfter=${g.history()} readerProgress=$readerProgress afterProgress=${g.progress()}")
        evidence("pool.returnHistoryUnchanged", visited == g.history())
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label(R.string.view_original)))
        compose.onNodeWithText(label(R.string.view_original)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(label(R.string.close)).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { g.filter("tag_11") }
        waitText(label(R.string.filtered_post))
        compose.onNodeWithContentDescription(label(R.string.close)).assertDoesNotExist()
        evidence("overlay.hidden", "history=${g.history()} progress=${g.progress()}")
        compose.runOnIdle { g.filter("") }
        waitText("#11")
        evidence("overlay.revealHistoryUnchanged", visited == g.history())
    }

    @Test fun permittedDetailWithoutItsSearchOrigin() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.start(AppRoute.PostDetail(11, PostDetailSource.SEARCH))
        compose.setContent { g.Show() }
        waitText("#11")
        waitVisit(g, 11)
        evidence("missingOrigin.detail", "neighbors=${neighborState()} history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
    }

    @Test fun policyHidesDelayedDetailBeforeItBecomesVisible() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.delayedId = 91
        g.start(AppRoute.PostDetail(91, PostDetailSource.SEARCH))
        compose.setContent { g.Show() }
        assertTrue(g.requestStarted.await(10, TimeUnit.SECONDS))
        compose.runOnIdle { g.filter("tag_91") }
        g.releaseRequest.countDown()
        waitText(label(R.string.filtered_post))
        evidence("delayed.hidden", "history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
        compose.runOnIdle { g.filter("") }
        waitText("#91")
        evidence("delayed.revealed", "history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
    }

    @Test fun missingAndAbandonedDetailsDoNotWrite() = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.missingId = 90
        g.start(AppRoute.PostDetail(90, PostDetailSource.SEARCH))
        compose.setContent { g.Show() }
        waitText(label(R.string.not_found))
        assertTrue(g.history().isEmpty())
        back()
        g.delayedId = 91
        compose.runOnIdle { AppNavigator(g.stack).openPost(91, PostDetailSource.SEARCH) }
        assertTrue(g.requestStarted.await(10, TimeUnit.SECONDS))
        back()
        g.releaseRequest.countDown()
        compose.waitForIdle()
        evidence("abandoned.records", "history=${g.history()} subscriptions=${g.subscriptions()} progress=${g.progress()}")
        assertTrue(g.history().isEmpty())
    }
}
