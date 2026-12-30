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
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Disposable comparison: Post-and-visit versus stable visit NavEntry content keys. */
class PostEntryIdentityExperimentTest {
    @get:Rule val compose = createComposeRule()
    private class Probe(val serial: Int, private val cleared: AtomicInteger) : ViewModel() {
        override fun onCleared() { cleared.incrementAndGet() }
    }
    private fun report(name: String, value: Any) = InstrumentationRegistry.getInstrumentation().sendStatus(
        2, Bundle().apply { putString("postEntryExperiment.$name", value.toString()) },
    )
    private fun runExperiment(unique: Boolean) {
        val restoration = StateRestorationTester(compose)
        val created = AtomicInteger()
        val cleared = AtomicInteger()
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
                            val probe: Probe = viewModel(factory = viewModelFactory { initializer { Probe(created.incrementAndGet(), cleared) } })
                            var count by rememberSaveable { mutableIntStateOf(0) }
                            Text("Post ${route.postId} visit ${route.profileEntryId} count $count owner ${probe.serial}")
                            Button(onClick = { count++ }) { Text("Edit") }
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Push B").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Push second A").performClick()
        val second = compose.onAllNodesWithText("Post 11", substring = true).fetchSemanticsNodes().single().config.toString()
        if (unique) compose.onNodeWithText("Post 11 visit c count 0 owner 3").assertExists()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Replace with C").performClick()
        val replaced = compose.onAllNodesWithText("Post 13", substring = true).fetchSemanticsNodes().single().config.toString()
        val bytes = compose.runOnIdle {
            val parcel = Parcel.obtain()
            try { parcel.writeMap(checkNotNull(registry).performSave()); parcel.dataSize() } finally { parcel.recycle() }
        }
        restoration.emulateSavedInstanceStateRestore()
        val restored = compose.onAllNodesWithText("Post 13", substring = true).fetchSemanticsNodes().single().config.toString()
        compose.onNodeWithText("Pop").performClick()
        val middle = compose.onAllNodesWithText("Post 12", substring = true).fetchSemanticsNodes().single().config.toString()
        compose.onNodeWithText("Pop").performClick()
        val first = compose.onAllNodesWithText("Post 11", substring = true).fetchSemanticsNodes().single().config.toString()
        report(if (unique) "visitKey" else "postAndVisitKey", "second=$second replaced=$replaced restored=$restored middle=$middle first=$first savedBytes=$bytes created=${created.get()} cleared=${cleared.get()}")
        if (unique) {
            compose.onNodeWithText("Post 11 visit a count 1 owner 1").assertExists()
            assertEquals(2, cleared.get())
        }
    }
    @Test fun postAndVisitContentKey() = runExperiment(false)
    @Test fun uniqueVisitContentKey() = runExperiment(true)

    private fun sequenceExperiment(frozen: Boolean) {
        val restoration = StateRestorationTester(compose)
        var registry: SaveableStateRegistry? = null
        restoration.setContent {
            registry = LocalSaveableStateRegistry.current
            var source by rememberSaveable { mutableStateOf("11,12,13") }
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
                            val snapshot = rememberSaveable { source }
                            val ids = (if (frozen) snapshot else source).split(',').mapNotNull(String::toLongOrNull)
                            val index = ids.indexOf(route.postId)
                            val next = if (source.isEmpty() || index < 0) null else ids.getOrNull(index + 1)
                            Text("Next ${next ?: "none"}")
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("Next 12").assertExists()
        compose.onNodeWithText("Refresh source").performClick()
        val afterRefresh = compose.onAllNodesWithText("Next ", substring = true).fetchSemanticsNodes().single().config.toString()
        val bytes = compose.runOnIdle {
            val parcel = Parcel.obtain()
            try { parcel.writeMap(checkNotNull(registry).performSave()); parcel.dataSize() } finally { parcel.recycle() }
        }
        restoration.emulateSavedInstanceStateRestore()
        val afterRestore = compose.onAllNodesWithText("Next ", substring = true).fetchSemanticsNodes().single().config.toString()
        compose.onNodeWithText("Lose source").performClick()
        compose.onNodeWithText("Next none").assertExists()
        report(if (frozen) "frozenSequence" else "liveSequence", "refresh=$afterRefresh restored=$afterRestore missing=none savedBytes=$bytes")
    }
    @Test fun liveSequence() = sequenceExperiment(false)
    @Test fun frozenSequence() = sequenceExperiment(true)
}
