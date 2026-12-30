package net.exyz.app.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import net.exyz.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SubscriptionReadBadgeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Real v1 exports, including the old reader's re-export of new-v1 (9bf15449).
    @Test fun restoredBackupBadgesSurviveRoomReopenAndPolicyRelaxation() {
        val host = mutableStateOf<SubscriptionSessionFixture?>(null)
        compose.setContent { host.value?.Show() }
        fun badge(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
        for ((file, expected) in mapOf("old-v1" to 3, "new-v1" to 1, "old-reexport-v1" to 3)) {
            val database = "subscription-backup-$file-${System.nanoTime()}.db"
            try {
                SubscriptionSessionFixture(database).use { it.restoreBackup("v53-legacy/$file.json") }
                SubscriptionSessionFixture(database, primaryArtist = "artist").use { reopened ->
                    val record = reopened.records().first.single()
                    assertEquals(file, 100L, record.lastSeenPostId)
                    assertEquals(file, if (expected == 1) setOf(101L, 103L) else emptySet<Long>(), record.readPostIds)
                    compose.runOnIdle { host.value = reopened }
                    val post101 = compose.activity.getString(R.string.post, 101)
                    compose.waitUntil(10_000) { compose.onNodeWithContentDescription(post101).isDisplayed() }
                    compose.runOnIdle { reopened.revealHidden() }
                    compose.waitUntil(10_000) { badge("post_new_badge_102").isDisplayed() }
                    val count = compose.activity.resources.getQuantityString(R.plurals.subscriptions_unread_count, expected, expected)
                    badge("subscriptions_unread_all").assertIsDisplayed().assertContentDescriptionEquals(count)
                    badge("subscriptions_unread_artist").assertIsDisplayed().assertContentDescriptionEquals(count)
                    badge("post_new_badge_99").assertDoesNotExist()
                    for (id in listOf(101, 103)) {
                        if (expected == 1) badge("post_new_badge_$id").assertDoesNotExist()
                        else badge("post_new_badge_$id").assertIsDisplayed()
                    }
                    compose.runOnIdle { host.value = null }
                    compose.waitForIdle()
                }
            } finally {
                compose.activity.deleteDatabase(database)
            }
        }
    }

    @Test fun hiddenGapSurvivesOpenMarkAllAndRoomReopen() {
        val database = "subscription-gap-${System.nanoTime()}.db"
        val host = mutableStateOf<SubscriptionSessionFixture?>(null)
        compose.setContent { host.value?.Show() }
        fun badge(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
        fun post(id: Int) = compose.onNodeWithContentDescription(compose.activity.getString(R.string.post, id))
        fun count(tag: String, n: Int) {
            val description = compose.activity.resources.getQuantityString(R.plurals.subscriptions_unread_count, n, n)
            badge("subscriptions_unread_$tag").assertIsDisplayed().assertContentDescriptionEquals(description)
        }
        try {
            SubscriptionSessionFixture(database).use { first ->
                compose.runOnIdle { host.value = first }
                compose.waitUntil(10_000) { badge("post_new_badge_103").isDisplayed() }
                count("all", 2)
                count("alpha", 2)
                count("beta", 1)
                post(102).assertDoesNotExist()
                post(103).performSemanticsAction(SemanticsActions.OnClick)
                val detail = compose.activity.getString(R.string.hint_post)
                compose.waitUntil(10_000) { compose.onNodeWithText(detail).isDisplayed() }
                val dispatcher = compose.activity.onBackPressedDispatcher
                compose.runOnIdle { dispatcher.onBackPressed() }
                compose.waitUntil(10_000) { badge("post_new_badge_101").isDisplayed() && !badge("post_new_badge_103").isDisplayed() }
                count("all", 1)
                badge("subscriptions_unread_beta").assertDoesNotExist()
                val mark = compose.activity.getString(R.string.subscriptions_mark_all_read)
                compose.onNodeWithContentDescription(mark).performClick()
                compose.waitUntil(10_000) { !badge("subscriptions_unread_all").isDisplayed() }
                compose.runOnIdle { host.value = null }
                compose.waitForIdle()
            }
            SubscriptionSessionFixture(database).use { restarted ->
                compose.runOnIdle { host.value = restarted }
                compose.waitUntil(10_000) { post(101).isDisplayed() }
                post(102).assertDoesNotExist()
                badge("subscriptions_unread_all").assertDoesNotExist()
                compose.runOnIdle { restarted.revealHidden() }
                compose.waitUntil(10_000) { badge("post_new_badge_102").isDisplayed() }
                count("all", 1)
                count("alpha", 1)
                badge("subscriptions_unread_beta").assertDoesNotExist()
                for (id in listOf(99, 101, 103)) {
                    post(id).assertIsDisplayed()
                    badge("post_new_badge_$id").assertDoesNotExist()
                }
                val records = restarted.records().first.associateBy { it.artistTag }
                assertEquals(100L, records.getValue("alpha").lastSeenPostId)
                assertEquals(setOf(101L, 103L), records.getValue("alpha").readPostIds)
                assertEquals(setOf(103L), records.getValue("beta").readPostIds)
                compose.runOnIdle { host.value = null }
                compose.waitForIdle()
            }
        } finally {
            compose.activity.deleteDatabase(database)
        }
    }
}
