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
        compose.onNode(post(id)).performSemanticsAction(SemanticsActions.OnClick)
        await(hasText("#$id"))
    }
    private fun selectAlpha(f: SubscriptionSessionFixture) {
        compose.setContent { f.Show() }
        await(post(103))
        compose.onNodeWithTag("subscriptions_filter_alpha").performClick()
        compose.waitUntil(10_000) { f.requests.any { it.contains(":search:alpha") } }
        compose.waitUntil(10_000) { present(post(101)) && !present(post(102)) }
        compose.onNodeWithTag("subscriptions_filter_alpha").assertIsSelected()
        compose.onNode(post(107)).assertDoesNotExist()
        compose.onNode(post(65)).assertDoesNotExist()
        observe(f, "alpha presented 103,101 and offscreen 65; hidden 107; page-two buffer 62..60; continuation failure=${f.failAlphaContinuation}")
    }
    private fun observe(f: SubscriptionSessionFixture, stage: String) {
        val badges = compose.onAllNodes(SemanticsMatcher("unread badges") {
            val tag = it.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
            tag.startsWith("subscriptions_unread_") || tag.startsWith("post_new_badge_")
        }, useUnmergedTree = true).fetchSemanticsNodes().map {
            it.config[SemanticsProperties.TestTag] to it.config.getOrNull(SemanticsProperties.Text)?.joinToString()
        }
        f.observe("$stage badges=$badges")
    }
    private fun detailList(): SemanticsNodeInteraction {
        val original = hasText(text(R.string.view_original))
        await(original)
        return compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(original))
    }
    private fun followTag() {
        detailList().performScrollToNode(hasText("fixture tag"))
        compose.onNodeWithText("fixture tag").performClick()
        await(hasSetTextAction())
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
            await(hasText("#103"))
            followTag()
            await(post(103))
            observe(f, "covered by tag Search")
            back()
            await(hasText("#103"))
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
            detailList().performScrollToNode(hasContentDescription("#104"))
            compose.onNodeWithContentDescription("#104").performClick()
            await(hasText("#104"))
            compose.waitUntil(10_000) { f.records().second.any { it.post.id == 104L } }
            observe(f, "unloaded collaboration")
            back()
            await(hasText("#103"))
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
            f.holdSearch = true
            compose.onNodeWithContentDescription(text(R.string.refresh)).performClick()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            compose.onNode(post(103)).assertIsDisplayed()
            f.holdSearch = false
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
            f.holdSearch = true
            compose.runOnIdle { f.switchAccount("Reader", "account-a") }
            compose.setContent { f.Show(AppRoute.Search("fixture")) }
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            assertTrue(f.requests.any { it.contains(":first:search:fixture") })
            f.holdSearch = false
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
            await(post(103))
            val before = f.records()
            compose.runOnIdle { f.switchAccount("Other", "account-b") }
            await(post(702))
            compose.onNode(hasSetTextAction()).assertTextContains("fixture_tag")
            back()
            compose.onNodeWithText("#103").assertDoesNotExist()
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
            compose.waitUntil(10_000) { f.records().second.isNotEmpty() }
            val before = f.records().second
            compose.onNodeWithContentDescription(text(R.string.favorite)).performClick()
            await(hasText(text(R.string.username)))
            compose.onNodeWithText(text(R.string.username)).performTextInput("Reader")
            compose.onNodeWithText(text(R.string.api_key)).performTextInput("fixture-key")
            f.denyDetail = denied
            compose.onNode(hasText(text(R.string.sign_in)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10_000) { f.requests.any { it.contains(":settings:") } }
            await(hasText("#103") or hasTestTag("subscriptions_filter_all"))
            compose.waitForIdle()
            val detail = present(hasText("#103"))
            observe(f, "denied=$denied detail=$detail selectedAlpha=${present(hasTestTag("subscriptions_filter_alpha") and isSelected())}")
            if (denied) assertFalse(detail)
            assertTrue(f.requests.none { it.contains(":set_favorite:") })
            assertEquals(before, f.records().second)
        }
    }

    @Test fun siteSwitchReleasesOldHostAndKeepsIdenticalIdsSeparate() {
        SubscriptionSessionFixture().use { f ->
            selectAlpha(f)
            open()
            val previous = f.session
            assertNotNull(previous.postCache.get(103))
            f.holdSearch = true
            followTag()
            compose.waitUntil(10_000) { f.searchStarted.isCompleted }
            f.holdSearch = false
            compose.runOnIdle { f.switchSite(Site.BLEP) }
            await(post(801))
            releaseLate(f)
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
