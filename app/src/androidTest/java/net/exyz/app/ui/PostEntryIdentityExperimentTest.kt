package net.exyz.app.ui

import android.os.Bundle
import android.os.Parcel
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * A visit key keeps entry edits across neighbor replacement. Adding the Post ID resets them.
 * Frozen order suits Search and History, while live order follows feed changes. Neither can
 * supply a neighbor after losing its source. These small samples measure saved state only.
 */
class PostEntryIdentityExperimentTest {
    @get:Rule val compose = createComposeRule()
    private class Probe(val serial: Int, private val cleared: MutableSet<Int>) : ViewModel() {
        override fun onCleared() { cleared.add(serial) }
    }

    private fun savedBytes(registry: SaveableStateRegistry?): Int = compose.runOnIdle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeMap(checkNotNull(registry).performSave())
            parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    private fun displayedText(prefix: String) = compose.onNodeWithText(prefix, substring = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
    private fun report(name: String, value: Any) = InstrumentationRegistry.getInstrumentation().sendStatus(
        2, Bundle().apply { putString("postEntryExperiment.$name", value.toString()) },
    )
    private fun runExperiment(unique: Boolean) {
        val restoration = StateRestorationTester(compose)
        var created = 0
        val cleared = mutableSetOf<Int>()
        var registry: SaveableStateRegistry? = null
        restoration.setContent {
            registry = LocalSaveableStateRegistry.current
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                NavBackStack<AppRoute>(AppRoute.PostDetail(11, profileEntryId = "a"))
            }
            val owner = checkNotNull(LocalViewModelStoreOwner.current)
            val saveable = rememberSaveableStateHolderNavEntryDecorator<AppRoute>()
            val stores = rememberViewModelStoreNavEntryDecorator<AppRoute>(owner)
            Column {
                Button(onClick = { stack.add(AppRoute.PostDetail(12, profileEntryId = "b")) }) { Text("Push B") }
                Button(onClick = { stack.add(AppRoute.PostDetail(11, profileEntryId = "c")) }) { Text("Push second A") }
                Button(onClick = {
                    val current = stack.last() as AppRoute.PostDetail
                    stack[stack.lastIndex] = current.copy(postId = 13)
                }) { Text("Replace with C") }
                Button(onClick = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }) { Text("Pop") }
                NavDisplay(
                    backStack = stack,
                    onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
                    entryDecorators = listOf(saveable, stores),
                    transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    predictivePopTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    entryProvider = entryProvider {
                        entry<AppRoute.PostDetail>(clazzContentKey = { if (unique) it.profileEntryId!! else "${it.profileEntryId}:${it.postId}" }) { route ->
                            val probe: Probe = viewModel(factory = viewModelFactory { initializer { Probe(++created, cleared) } })
                            var count by rememberSaveable { mutableIntStateOf(0) }
                            Text("Post ${route.postId} visit ${route.profileEntryId} count $count owner ${probe.serial}")
                            Button(onClick = { count++ }) { Text("Edit") }
                        }
                    },
                )
            }
        }
        val trace = linkedMapOf<String, String>()
        fun observe(stage: String, expected: String): Int {
            val text = displayedText("Post ")
            trace[stage] = text
            assertEquals(stage, expected, text.substringBeforeLast(" owner "))
            return text.substringAfterLast(" owner ").toInt()
        }

        compose.onNodeWithText("Edit").performClick()
        val a = observe("editedA", "Post 11 visit a count 1")
        compose.onNodeWithText("Push B").performClick()
        repeat(2) { compose.onNodeWithText("Edit").performClick() }
        val b = observe("editedB", "Post 12 visit b count 2")
        compose.onNodeWithText("Push second A").performClick()
        val second = observe("second", "Post 11 visit c count 0")
        assertEquals(3, setOf(a, b, second).size)
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Replace with C").performClick()
        val replaced = observe("replaced", "Post 13 visit c count ${if (unique) 1 else 0}")
        assertEquals(unique, second == replaced)
        assertFalse(replaced == a || replaced == b)
        compose.runOnIdle { assertEquals(if (unique) emptySet() else setOf(second), cleared) }

        // A non-default edit on C proves restoration even when replacement reset the count.
        repeat(3) { compose.onNodeWithText("Edit").performClick() }
        val expectedC = "Post 13 visit c count ${if (unique) 4 else 3}"
        assertEquals(replaced, observe("editedC", expectedC))
        val bytes = savedBytes(registry)
        restoration.emulateSavedInstanceStateRestore()
        val restored = observe("restored", expectedC)
        // Rebuilding the host can release covered owners. Measure each pop from this point.
        val beforePops = compose.runOnIdle { cleared.toSet() }
        assertFalse(restored in beforePops)
        compose.onNodeWithText("Pop").performClick()
        val middle = observe("middle", "Post 12 visit b count 2")
        compose.runOnIdle {
            assertEquals(beforePops + restored, cleared)
            assertFalse(middle in cleared)
        }
        compose.onNodeWithText("Pop").performClick()
        val first = observe("first", "Post 11 visit a count 1")
        compose.runOnIdle {
            report(if (unique) "visitKey" else "postAndVisitKey",
                "$trace savedBytes=$bytes created=$created cleared=${cleared.size} beforePops=$beforePops released=$cleared")
            assertEquals(beforePops + restored + middle, cleared)
            assertFalse(first in cleared)
            assertEquals(created - 1, cleared.size)
        }
    }
    @Test fun postAndVisitContentKey() = runExperiment(false)
    @Test fun uniqueVisitContentKey() = runExperiment(true)

    private fun sequenceExperiment(frozen: Boolean) {
        val restoration = StateRestorationTester(compose)
        var registry: SaveableStateRegistry? = null
        // The same external list is available to both strategies without saving it in the host.
        var source by mutableStateOf("11,12,13")
        restoration.setContent {
            registry = LocalSaveableStateRegistry.current
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                NavBackStack<AppRoute>(AppRoute.PostDetail(11, profileEntryId = "visit"))
            }
            val owner = checkNotNull(LocalViewModelStoreOwner.current)
            val saveable = rememberSaveableStateHolderNavEntryDecorator<AppRoute>()
            val stores = rememberViewModelStoreNavEntryDecorator<AppRoute>(owner)
            Column {
                Button(onClick = { source = "11,13,12" }) { Text("Refresh source") }
                Button(onClick = { source = "" }) { Text("Lose source") }
                NavDisplay(backStack = stack, onBack = {}, entryDecorators = listOf(saveable, stores),
                    entryProvider = entryProvider {
                        entry<AppRoute.PostDetail>(clazzContentKey = { it.profileEntryId!! }) { route ->
                            val order = if (frozen) rememberSaveable { source } else source
                            val ids = order.split(',').mapNotNull(String::toLongOrNull)
                            val index = ids.indexOf(route.postId)
                            val next = if (source.isEmpty() || index < 0) null else ids.getOrNull(index + 1)
                            Text("Post ${route.postId} Next ${next ?: "none"}")
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("Post 11 Next 12").assertExists()
        compose.onNodeWithText("Refresh source").performClick()
        val expected = if (frozen) "Post 11 Next 12" else "Post 11 Next 13"
        val afterRefresh = displayedText("Next ")
        assertEquals(expected, afterRefresh)
        val bytes = savedBytes(registry)
        restoration.emulateSavedInstanceStateRestore()
        val afterRestore = displayedText("Next ")
        assertEquals(expected, afterRestore)
        compose.onNodeWithText("Lose source").performClick()
        compose.onNodeWithText("Post 11 Next none").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        val missing = displayedText("Next ")
        assertEquals("Post 11 Next none", missing)
        report(if (frozen) "frozenSequence" else "liveSequence",
            "refresh=$afterRefresh restored=$afterRestore missing=$missing savedBytes=$bytes")
    }
    @Test fun liveSequence() = sequenceExperiment(false)
    @Test fun frozenSequence() = sequenceExperiment(true)
}
