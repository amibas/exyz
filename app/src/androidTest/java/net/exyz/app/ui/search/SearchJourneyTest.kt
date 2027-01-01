package net.exyz.app.ui.search

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import net.exyz.app.R
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class SearchJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val wide = mutableStateOf(false)
    private val requests = ConcurrentLinkedQueue<Pair<String, Int>>()
    private fun label(id: Int) = compose.activity.getString(id)
    private fun text(id: Int) = compose.onNodeWithText(label(id))
    private fun icon(id: Int) = compose.onNodeWithContentDescription(label(id))
    private fun field() = compose.onNode(hasSetTextAction())

    private fun show(gallery: PoolGalleryFixture, initial: AppRoute.Search = AppRoute.Search()): @Composable () -> Unit {
        gallery.usePaginatedSearch()
        gallery.searchPage = { tags, page ->
            requests.add(tags to page)
            Log.i("SearchJourney", "Site page=$page tags=$tags")
            val first = when (tags) {
                "fox score:>=10 rating:s" -> 101
                "fox score:>=20 rating:s" -> 201
                "fox order:score date:week score:>=10 rating:s" -> 601
                "bear order:score date:week score:>=10 rating:s" -> 701
                "fox score:>=10 rating:s order:score age:<7d" -> 801
                "score:>=10 rating:s" -> 301
                "bear rating:s" -> 401
                "fox rating:s" -> 501
                else -> 901
            } + (page - 1) * 40
            first until first + 40
        }
        val content: @Composable () -> Unit = {
            // Supply both the window size used by the rail and the actual constraints used by Search.
            BoxWithConstraints {
                val size = if (wide.value) DpSize(1080.dp, 720.dp) else DpSize(390.dp, 800.dp)
                val density = Density(minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value))
                val parent = LocalWindowInfo.current
                val window = object : WindowInfo by parent {
                    override val containerDpSize = size
                }
                CompositionLocalProvider(LocalWindowInfo provides window, LocalDensity provides density) {
                    Box(Modifier.requiredSize(size)) { gallery.Show(initial) }
                }
            }
        }
        compose.setContent(content)
        field().assertIsDisplayed()
        return content
    }

    private fun recreate(content: @Composable () -> Unit) {
        // The rule installs content only on the initial Activity. Reattach after onCreate, before onStart.
        val host = compose.activity.javaClass
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (stage == Stage.CREATED && activity.javaClass == host && activity is ComponentActivity) {
                activity.setContent(content = content)
            }
        }
        monitor.addLifecycleCallback(callback)
        try {
            compose.activityRule.scenario.recreate()
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
        compose.waitForIdle()
    }

    private fun applyScore(score: Int) {
        compose.onNodeWithText(label(R.string.advanced_search), substring = true).performClick()
        text(R.string.advanced_min_score).performScrollTo().performTextReplacement(score.toString())
        text(R.string.advanced_apply).performClick()
    }

    private fun expectPage(tags: String, first: Int, page: Int = 1) {
        compose.waitUntil(8_000) { requests.isNotEmpty() }
        assertEquals(tags to page, requests.remove())
        compose.waitUntil(8_000) { compose.onNodeWithText("#$first").isDisplayed() }
        Log.i("SearchJourney", "Displayed #$first")
    }

    private fun back() {
        val dispatcher = compose.activity.navigationEventDispatcher
        val input = DirectNavigationEventInput()
        compose.runOnIdle {
            dispatcher.addInput(input)
            try {
                input.backCompleted()
            } finally {
                dispatcher.removeInput(input)
            }
        }
        compose.waitForIdle()
    }

    @Test fun changedTermsAndFiltersTravelTogetherAndSameTermsStayOnOneEntry() {
        PoolGalleryFixture().use { gallery ->
            show(gallery)
            field().performTextReplacement("  fox  ")
            applyScore(10)
            expectPage("fox score:>=10 rating:s", 101)
            applyScore(20)
            expectPage("fox score:>=20 rating:s", 201)
            field().performTextReplacement("fox  ")
            icon(R.string.search).performClick()
            expectPage("fox score:>=20 rating:s", 201)
            back()
            icon(R.string.open_saved_searches).assertDoesNotExist()
            expectPage("rating:s", 901)
        }
    }

    @Test fun advancedOrderAndPeriodTravelWithChangedTermsAndBack() {
        PoolGalleryFixture().use { gallery ->
            show(gallery)
            field().performTextReplacement("  fox  ")
            text(R.string.advanced_search).performClick()
            text(R.string.advanced_order).performClick()
            compose.onNodeWithText("${label(R.string.advanced_order_score)} ${label(R.string.advanced_descending)}")
                .performClick()
            text(R.string.advanced_date).performClick()
            text(R.string.advanced_date_week).performClick()
            text(R.string.advanced_min_score).performScrollTo().performTextReplacement("10")
            text(R.string.advanced_apply).performClick()
            expectPage("fox order:score date:week score:>=10 rating:s", 601)
            field().performTextReplacement("bear")
            compose.waitForIdle()
            assertTrue(requests.toString(), requests.isEmpty())
            icon(R.string.search).performClick()
            expectPage("bear order:score date:week score:>=10 rating:s", 701)
            back()
            field().assertTextContains("bear")
            compose.onNodeWithText("#601").assertIsDisplayed()
            icon(R.string.clear_search).assertIsDisplayed()
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test fun filtersAloneSurviveAddingTermsAndBack() {
        PoolGalleryFixture().use { gallery ->
            show(gallery)
            applyScore(10)
            expectPage("score:>=10 rating:s", 301)
            field().performTextReplacement("fox")
            icon(R.string.search).performClick()
            expectPage("fox score:>=10 rating:s", 101)
            back()
            compose.onNodeWithText("#301").assertIsDisplayed()
            field().assertTextContains("fox")
            compose.onNodeWithText(compose.activity.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
            assertTrue(requests.toString(), requests.isEmpty())
            field().performTextReplacement("new draft")
            compose.onNodeWithText("#301").assertDoesNotExist()
            assertTrue(requests.toString(), requests.isEmpty())
            back()
            expectPage("rating:s", 901)
        }
    }

    @Test fun pendingSubmissionCarriesRankingPeriodIntoItsFirstRequest() {
        PoolGalleryFixture().use { gallery ->
            gallery.holdGuestPolicy()
            show(gallery, AppRoute.Search("bear", sort = SortMode.TOP_SCORE, rankingPeriod = RankingPeriod.WEEK))
            field().performTextReplacement("  fox  ")
            applyScore(10)
            compose.waitForIdle()
            assertTrue(requests.toString(), requests.isEmpty())
            compose.runOnIdle { gallery.setFilter() }
            expectPage("fox score:>=10 rating:s order:score age:<7d", 801)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test fun submissionWaitsForGuestPolicy() {
        PoolGalleryFixture().use { gallery ->
            gallery.holdGuestPolicy()
            show(gallery)
            field().performTextReplacement("fox")
            applyScore(10)
            field().performTextReplacement("pending draft")
            compose.waitForIdle()
            assertTrue(requests.toString(), requests.isEmpty())
            compose.onNodeWithText("#101").assertDoesNotExist()
            compose.runOnIdle { gallery.setFilter() }
            compose.waitUntil(8_000) { requests.isNotEmpty() }
            assertEquals("fox score:>=10 rating:s" to 1, requests.remove())
            field().assertTextContains("pending draft")
            text(R.string.recent).assertIsDisplayed()
            compose.onNodeWithText("fox").assertIsDisplayed()
            compose.onNodeWithText("pending draft").assertIsDisplayed()
            assertEquals(1, compose.onAllNodesWithText("pending draft").fetchSemanticsNodes().size)
            field().performTextReplacement("fox")
            icon(R.string.search).performClick()
            expectPage("fox score:>=10 rating:s", 101)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test fun toolbarRefreshKeepsThirdPageAndScrollOffset() {
        PoolGalleryFixture().use { gallery ->
            show(gallery)
            field().performTextReplacement("fox")
            applyScore(10)
            val tags = "fox score:>=10 rating:s"
            expectPage(tags, 101)
            text(R.string.gallery_next_page).performClick()
            expectPage(tags, 141, page = 2)
            text(R.string.gallery_next_page).performClick()
            expectPage(tags, 181, page = 3)
            scrollFrom(181, 12)
            val anchor = compose.onNodeWithText("#193")
            val before = anchor.fetchSemanticsNode().positionInRoot.y
            icon(R.string.more_actions).performClick()
            text(R.string.refresh).performClick()
            compose.waitUntil(8_000) { requests.isNotEmpty() }
            assertEquals(tags to 3, requests.remove())
            compose.waitForIdle()
            assertEquals(193, visibleAnchor())
            assertEquals(before, anchor.fetchSemanticsNode().positionInRoot.y)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test fun activityRecreationRetainsPageAndViewportWithoutWritingRecents() {
        PoolGalleryFixture().use { gallery ->
            val content = show(gallery)
            field().performTextReplacement("fox")
            applyScore(10)
            expectPage("fox score:>=10 rating:s", 101)
            text(R.string.gallery_next_page).performClick()
            expectPage("fox score:>=10 rating:s", 141, page = 2)
            scrollFrom(141, 12)
            assertEquals(153, visibleAnchor())
            recreate(content)
            compose.waitUntil(8_000) { visibleAnchor() == 153 }
            compose.onNodeWithText(compose.activity.getString(R.string.gallery_page_number, 2)).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
            field().assertTextContains("fox")
            field().performTextReplacement("draft")
            text(R.string.recent).assertIsDisplayed()
            compose.onNodeWithText("fox").assertIsDisplayed()
            assertTrue(requests.toString(), requests.isEmpty())

            // A repeated write of the same query is invisible until the reader clears history.
            text(R.string.clear_history).performClick()
            text(R.string.recent).assertDoesNotExist()
            recreate(content)
            field().assertIsDisplayed().assertTextContains("draft")
            text(R.string.hint).assertIsDisplayed()
            text(R.string.recent).assertDoesNotExist()
            compose.onNodeWithText("fox").assertDoesNotExist()
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test fun phoneTagSearchAndBack() = journey(startWide = false)
    @Test fun wideTagSearchAndBack() = journey(startWide = true)

    private fun journey(startWide: Boolean) {
        PoolGalleryFixture().use { gallery ->
            wide.value = startWide
            show(gallery)
            field().performTextReplacement("fox")
            applyScore(10)
            expectPage("fox score:>=10 rating:s", 101)
            text(R.string.gallery_next_page).performClick()
            expectPage("fox score:>=10 rating:s", 141, page = 2)
            scrollFrom(141, 12)
            if (startWide) {
                icon(R.string.show_search_pane).performClick()
                field().performTextReplacement("first draft")
            }
            trace("first fox")
            followTag(153, "bear")
            expectPage("bear rating:s", 401)
            scrollFrom(401, 8)
            trace("bear")
            followTag(409, "fox")
            expectPage("fox rating:s", 501)
            if (startWide) icon(R.string.show_search_pane).performClick()
            applyScore(10)
            expectPage("fox score:>=10 rating:s", 101)
            scrollFrom(101, 4)
            if (startWide) icon(R.string.show_search_pane).performClick()
            field().performTextReplacement("last draft")
            icon(R.string.open_saved_searches).performClick()
            text(R.string.saved_searches).assertIsDisplayed()
            back()
            text(R.string.saved_searches).assertIsNotDisplayed()
            field().assertTextContains("last draft")
            compose.runOnIdle { wide.value = !startWide }
            if (icon(R.string.show_search_pane).isDisplayed()) icon(R.string.show_search_pane).performClick()
            field().assertTextContains("last draft")
            compose.runOnIdle { wide.value = startWide }
            field().assertIsDisplayed().assertTextContains("last draft")
            trace("last fox before cancel")
            cancelBack()
            icon(R.string.open_saved_searches).assertIsDisplayed()
            field().assertIsDisplayed().assertTextContains("last draft")
            trace("last fox after cancel")
            val closeMenu = compose.onNodeWithContentDescription("Close navigation menu")
            if (closeMenu.isDisplayed()) {
                back()
                closeMenu.assertIsNotDisplayed()
                field().assertTextContains("last draft")
                trace("last fox after drawer Back")
            }
            backToDetail(409)
            backToSearch("bear", page = 1, anchor = 409)
            if (startWide) icon(R.string.show_search_pane).assertIsDisplayed()
            else field().assertTextContains("bear")
            backToDetail(153)
            backToSearch("first fox", page = 2, anchor = 153)
            field().assertIsDisplayed().assertTextContains(if (startWide) "first draft" else "fox")
            trace("first fox reopened pane")
            compose.onNodeWithText(compose.activity.getString(R.string.advanced_search_count, 1)).assertIsDisplayed()
            assertTrue(requests.toString(), requests.isEmpty())
            selectSearch()
            field().assertTextContains("")
            text(R.string.advanced_search).assertIsDisplayed()
            compose.waitUntil(8_000) { compose.onNodeWithText("fox").isDisplayed() }
            text(R.string.recent).assertIsDisplayed()
            compose.onNodeWithText("bear").assertIsDisplayed()
            compose.onNodeWithText("last draft").assertDoesNotExist()
            compose.onNodeWithText("first draft").assertDoesNotExist()
            field().performTextReplacement("blank draft")
            field().assertTextContains("blank draft")
            selectSearch()
            field().assertIsDisplayed().assertTextContains("blank draft")
            text(R.string.advanced_search).assertIsDisplayed()
            trace("blank reselection")
            assertTrue(requests.toString(), requests.isEmpty())
            back()
            expectPage("rating:s", 901)
            icon(R.string.open_saved_searches).assertDoesNotExist()
        }
    }

    private fun backToDetail(id: Int) {
        back()
        val up = icon(R.string.back)
        compose.waitUntil(8_000) { up.isDisplayed() && !icon(R.string.open_saved_searches).isDisplayed() }
        // A grid card can share the title. Check the artwork on the returned detail itself.
        if (!wide.value) compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.post, id)).assertIsDisplayed()
        record("Back to Post #$id")
    }

    private fun backToSearch(name: String, page: Int, anchor: Int) {
        back()
        val number = compose.onNodeWithText(compose.activity.getString(R.string.gallery_page_number, page))
        compose.waitUntil(8_000) { icon(R.string.open_saved_searches).isDisplayed() && number.isDisplayed() }
        compose.waitForIdle()
        trace("$name after pop")
        assertEquals(name, anchor, visibleAnchor())
    }

    private fun selectSearch() {
        val title = label(R.string.search_page)
        val entries = compose.onAllNodes((hasText(title) or hasContentDescription(title)) and isSelected())
        val visible = entries.fetchSemanticsNodes().indices.single { entries[it].isDisplayed() }
        entries[visible].performClick()
    }

    private fun scrollFrom(first: Int, offset: Int) {
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("#$first"))).performScrollToIndex(offset)
        compose.onNodeWithText("#${first + offset}").assertIsDisplayed()
    }

    private fun followTag(id: Int, tag: String) {
        compose.onNodeWithText("#$id").performSemanticsAction(SemanticsActions.OnClick)
        val original = label(R.string.view_original)
        compose.waitUntil(8_000) { compose.onAllNodesWithText(original).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(original)))
            .performScrollToNode(hasText(tag))
        compose.onNodeWithText(tag).performClick()
    }

    private fun cancelBack() {
        val dispatcher = compose.activity.navigationEventDispatcher
        val input = DirectNavigationEventInput()
        compose.runOnIdle { dispatcher.addInput(input) }
        try {
            compose.runOnIdle { input.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT)) }
            compose.runOnIdle { input.backProgressed(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = .5f)) }
            compose.waitUntil(8_000) { dispatcher.transitionState.value is NavigationEventTransitionState.InProgress }
            compose.runOnIdle { input.backCancelled() }
            compose.waitUntil(8_000) { dispatcher.transitionState.value is NavigationEventTransitionState.Idle }
            compose.waitForIdle()
        } finally {
            compose.runOnIdle { dispatcher.removeInput(input) }
        }
    }

    private fun visibleAnchor(): Int? = compose.onAllNodes(hasText("#", substring = true))
        .fetchSemanticsNodes().firstNotNullOfOrNull { node ->
            val id = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull { it.text.startsWith("#") }
                ?.text?.removePrefix("#")?.toIntOrNull()
            id?.takeIf { compose.onNodeWithText("#$it").isDisplayed() }
        }

    private fun trace(step: String) {
        val anchor = visibleAnchor()
        val draft = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.EditableText)
        record("$step wide=${wide.value} anchor=$anchor draft=$draft paneClosed=${icon(R.string.show_search_pane).isDisplayed()} menuOpen=${compose.onNodeWithContentDescription("Close navigation menu").isDisplayed()}")
    }

    private fun record(message: String) {
        Log.i("SearchJourney", message)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("stream", "SearchJourney: $message\n")
        })
    }
}
