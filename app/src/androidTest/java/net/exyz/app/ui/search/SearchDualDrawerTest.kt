package net.exyz.app.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import net.exyz.app.ui.navigation.EndDrawerState
import net.exyz.app.ui.navigation.EndModalDrawer
import net.exyz.app.ui.navigation.rememberEndDrawerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SearchDualDrawerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun swipingRightOpensStartDrawerAndSwipingLeftOpensEndDrawer() {
        lateinit var startDrawer: androidx.compose.material3.DrawerState
        lateinit var endDrawer: EndDrawerState

        compose.setContent {
            MaterialTheme {
                startDrawer = rememberDrawerState(DrawerValue.Closed)
                endDrawer = rememberEndDrawerState()
                var endOpen by remember { mutableStateOf(false) }
                LaunchedEffect(endDrawer.isOpen) { endOpen = endDrawer.isOpen }

                ModalNavigationDrawer(
                    drawerState = startDrawer,
                    gesturesEnabled = !endOpen,
                    drawerContent = {
                        ModalDrawerSheet(drawerState = startDrawer) {
                            Text("Start Navigation")
                        }
                    },
                ) {
                    EndModalDrawer(
                        drawerState = endDrawer,
                        gesturesEnabled = startDrawer.isClosed && startDrawer.targetValue == DrawerValue.Closed,
                        closeContentDescription = "Close saved searches",
                        drawerContent = {
                            Text("Saved Searches")
                        },
                    ) {
                        Box(Modifier.fillMaxSize().testTag("search_surface")) {
                            Text("Search Content")
                        }
                    }
                }
            }
        }

        // Swipe left-to-right opens outer start navigation drawer, not end drawer.
        compose.onNodeWithTag("search_surface").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertTrue("Expected outer start drawer to open on swipe right", startDrawer.isOpen)
        assertFalse("Expected inner end drawer to stay closed on swipe right", endDrawer.isOpen)

        // Swipe right-to-left closes outer start drawer cleanly.
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue("Expected outer start drawer to close", startDrawer.isClosed)
        assertFalse("Expected inner end drawer to remain closed", endDrawer.isOpen)

        // Swipe right-to-left opens inner end drawer without opening outer start drawer.
        compose.onNodeWithTag("search_surface").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue("Expected inner end drawer to open on swipe left", endDrawer.isOpen)
        assertTrue("Expected outer start drawer to stay closed on swipe left", startDrawer.isClosed)
        compose.onNodeWithText("Saved Searches").assertIsDisplayed()

        // Swiping left-to-right while end drawer is open closes end drawer without opening start drawer.
        compose.onNodeWithText("Saved Searches").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertTrue("Expected inner end drawer to close on swipe right", endDrawer.isClosed)
        assertTrue("Expected outer start drawer to stay closed while closing end drawer", startDrawer.isClosed)
    }

    @Test fun tappingScrimClosesEndDrawerAndClicksAndVerticalScrollStillWork() {
        lateinit var startDrawer: androidx.compose.material3.DrawerState
        lateinit var endDrawer: EndDrawerState
        var clicks by mutableIntStateOf(0)

        compose.setContent {
            MaterialTheme {
                startDrawer = rememberDrawerState(DrawerValue.Closed)
                endDrawer = rememberEndDrawerState()
                var endOpen by remember { mutableStateOf(false) }
                LaunchedEffect(endDrawer.isOpen) { endOpen = endDrawer.isOpen }

                ModalNavigationDrawer(
                    drawerState = startDrawer,
                    gesturesEnabled = !endOpen,
                    drawerContent = {
                        ModalDrawerSheet(drawerState = startDrawer) {
                            Text("Start Navigation")
                        }
                    },
                ) {
                    EndModalDrawer(
                        drawerState = endDrawer,
                        gesturesEnabled = startDrawer.isClosed && startDrawer.targetValue == DrawerValue.Closed,
                        closeContentDescription = "Close saved searches",
                        drawerContent = {
                            Text("Saved Searches")
                        },
                    ) {
                        LazyColumn(Modifier.fillMaxSize().testTag("search_list")) {
                            items(30) { index ->
                                Text(
                                    text = "Result $index",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { clicks += 1 }
                                        .padding(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Tapping an item still works.
        compose.onNodeWithText("Result 0").performClick()
        compose.waitForIdle()
        assertEquals(1, clicks)

        // Vertical scroll does not open either drawer.
        compose.onNodeWithTag("search_list").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue(startDrawer.isClosed)
        assertTrue(endDrawer.isClosed)
        compose.onNodeWithTag("search_list").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertTrue(startDrawer.isClosed)
        assertTrue(endDrawer.isClosed)

        // Open end drawer by left swipe, then tap scrim to close.
        compose.onNodeWithTag("search_list").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(endDrawer.isOpen)
        compose.onNodeWithContentDescription("Close saved searches").performTouchInput { click(Offset(10f, centerY)) }
        compose.mainClock.advanceTimeBy(300L)
        compose.waitForIdle()
        assertTrue(endDrawer.isClosed)
        assertTrue(startDrawer.isClosed)
    }
}
