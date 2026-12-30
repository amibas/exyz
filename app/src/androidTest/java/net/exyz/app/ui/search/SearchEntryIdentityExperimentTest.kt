package net.exyz.app.ui.search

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
import net.exyz.app.ui.AppRouteBackStackSaver
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Same A → B → A trace and cold save for both keys and both saved payloads. */
class SearchEntryIdentityExperimentTest {
    @get:Rule val compose = createComposeRule()
    private class Probe(val serial: Int, private val cleared: MutableSet<Int>) : ViewModel() {
        override fun onCleared() { cleared.add(serial) }
    }

    private fun runExperiment(queryKey: Boolean, saveList: Boolean) {
        val restoration = StateRestorationTester(compose)
        val cleared = mutableSetOf<Int>()
        var created = 0
        var registry: SaveableStateRegistry? = null
        restoration.setContent {
            registry = LocalSaveableStateRegistry.current
            val stack = rememberSaveable(saver = AppRouteBackStackSaver) {
                NavBackStack<AppRoute>(AppRoute.Search("fox", entryId = "a1"))
            }
            val owner = checkNotNull(LocalViewModelStoreOwner.current)
            val saveable = rememberSaveableStateHolderNavEntryDecorator<AppRoute>()
            val stores = rememberViewModelStoreNavEntryDecorator<AppRoute>(owner)
            Column {
                Button(onClick = { stack.add(AppRoute.Search("bear", entryId = "b")) }) { Text("Push B") }
                Button(onClick = { stack.add(AppRoute.Search("fox", entryId = "a2")) }) { Text("Push A2") }
                Button(onClick = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }) { Text("Pop") }
                NavDisplay(
                    backStack = stack,
                    onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
                    entryDecorators = listOf(saveable, stores),
                    transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    predictivePopTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    entryProvider = entryProvider {
                        entry<AppRoute.Search>(clazzContentKey = { if (queryKey) it.query else it.entryId }) { route ->
                            val probe: Probe = viewModel(factory = viewModelFactory { initializer { Probe(++created, cleared) } })
                            var draft by rememberSaveable { mutableIntStateOf(0) }
                            val anchor = rememberSaveable { 153L }
                            val ids = if (saveList) rememberSaveable { LongArray(400) { it.toLong() } } else null
                            Text("Search ${route.query} draft $draft owner ${probe.serial} anchor $anchor size ${ids?.size ?: 1}")
                            Button(onClick = { draft++ }) { Text("Edit") }
                        }
                    },
                )
            }
        }
        fun observe(): String = compose.onNodeWithText("Search ", substring = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        fun serial(value: String) = value.substringAfter(" owner ").substringBefore(' ').toInt()
        val trace = linkedMapOf<String, String>()
        compose.onNodeWithText("Edit").performClick()
        val a1 = observe().also { trace["a1"] = it }
        compose.onNodeWithText("Push B").performClick()
        repeat(2) { compose.onNodeWithText("Edit").performClick() }
        val b = observe().also { trace["b"] = it }
        compose.onNodeWithText("Push A2").performClick()
        val a2 = observe().also { trace["a2"] = it }
        if (!queryKey) {
            assertEquals(3, setOf(serial(a1), serial(b), serial(a2)).size)
            assertEquals(true, a2.contains("draft 0"))
        }
        compose.onNodeWithText("Edit").performClick()
        val edited = observe().also { trace["editedA2"] = it }
        val bytes = compose.runOnIdle {
            val parcel = Parcel.obtain()
            try { parcel.writeMap(checkNotNull(registry).performSave()); parcel.dataSize() }
            finally { parcel.recycle() }
        }
        restoration.emulateSavedInstanceStateRestore()
        val restored = observe().also { trace["restored"] = it }
        val beforePops = compose.runOnIdle { cleared.toSet() }
        compose.onNodeWithText("Pop").performClick()
        val returnedB = observe().also { trace["returnedB"] = it }
        compose.onNodeWithText("Pop").performClick()
        val returnedA1 = observe().also { trace["returnedA1"] = it }
        if (!queryKey) {
            assertEquals(edited.substringBefore(" owner "), restored.substringBefore(" owner "))
            assertEquals("Search bear draft 2", returnedB.substringBefore(" owner "))
            assertEquals("Search fox draft 1", returnedA1.substringBefore(" owner "))
            compose.runOnIdle {
                assertEquals(beforePops + serial(restored) + serial(returnedB), cleared)
                assertFalse(serial(returnedA1) in cleared)
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("searchEntryExperiment.${if (queryKey) "query" else "entry"}.${if (saveList) "list" else "anchor"}",
                "$trace savedBytes=$bytes created=$created released=$cleared")
        })
    }

    @Test fun entryKeyAnchor() { runExperiment(queryKey = false, saveList = false) }
    @Test fun entryKeyList() { runExperiment(queryKey = false, saveList = true) }
    @Test fun queryKeyAnchor() { runExperiment(queryKey = true, saveList = false) }
    @Test fun queryKeyList() { runExperiment(queryKey = true, saveList = true) }
}
