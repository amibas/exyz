package net.exyz.app.ui.navigation

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.ui.PostNavigationFixture
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Drive the production stack and check durable subscription coverage alongside visible badges. */
class SubscriptionSessionJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun text(id: Int) = compose.activity.getString(id)
    private fun post(id: Int) = hasContentDescription(compose.activity.getString(R.string.post, id))
    private fun present(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { present(matcher) }
    }
    private fun back() {
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.waitForIdle()
    }
    private fun open(id: Int = 103) {
        await(post(id))
        compose.onNode(post(id)).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        awaitDetail(id)
    }
    private fun awaitDetail(id: Int) {
        val title = hasText("#$id") and !hasClickAction()
        compose.waitUntil(10_000) {
            compose.onNodeWithText(text(R.string.hint_post)).isDisplayed() && compose.onNode(title).isDisplayed()
        }
    }
    private fun selectAlpha(f: SubscriptionSessionFixture) {
        compose.setContent { f.Show() }
        await(post(103))
        compose.onNodeWithTag("subscriptions_filter_alpha").performClick()
        compose.waitUntil(10_000) { f.requests.any { it.contains(":search:alpha") } }
        compose.waitUntil(10_000) { present(post(101)) && !present(post(102)) }
        compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
        compose.onNodeWithTag("post_new_badge_103", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(post(107)).assertDoesNotExist()
        compose.onNode(post(65)).assertDoesNotExist()
        observe(f, "alpha presented 103,101 and offscreen 65; hidden 107; page-two buffer 62..60; continuation failure=${f.failAlphaContinuation}")
    }
    private val alphaPage = (63L..99L).toSet() + setOf(101L, 103L)
    private fun awaitReads(f: SubscriptionSessionFixture, alpha: Set<Long>, beta: Set<Long>, gamma: Set<Long>? = null) {
        val expected = mutableMapOf("alpha" to alpha, "beta" to beta)
        if (gamma != null) expected["gamma"] = gamma
        compose.waitUntil(10_000) { f.records().first.associate { it.artistTag to it.readPostIds } == expected }
        assertTrue(f.records().first.all { it.lastSeenPostId == 50L })
    }
    private fun assertUnread(filter: String, count: Int) {
        val description = compose.activity.resources.getQuantityString(R.plurals.subscriptions_unread_count, count, count)
        compose.onNodeWithTag("subscriptions_unread_$filter", useUnmergedTree = true)
            .assertIsDisplayed().assertContentDescriptionEquals(description)
    }
    private fun related(id: Int, parent: Boolean = false) {
        detailList().performScrollToNode(hasText(text(R.string.artwork_related)))
        val label = if (parent) "${text(R.string.artwork_parent)} #$id" else "#$id"
        val card = hasContentDescription(label) and hasClickAction()
        await(card)
        compose.onNode(card).performScrollTo().assertIsDisplayed().performClick()
        awaitDetail(id)
    }
    private fun observe(f: SubscriptionSessionFixture, stage: String) {
        val badges = compose.onAllNodes(SemanticsMatcher("unread badges") {
            val tag = it.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
            tag.startsWith("subscriptions_unread_") || tag.startsWith("post_new_badge_")
        }, useUnmergedTree = true).fetchSemanticsNodes().map {
            val tag = it.config[SemanticsProperties.TestTag]
            val count = it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            if (count == null) tag else "$tag=$count"
        }
        f.observe("$stage badges=$badges")
    }
    private fun detailList(): SemanticsNodeInteraction {
        // Scrolling to the tags disposes the offscreen View original button.
        val list = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.waitUntil(10_000) { compose.onNode(list).isDisplayed() }
        return compose.onNode(list)
    }
    private fun followTag() {
        val tag = hasText("fixture tag") and hasClickAction()
        detailList().performScrollToNode(tag)
        compose.onNode(tag).performScrollTo()
        compose.onNode(tag).assertIsDisplayed().performClick()
        val reveal = hasContentDescription(text(R.string.show_search_pane))
        val field = hasSetTextAction() and hasText("fixture_tag")
        compose.waitUntil(10_000) { compose.onNode(field or reveal).isDisplayed() }
        if (compose.onNode(reveal).isDisplayed()) compose.onNode(reveal).performClick()
        compose.waitUntil(10_000) { compose.onNode(field).isDisplayed() }
    }
    private fun awaitTagResult(id: Int) {
        val result = post(id) and hasClickAction()
        compose.waitUntil(10_000) { compose.onNode(result).isDisplayed() }
        compose.onNodeWithText(text(R.string.hint_post)).assertDoesNotExist()
    }
    private fun releaseLate(f: SubscriptionSessionFixture) {
        f.releaseSearch.complete(Unit)
        compose.waitUntil(10_000) { f.lateResponse.isCompleted }
        compose.waitForIdle()
        compose.onNode(post(901)).assertDoesNotExist()
    }

    @Test fun selectedArtistSurvivesDetailLoginTagSearchAndBack() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            observe(f, "collaboration detail")
            compose.onNodeWithContentDescription(text(R.string.favorite)).performClick()
            await(hasText(text(R.string.username)))
            observe(f, "covered by Login")
            back()
            awaitDetail(103)
            followTag()
            awaitTagResult(103)
            observe(f, "covered by tag Search")
            back()
            awaitDetail(103)
            observe(f, "detail re-entry")
            back()
            await(post(101))
            compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
            observe(f, "returned to artist")
            awaitReads(f, setOf(103L), setOf(103L))
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test fun relatedCollaborationOutsideLoadedFeed() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            awaitReads(f, setOf(103L), setOf(103L))
            related(104)
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 104L } }
            observe(f, "unloaded collaboration")
            awaitReads(f, setOf(103L, 104L), setOf(103L, 104L))
            val beforeBack = f.records()
            assertEquals(listOf(104L to 1_002L, 103L to 1_001L), beforeBack.second.map { it.postId to it.viewedAt })
            back()
            awaitDetail(103)
            back()
            await(post(101))
            observe(f, "badges after related")
            assertEquals(beforeBack, f.records())
            assertUnread("all", 39)
            assertUnread("alpha", 38)
            assertUnread("beta", 1)
            compose.onNodeWithTag("post_new_badge_103", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun restoredDetailStaysUnreadUntilExplicitRelatedUnwind() {
        SubscriptionSessionFixture().use { f ->
            val repository = f.session.libraries.artistSubscriptions
            runBlocking {
                check(repository.subscribe("gamma")) // Only credited on 104, outside the feed.
                repository.updateLastSeen(mapOf("gamma" to 50L))
            }
            val before = f.records()
            val restoration = StateRestorationTester(compose)
            restoration.setContent { f.Show(AppRoute.PostDetail(103, PostDetailSource.SUBSCRIPTIONS)) }
            awaitDetail(103)
            restoration.emulateSavedInstanceStateRestore()
            awaitDetail(103)
            compose.runOnIdle { f.revealHidden() }
            awaitDetail(103)
            assertEquals(before, f.records())
            related(104)
            awaitReads(f, setOf(104L), setOf(104L), setOf(104L))
            compose.waitUntil(10_000) { f.records().second.singleOrNull()?.postId == 104L }
            val beforePreview = f.records()
            val dispatcher = compose.runOnIdle { compose.activity.navigationEventDispatcher }
            val input = DirectNavigationEventInput()
            compose.runOnIdle { dispatcher.addInput(input) }
            try {
                compose.runOnIdle { input.backStarted(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT)) }
                compose.runOnIdle { input.backProgressed(NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = .5f)) }
                compose.waitUntil(10_000) { dispatcher.transitionState.value is NavigationEventTransitionState.InProgress }
                compose.runOnIdle { input.backCancelled() }
                awaitDetail(104)
                assertEquals(beforePreview, f.records())
            } finally {
                compose.runOnIdle { dispatcher.removeInput(input) }
            }
            related(103, parent = true)
            awaitReads(f, setOf(103L, 104L), setOf(103L, 104L), setOf(104L))
            compose.waitUntil(10_000) { f.records().second.firstOrNull()?.postId == 103L }
            assertEquals(listOf(103L to 1_002L, 104L to 1_001L), f.records().second.map { it.postId to it.viewedAt })
            back()
            await(post(101))
            compose.onNodeWithText(text(R.string.hint_post)).assertDoesNotExist()
        }
    }

    @Test fun tagSearchOverArtistStartsAnIndependentVisit() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            awaitReads(f, setOf(103L), setOf(103L))
            f.heldQuery = "fixture_tag"
            f.releaseSearch.complete(Unit)
            followTag()
            awaitTagResult(901)
            open(901)
            compose.waitUntil(10_000) { f.records().second.firstOrNull()?.postId == 901L }
            back()
            awaitTagResult(901)
            back()
            awaitDetail(103)
            back()
            await(post(101))
            compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(listOf(901L to 1_002L, 103L to 1_001L), f.records().second.map { it.postId to it.viewedAt })
            awaitReads(f, setOf(103L), setOf(103L))
        }
    }

    private fun startSubscribed(g: PostNavigationFixture, route: AppRoute = AppRoute.Subscriptions) {
        g.pageMode(false)
        g.subscribe()
        runBlocking { g.libraries.artistSubscriptions.updateLastSeen(mapOf("artist" to 10L)) }
        if (route == AppRoute.History) g.seedHistory()
        if (route == AppRoute.Bookmarks) g.seedFolder()
        g.start(route)
        compose.setContent { g.Show() }
        await(card(11))
    }

    private fun card(id: Int) = hasText("#$id") and hasClickAction() and isEnabled()
    private fun openCard(id: Int) {
        compose.onNode(card(id)).performSemanticsAction(SemanticsActions.OnClick)
        awaitDetail(id)
    }

    private fun independentOrigin(route: AppRoute) {
        PostNavigationFixture().use { g ->
            startSubscribed(g, route)
            val before = g.subscriptions()
            openCard(11)
            compose.waitUntil(10_000) { g.history().any { it.postId == 11L && it.viewedAt == 1_001L } }
            back()
            await(card(11))
            assertEquals(before, g.subscriptions())
        }
    }

    @Test fun ordinarySearchDoesNotConsumeSubscriptions() = independentOrigin(AppRoute.Search("fox"))
    @Test fun historyDoesNotConsumeSubscriptions() = independentOrigin(AppRoute.History)
    @Test fun bookmarksDoNotConsumeSubscriptions() = independentOrigin(AppRoute.Bookmarks)
    @Test fun browseDoesNotConsumeSubscriptions() = independentOrigin(AppRoute.Browse)

    private fun neighbor(action: Int): SemanticsNodeInteraction {
        val button = hasText(text(action)) and isEnabled()
        detailList().performScrollToNode(button)
        return compose.onNode(button).performScrollTo().assertIsDisplayed()
    }

    @Test fun subscriptionWriteFailureDoesNotSuppressHistory() = failedVisitWrite(history = false)

    @Test fun historyWriteFailureDoesNotSuppressSubscriptionReads() = failedVisitWrite(history = true)

    private fun failedVisitWrite(history: Boolean) {
        val database = "visit-write-failure-${System.nanoTime()}.db"
        val credited = mapOf("alpha" to setOf(103L), "beta" to setOf(103L))
        try {
            SubscriptionSessionFixture(database).use { f ->
                compose.setContent { f.Show() }
                await(post(103))
                val target = InstrumentationRegistry.getInstrumentation().targetContext
                val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                SQLiteDatabase.openDatabase(target.getDatabasePath(database).path, null, flags).use { sqlite ->
                    val targetWrite = if (history) "INSERT ON browsing_history" else "UPDATE ON artist_subscriptions"
                    sqlite.execSQL("CREATE TRIGGER reject_visit BEFORE $targetWrite " +
                        "BEGIN SELECT RAISE(ABORT, 'controlled write failure'); END")
                    open()
                    await(hasText(text(R.string.generic_error)))
                    if (history) {
                        compose.waitUntil(10_000) { f.records().first.associate { it.artistTag to it.readPostIds } == credited }
                        assertTrue(f.records().second.isEmpty())
                    } else {
                        compose.waitUntil(10_000) { f.records().second.singleOrNull()?.postId == 103L }
                        assertTrue(f.records().first.all { it.readPostIds.isEmpty() })
                        assertEquals(1_001L, f.records().second.single().viewedAt)
                    }
                    sqlite.execSQL("DROP TRIGGER reject_visit")
                }
                back()
                await(post(103))
                if (history) assertTrue(f.records().second.isEmpty())
                open()
                compose.waitUntil(10_000) { f.records().first.associate { it.artistTag to it.readPostIds } == credited }
                compose.waitUntil(10_000) { f.records().second.singleOrNull()?.viewedAt == 1_002L }
                assertEquals(103L, f.records().second.single().postId)
            }
        } finally {
            compose.activity.deleteDatabase(database)
        }
    }

    @Test fun directAndNeighborVisitsMarkOnlyTheirPostsWithHistoryDisabled() {
        PostNavigationFixture().use { g ->
            g.recordHistory(false)
            startSubscribed(g)
            openCard(12)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(12L) }
            neighbor(R.string.next_artwork).performClick()
            awaitDetail(11)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(11L, 12L) }
            neighbor(R.string.previous_artwork).performClick()
            awaitDetail(12)
            neighbor(R.string.previous_artwork).performClick()
            awaitDetail(13)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(11L, 12L, 13L) }
            back()
            await(card(11))
            compose.onNodeWithTag("subscriptions_unread_all", useUnmergedTree = true).assertDoesNotExist()
            assertTrue(g.history().isEmpty())
        }
    }

    @Test fun directAndNeighborClicksHiddenBeforeFirstDisplayStayUnread() {
        PostNavigationFixture().use { g ->
            startSubscribed(g)
            fun hideBeforeDisplay(node: SemanticsNodeInteraction, id: Int) {
                val click = node.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                compose.runOnIdle {
                    check(click())
                    g.filter("tag_$id")
                }
                await(hasText(text(R.string.filtered_post)))
                compose.onNodeWithText("#$id").assertDoesNotExist()
            }
            hideBeforeDisplay(compose.onNode(card(13)), 13)
            assertTrue(g.subscriptions().single().readPostIds.isEmpty())
            assertTrue(g.history().isEmpty())
            back()
            await(card(12))
            openCard(12)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(12L) }
            hideBeforeDisplay(neighbor(R.string.next_artwork), 11)
            assertEquals(setOf(12L), g.subscriptions().single().readPostIds)
            assertEquals(listOf(12L to 1_001L), g.history().map { it.postId to it.viewedAt })
        }
    }

    @Test fun successfulRetryOfUnseenSubscriptionPostCountsOnceAcrossPolicyRedisplay() {
        PostNavigationFixture().use { g ->
            startSubscribed(g)
            g.missingId = 90
            compose.runOnIdle { g.navigator.openPost(90, PostDetailSource.SUBSCRIPTIONS) }
            await(hasText(text(R.string.not_found)))
            assertTrue(g.history().isEmpty())
            assertTrue(g.subscriptions().single().readPostIds.isEmpty())

            g.missingId = null
            compose.onNodeWithText(text(R.string.retry)).performClick()
            awaitDetail(90)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(90L) }
            compose.waitUntil(10_000) { g.history().singleOrNull()?.viewedAt == 1_001L }
            compose.runOnIdle { g.filter("tag_90") }
            await(hasText(text(R.string.filtered_post)))
            compose.runOnIdle { g.filter("") }
            awaitDetail(90)
            back()
            await(card(11))
            openCard(11)
            compose.waitUntil(10_000) { g.history().firstOrNull()?.postId == 11L }
            assertEquals(listOf(11L to 1_002L, 90L to 1_001L), g.history().map { it.postId to it.viewedAt })
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(90L, 11L) }
            assertTrue(g.progress().isEmpty())
        }
    }

    @Test fun failedAndAbandonedSubscriptionOpeningsStayUnread() {
        PostNavigationFixture().use { g ->
            startSubscribed(g)
            val before = g.subscriptions()
            g.missingId = 90
            compose.runOnIdle { g.navigator.openPost(90, PostDetailSource.SUBSCRIPTIONS) }
            await(hasText(text(R.string.not_found)))
            back()
            await(card(11))
            g.delayedId = 91
            compose.runOnIdle { g.navigator.openPost(91, PostDetailSource.SUBSCRIPTIONS) }
            compose.waitUntil(10_000) { g.requestStarted.count == 0L }
            back()
            await(card(11))
            g.releaseRequest.countDown()
            compose.waitForIdle()
            assertEquals(before, g.subscriptions())
            assertTrue(g.history().isEmpty())
            openCard(11)
            compose.waitUntil(10_000) { g.subscriptions().single().readPostIds == setOf(11L) }
            compose.waitUntil(10_000) { g.history().singleOrNull()?.postId == 11L }
            assertEquals(1_001L, g.history().single().viewedAt)
        }
    }

    @Test fun departureWhileRefreshIsHeld() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            f.heldQuery = "alpha"
            compose.onNodeWithContentDescription(text(R.string.refresh)).performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            compose.onNode(post(103)).assertIsDisplayed()
            f.heldQuery = null
            back()
            await(hasText(text(R.string.browse)) or hasContentDescription(text(R.string.browse)))
            awaitReads(f, alphaPage, emptySet())
            observe(f, "left while refreshing")
            val before = f.records()
            releaseLate(f)
            observe(f, "late 901 released")
            assertEquals(before, f.records())
        }
    }

    @Test fun coveredRefreshDoesNotReplaceLastPresentedReads() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            f.heldQuery = "alpha"
            compose.onNodeWithContentDescription(text(R.string.refresh)).performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            open()
            followTag()
            awaitTagResult(103)
            f.heldQuery = null
            f.releaseSearch.complete(Unit)
            compose.waitUntil(10_000) { f.lateResponse.isCompleted }
            val browse = (hasText(text(R.string.browse)) or hasContentDescription(text(R.string.browse))) and hasClickAction()
            compose.onAllNodes(browse).onFirst().performClick()
            awaitReads(f, alphaPage, setOf(103L))
            assertFalse(901L in f.records().first.single { it.artistTag == "alpha" }.readPostIds)
        }
    }

    @Test fun mainNavigationClearsCoveredArtistOnlyAfterTagSearch() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            followTag()
            awaitTagResult(103)
            awaitReads(f, setOf(103L), setOf(103L))
            val browse = (hasText(text(R.string.browse)) or hasContentDescription(text(R.string.browse))) and hasClickAction()
            compose.onAllNodes(browse).onFirst().assertIsDisplayed().performClick()
            await(hasText(text(R.string.browse)) and !hasClickAction())
            awaitReads(f, alphaPage, setOf(103L))
            assertEquals(listOf(103L), f.records().second.map { it.post.id })
        }
    }

    @Test fun refreshPresentedBeforeBackReplacesOldPageForDeparture() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            f.heldQuery = "alpha"
            compose.onNodeWithContentDescription(text(R.string.refresh)).performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            f.heldQuery = null
            f.releaseSearch.complete(Unit)
            await(post(901))
            compose.onNode(post(103)).assertDoesNotExist()
            back()
            awaitReads(f, setOf(901L), emptySet())
        }
    }

    @Test fun accountInvalidationReloadsSelectedArtistWithoutLeaving() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            val before = f.records()
            compose.runOnIdle { f.switchAccount("Other", "account-b") }
            compose.waitUntil(10_000) { f.requests.any { it.contains(":replacement:search:alpha") } }
            await(post(101))
            compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(before, f.records())
            back()
            awaitReads(f, alphaPage, emptySet())
        }
    }

    @Test fun emptyArtistDuringInitialLoadDoesNotConsumeAllFeed() {
        SubscriptionSessionFixture().use { f ->
            val before = f.records()
            compose.setContent { f.Show() }
            await(post(103))
            f.heldQuery = "alpha"
            compose.onNodeWithTag("subscriptions_filter_alpha").performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            compose.onNode(post(103)).assertDoesNotExist()
            back()
            await(hasText(text(R.string.browse)) and !hasClickAction())
            releaseLate(f)
            assertEquals(before, f.records())
        }
    }

    @Test fun recreateRestoresOnlyStillSubscribedArtistsWithoutReading() {
        val database = "selected-artist-${System.nanoTime()}.db"
        val scenario = compose.activityRule.scenario
        fun attach(f: SubscriptionSessionFixture) = scenario.onActivity { activity -> activity.setContent { f.Show() } }
        try {
            SubscriptionSessionFixture(database).use { first ->
                attach(first)
                await(post(103))
                compose.onNodeWithTag("subscriptions_filter_alpha").performClick()
                compose.waitUntil(10_000) { first.requests.any { it.contains(":search:alpha") } }
                await(post(101))
                scenario.recreate()
            }
            SubscriptionSessionFixture(database).use { restored ->
                attach(restored)
                await(post(101))
                compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
                compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
                assertTrue(restored.records().first.all { it.readPostIds.isEmpty() })
                scenario.recreate()
            }
            SubscriptionSessionFixture(database).use { deleted ->
                val repository = deleted.session.libraries.artistSubscriptions
                runBlocking { repository.unsubscribe("alpha") }
                attach(deleted)
                await(post(103))
                compose.onNodeWithTag("subscriptions_filter_all").assertIsSelected()
                compose.onNodeWithTag("subscriptions_filter_alpha").assertDoesNotExist()
                assertTrue(deleted.records().first.single().readPostIds.isEmpty())
            }
        } finally {
            compose.activity.deleteDatabase(database)
        }
    }

    @Test fun markAllIncludesArtistListsAfterReturningToAll() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            f.heldQuery = "~alpha"
            compose.onNodeWithTag("subscriptions_filter_all").performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            f.releaseSearch.complete(Unit)
            await(post(901))
            compose.onNodeWithTag("subscriptions_filter_all").assertIsSelected()
            compose.waitUntil(10_000) { compose.onNodeWithTag("post_new_badge_901", useUnmergedTree = true).isDisplayed() }
            awaitReads(f, alphaPage, emptySet())
            // All now has 901. Alpha still supplies the collaboration 103, but only the old All page had 102.
            assertUnread("all", 2)
            assertUnread("alpha", 1)
            assertUnread("beta", 1)
            val action = hasContentDescription(text(R.string.subscriptions_mark_all_read))
            compose.onNode(action).performClick()
            compose.waitUntil(10_000) { !present(action) }
            observe(f, "mark all after replacing All with 901")
            awaitReads(f, alphaPage + 901L, setOf(103L))

            compose.onNodeWithTag("subscriptions_filter_beta").performClick()
            compose.waitUntil(10_000) { compose.onNodeWithTag("post_new_badge_102", useUnmergedTree = true).isDisplayed() }
            compose.onNode(post(103)).assertIsDisplayed()
            compose.onNodeWithTag("post_new_badge_103", useUnmergedTree = true).assertDoesNotExist()
            assertUnread("beta", 1)
            compose.onNode(action).performClick()
            compose.waitUntil(10_000) { !present(action) }
            awaitReads(f, alphaPage + 901L, setOf(102L, 103L))
        }
    }

    @Test fun markAllAfterPartialArtistLoad() {
        SubscriptionSessionFixture().use { f ->
            f.failAlphaContinuation = true
            selectAlpha(f)
            compose.waitUntil(10_000) { f.continuationFailed.isCompleted }
            observe(f, "partial alpha page before mark all")
            val action = hasContentDescription(text(R.string.subscriptions_mark_all_read))
            await(action)
            compose.onNode(action).performClick()
            compose.waitUntil(10_000) { !present(action) }
            observe(f, "partial alpha page after mark all")
            awaitReads(f, alphaPage - 63L, setOf(102L, 103L))
            assertTrue(f.records().second.isEmpty())
        }
    }

    @Test fun artistSwitchThenMarkAllWithPartialData() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            compose.onNodeWithTag("subscriptions_filter_beta").performClick()
            await(post(102))
            compose.onNodeWithTag("subscriptions_filter_beta").assertIsSelected()
            awaitReads(f, alphaPage, emptySet())
            observe(f, "switched to beta")
            val action = hasContentDescription(text(R.string.subscriptions_mark_all_read))
            await(action)
            compose.onNode(action).performClick()
            compose.waitUntil(10_000) { !present(action) }
            observe(f, "mark all")
            awaitReads(f, alphaPage, setOf(102L, 103L))
            assertTrue(f.records().second.isEmpty())
        }
    }

    @Test fun lateResponseAfterAccountChange() = replaceAccount("Other")
    @Test fun lateResponseAfterSameUsernameCredentialReplacement() = replaceAccount("Reader")

    private fun replaceAccount(next: String) {
        SubscriptionSessionFixture().use { f ->
            f.heldQuery = "fixture"
            compose.runOnIdle { f.switchAccount("Reader", "account-a") }
            compose.setContent { f.Show(AppRoute.Search("fixture")) }
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            assertTrue(f.requests.any { it.contains(":first:search:fixture") })
            f.heldQuery = null
            compose.runOnIdle { f.switchAccount(next, "account-b") }
            await(post(702))
            assertTrue(f.requests.any { it.contains(":replacement:search:fixture") })
            releaseLate(f)
            compose.onNode(post(702)).assertIsDisplayed()
            observe(f, "late first response after switching to $next")
            compose.runOnIdle { f.switchAccount("", "") }
            await(post(103))
            compose.onNode(post(702)).assertDoesNotExist()
            assertTrue(f.records().second.isEmpty())
            observe(f, "signed out")
        }
    }

    @Test fun switchingUnderTagSearchInvalidatesCoveredDetail() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            followTag()
            awaitTagResult(103)
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            val before = f.records()
            observe(f, "tag Search before account change")
            compose.runOnIdle { f.switchAccount("Other", "account-b") }
            awaitTagResult(702)
            compose.onNode(post(103)).assertDoesNotExist()
            compose.onNode(hasSetTextAction()).assertIsDisplayed().assertTextContains("fixture_tag")
            back()
            await(post(101))
            compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("post_new_badge_103", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.hint_post)).assertDoesNotExist()
            compose.onNode(hasText("#103") and !hasClickAction()).assertDoesNotExist()
            observe(f, "Back after account change under tag Search")
            assertEquals(before, f.records())
        }
    }

    @Test fun permittedSignInReturn() = signIn(false)
    @Test fun forbiddenSignInReturn() = signIn(true)

    private fun signInFromFavorite(f: SubscriptionSessionFixture) {
        compose.onNodeWithContentDescription(text(R.string.favorite)).performClick()
        await(hasText(text(R.string.username)))
        compose.onNodeWithText(text(R.string.username)).performTextInput("Reader")
        val key = compose.onNodeWithText(text(R.string.api_key))
        key.performTextInput("fixture-key")
        key.performImeAction()
        compose.waitUntil(10_000) { f.requests.any { it.contains(":Reader:signed:settings:") } }
    }

    private fun signIn(denied: Boolean) {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            awaitReads(f, setOf(103L), setOf(103L))
            compose.waitUntil(10_000) { f.records().second.singleOrNull()?.viewedAt == 1_001L }
            val before = f.records()
            f.denyDetail = denied
            signInFromFavorite(f)
            if (!denied) {
                awaitDetail(103)
                assertTrue(f.requests.any { it.contains(":Reader:signed:post:") })
                back()
            }
            await(post(101))
            compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.hint_post)).assertDoesNotExist()
            if (denied) compose.onNode(post(103)).assertDoesNotExist()
            else compose.onNode(post(103)).assertIsDisplayed()
            observe(f, "returned to selected artist after Login denied=$denied")
            assertTrue(f.requests.none { it.contains(":set_favorite:") })
            assertEquals(before, f.records())
        }
    }

    @Test fun loginReturnsToPermittedPostWithoutReusingTheGuestSearchSequence() {
        SubscriptionSessionFixture().use { f ->
            compose.setContent { f.Show(AppRoute.Search("alpha")) }
            open()
            compose.waitUntil(10_000) { f.records().second.singleOrNull()?.viewedAt == 1_001L }
            val before = f.records()
            neighbor(R.string.next_artwork).assertIsEnabled()
            signInFromFavorite(f)
            awaitDetail(103)
            compose.waitUntil(10_000) { f.requests.any { it.contains(":Reader:signed:search:alpha") } }
            detailList().performScrollToNode(hasText(text(R.string.previous_artwork)))
            compose.onNodeWithText(text(R.string.previous_artwork)).assertIsNotEnabled()
            compose.onNodeWithText(text(R.string.next_artwork)).assertIsNotEnabled()
            back()
            awaitTagResult(103)
            assertTrue(f.requests.none { it.contains(":set_favorite:") })
            assertEquals(before, f.records())
        }
    }

    @Test fun siteSwitchReleasesOldHostAndKeepsIdenticalIdsSeparate() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            awaitReads(f, setOf(103L), setOf(103L))
            val previous = f.session
            assertNotNull(previous.postCache.get(103))
            f.heldQuery = "fixture_tag"
            followTag()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            f.heldQuery = null
            compose.runOnIdle { f.switchSite(Site.BLEP) }
            await(post(801))
            compose.onNode(post(801)).assertIsDisplayed()
            compose.onNode(hasSetTextAction() and hasText("fixture_tag")).assertDoesNotExist()
            releaseLate(f)
            observe(f, "Blep Browse after late e621 tag Search")
            assertNull(previous.postCache.get(103))
            assertNull(previous.postCache.get(901))
            assertTrue(f.records().second.isEmpty())
            val other = f.session.libraries.artistSubscriptions
            runBlocking {
                check(other.subscribe("alpha"))
                other.updateLastSeen(mapOf("alpha" to 50L))
            }
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            assertEquals(Site.BLEP, f.records().second.single().site)
            assertEquals(Site.E621, f.records(Site.E621).second.single().site)
            assertTrue(f.records().first.single().readPostIds.isEmpty())
            assertEquals(setOf(103L), f.records(Site.E621).first.single { it.artistTag == "alpha" }.readPostIds)
            observe(f, "Blep same Post ID")
        }
    }
}
