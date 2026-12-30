package net.exyz.app.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BookmarkFolderJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        return compose.onNode(matcher)
    }

    private fun card(id: Long) = hasText("#$id") and hasClickAction() and isEnabled()

    private fun detail(id: Long) {
        await(hasText(label(R.string.hint_post))).assertIsDisplayed()
        await(hasText("#$id") and !hasClickAction()).assertIsDisplayed()
    }

    private fun open(id: Long) {
        await(card(id)).performSemanticsAction(SemanticsActions.OnClick)
        detail(id)
    }

    private fun back() {
        await(hasContentDescription(label(R.string.back))).performClick()
    }

    private fun scrollTo(text: String) {
        val vertical = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        await(vertical).performScrollToNode(hasText(text))
        await(hasText(text)).performScrollTo().assertIsDisplayed()
    }

    private fun neighbors(previous: Boolean, next: Boolean) {
        scrollTo(label(R.string.previous_artwork))
        fun checkButton(id: Int, enabled: Boolean) {
            await(hasText(label(id)) and if (enabled) isEnabled() else isNotEnabled()).assertIsDisplayed()
        }
        checkButton(R.string.previous_artwork, previous)
        checkButton(R.string.next_artwork, next)
    }

    private fun next(id: Long) {
        await(hasText(label(R.string.next_artwork)) and isEnabled()).performClick()
        detail(id)
    }

    private fun related(id: Long) {
        val heading = label(R.string.artwork_related)
        scrollTo(heading)
        val row = hasScrollToIndexAction() and hasAnySibling(hasText(heading))
        await(hasContentDescription("#$id") and hasAnyAncestor(row) and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        detail(id)
    }

    @Test fun allAndFolderUseDifferentOrdersAndRelatedLinksKeepTheFolder(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        val folder = g.seedFolder()
        g.start(AppRoute.Bookmarks)
        compose.setContent { g.Show() }
        open(11)
        assertTrue(g.move(12))
        neighbors(previous = false, next = true)
        next(12)
        back()
        await(hasText("Reading")).performClick()
        compose.onNode(card(12)).assertDoesNotExist()
        open(11)
        neighbors(previous = false, next = true)
        compose.runOnIdle { g.filter("tag_13") }
        neighbors(previous = false, next = false)
        compose.runOnIdle { g.filter("") }
        neighbors(previous = false, next = true)
        next(13)
        related(12)
        neighbors(previous = false, next = false)
        back()
        detail(13)
        related(11)
        neighbors(previous = false, next = true)
        next(13)
        assertTrue(g.deleteFolder(folder))
        neighbors(previous = false, next = false)
        back()
        detail(13)
        neighbors(previous = false, next = false)
        back()
        await(hasText(label(R.string.bookmark_all)) and isSelected())
    }

    @Test fun movingAndRemovingBookmarksLeavesFavoritesAndPoolProgressAlone(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.signIn()
        val folder = g.seedFolder()
        val progress = g.progress()
        g.start(AppRoute.Bookmarks)
        compose.setContent { g.Show() }
        await(hasText("Reading")).performClick()
        open(12)
        neighbors(previous = true, next = true)
        assertTrue(g.move(11))
        neighbors(previous = false, next = true)
        await(hasContentDescription(label(R.string.unsave))).performSemanticsAction(SemanticsActions.OnLongClick)
        await(hasText(label(R.string.bookmark_uncategorized)) and hasAnyAncestor(isDialog())).performClick()
        neighbors(previous = false, next = false)
        detail(12)
        back()
        await(hasText("Reading")).assertIsSelected()
        await(card(13)).assertIsDisplayed()
        compose.onNode(card(12)).assertDoesNotExist()
        assertTrue(runBlocking { g.libraries.bookmarks.moveBookmark(11, folder) })
        open(11)
        neighbors(previous = false, next = true)
        next(13)
        neighbors(previous = true, next = false)
        await(hasContentDescription(label(R.string.unsave))).performClick()
        await(hasContentDescription(label(R.string.save))).assertIsDisplayed()
        neighbors(previous = false, next = false)
        detail(13)
        back()
        await(card(11)).assertIsDisplayed()
        compose.onNode(card(13)).assertDoesNotExist()
        val saved = runBlocking { g.libraries.bookmarks.readSnapshot() }
        assertEquals(listOf(11L to folder, 12L to null), saved.bookmarks.map { it.post.id to it.folderId })
        assertFalse(g.requests.any { "\"set_favorite\"" in it })
        assertEquals(progress, g.progress())
    }

    @Test fun recreationPreservesFolderAcrossDetailAndBack(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedFolder()
        assertTrue(g.move(12))
        val app = context.applicationContext as Application
        val activityClass = compose.activity.javaClass
        fun attach(activity: ComponentActivity) = activity.setContent { g.ShowRestorable(AppRoute.Bookmarks) }
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass == activityClass && activity is ComponentActivity) attach(activity)
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(callbacks)
        try {
            val scenario = compose.activityRule.scenario
            scenario.onActivity { attach(it) }
            await(hasText("Reading")).performClick()
            open(11)
            neighbors(previous = false, next = true)
            scenario.recreate()
            detail(11)
            neighbors(previous = false, next = true)
            next(13)
            back()
            await(hasText("Reading")).assertIsSelected()
            await(card(13)).assertIsDisplayed()
            compose.onNode(card(12)).assertDoesNotExist()
            scenario.recreate()
            await(hasText("Reading")).assertIsSelected()
            await(card(11)).assertIsDisplayed()
            compose.onNode(card(12)).assertDoesNotExist()
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    @Test fun restoringFolderDropsSelectionAndUnconfirmedActions(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        g.seedFolder()
        assertTrue(g.move(12))
        val before = runBlocking { g.libraries.bookmarks.readSnapshot() }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { g.ShowRestorable(AppRoute.Bookmarks) }
        await(hasText("Reading")).performClick()
        await(hasText(label(R.string.bookmark_select))).performClick()
        await(hasText(label(R.string.bookmark_select_all))).performClick()
        await(hasText(label(R.string.bookmark_move)) and isEnabled()).performClick()
        await(isDialog())
        restoration.emulateSavedInstanceStateRestore()
        await(hasText("Reading")).assertIsSelected()
        await(hasText(label(R.string.bookmark_select))).assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNode(card(12)).assertDoesNotExist()
        await(hasText(label(R.string.bookmark_delete))).performScrollTo().performClick()
        await(hasTestTag("bookmark_delete_confirm"))
        restoration.emulateSavedInstanceStateRestore()
        await(hasText("Reading")).assertIsSelected()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(before, runBlocking { g.libraries.bookmarks.readSnapshot() })
    }

    @Test fun deletedFolderCannotGiveRestoredDetailNeighborsFromAll(): Unit = PostNavigationFixture().use { g ->
        g.pageMode(false)
        val folder = g.seedFolder()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { g.ShowRestorable(AppRoute.Bookmarks) }
        await(hasText("Reading")).performClick()
        open(12)
        neighbors(previous = true, next = true)
        compose.waitUntil(10_000) { g.history().any { it.postId == 12L } }
        val history = g.history()
        assertTrue(g.deleteFolder(folder))
        neighbors(previous = false, next = false)
        restoration.emulateSavedInstanceStateRestore()
        detail(12)
        neighbors(previous = false, next = false)
        back()
        await(hasText(label(R.string.bookmark_all)) and isSelected())
        listOf(11L, 12L, 13L).forEach { await(card(it)).assertIsDisplayed() }
        val library = runBlocking { g.libraries.bookmarks.readSnapshot() }
        assertTrue(library.folders.isEmpty())
        assertEquals(listOf(11L, 12L, 13L), library.bookmarks.map { it.post.id })
        assertTrue(library.bookmarks.all { it.folderId == null })
        assertEquals(history, g.history())
    }
}
