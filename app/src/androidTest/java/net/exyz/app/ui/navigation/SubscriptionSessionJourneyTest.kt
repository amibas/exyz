package net.exyz.app.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import net.exyz.app.R
import net.exyz.app.model.Site
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Log variable read coverage and return targets without making current defects requirements. */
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

    @Test fun hiddenGapRemainsNewAfterReadingHigherAndLowerPosts() {
        SubscriptionSessionFixture(gapScenario = true).use { f ->
            compose.setContent { f.Show() }
            await(post(103))
            compose.onNode(post(102)).assertDoesNotExist()
            open(103)
            compose.waitUntil(10_000) { f.records().first.any { it.artistTag == "alpha" && 103L in it.readPostIds } }
            back()
            open(101)
            compose.waitUntil(10_000) { f.records().first.any { it.artistTag == "alpha" && it.readPostIds.containsAll(setOf(101L, 103L)) } }
            back()
            compose.runOnIdle { f.revealHidden() }
            await(post(102))
            compose.onNodeWithTag("post_new_badge_102", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("post_new_badge_101", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("post_new_badge_103", useUnmergedTree = true).assertDoesNotExist()
        }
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
        }
    }

    @Test fun relatedCollaborationOutsideLoadedFeed() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            detailList().performScrollToNode(hasText(text(R.string.artwork_related)))
            val child = hasContentDescription("#104") and hasClickAction()
            await(child)
            compose.onNode(child).performScrollTo().assertIsDisplayed().performClick()
            awaitDetail(104)
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 104L } }
            observe(f, "unloaded collaboration")
            back()
            awaitDetail(103)
            back()
            await(post(101))
            observe(f, "badges after related")
        }
    }

    @Test fun ordinarySearchDoesNotConsumeSubscriptions() {
        SubscriptionSessionFixture().use { f ->
            val before = f.records().first
            compose.setContent { f.Show(AppRoute.Search("fixture")) }
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            assertEquals(before, f.records().first)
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
            observe(f, "left while refreshing")
            val before = f.records()
            releaseLate(f)
            observe(f, "late 901 released")
            assertEquals(before, f.records())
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
            assertTrue(f.records().second.isEmpty())
        }
    }

    @Test fun artistSwitchThenMarkAllWithPartialData() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            compose.onNodeWithTag("subscriptions_filter_beta").performClick()
            await(post(102))
            compose.onNodeWithTag("subscriptions_filter_beta").assertIsSelected()
            observe(f, "switched to beta")
            val action = hasContentDescription(text(R.string.subscriptions_mark_all_read))
            await(action)
            compose.onNode(action).performClick()
            compose.waitUntil(10_000) { !present(action) }
            observe(f, "mark all")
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
            val browse = hasText(text(R.string.browse)) and !hasClickAction()
            compose.waitUntil(10_000) { compose.onNode(browse).isDisplayed() }
            compose.onNodeWithText(text(R.string.hint_post)).assertDoesNotExist()
            compose.onNode(hasText("#103") and !hasClickAction()).assertDoesNotExist()
            observe(f, "Back after account change under tag Search")
            assertEquals(before, f.records())
        }
    }

    @Test fun permittedSignInReturn() = signIn(false)
    @Test fun forbiddenSignInReturn() = signIn(true)

    private fun signIn(denied: Boolean) {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            val before = f.records().second
            compose.onNodeWithContentDescription(text(R.string.favorite)).performClick()
            await(hasText(text(R.string.username)))
            compose.onNodeWithText(text(R.string.username)).performTextInput("Reader")
            f.denyDetail = denied
            val key = compose.onNodeWithText(text(R.string.api_key))
            key.performTextInput("fixture-key")
            key.performImeAction()
            compose.waitUntil(10_000) { f.requests.any { it.contains(":Reader:signed:settings:") } }
            val header = hasText(text(R.string.hint_post))
            compose.waitUntil(10_000) { present(header) || (present(hasTestTag("subscriptions_filter_all")) && present(post(101))) }
            val detail = present(header)
            observe(f, "denied=$denied detail=$detail selectedAlpha=${present(hasTestTag("subscriptions_filter_alpha") and isSelected())}")
            if (denied) {
                assertFalse(detail)
                compose.onNode(post(103)).assertDoesNotExist()
            } else if (detail) {
                awaitDetail(103)
            } else {
                compose.onNode(post(103)).assertIsDisplayed()
            }
            assertTrue(f.requests.none { it.contains(":set_favorite:") })
            assertEquals(before, f.records().second)
        }
    }

    @Test fun siteSwitchReleasesOldHostAndKeepsIdenticalIdsSeparate() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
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
            open()
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 103L } }
            assertEquals(Site.BLEP, f.records().second.single().site)
            assertEquals(Site.E621, f.records(Site.E621).second.single().site)
            observe(f, "Blep same Post ID")
        }
    }
}
