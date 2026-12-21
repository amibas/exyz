package net.exyz.app.ui.navigation

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import net.exyz.app.model.PoolSummary
import net.exyz.app.ui.rememberPoolNavigation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.model.Site
import net.exyz.app.state.AccountUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PoolNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun label(destination: Destination): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(destination.label)

    @Test
    fun drawerShowsPoolsSubscriptionsAndHistory() {
        composeRule.setContent {
            MaterialTheme {
                LibraryDrawer(
                    drawer = rememberDrawerState(DrawerValue.Closed),
                    site = Site.E621,
                    selectSite = {},
                    selected = Destination.Pools,
                    account = AccountUiState(),
                    bookmarks = 0,
                    downloading = 0,
                    about = {},
                    navigate = {},
                )
            }
        }
        composeRule.onNodeWithText(label(Destination.Pools)).assertIsDisplayed()
        composeRule.onNodeWithText(label(Destination.Subscriptions)).assertIsDisplayed()
        composeRule.onNodeWithText(label(Destination.History)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun drawerNavigatesToHistory() {
        var navigated: Destination? = null
        composeRule.setContent {
            MaterialTheme {
                LibraryDrawer(
                    drawer = rememberDrawerState(DrawerValue.Closed),
                    site = Site.E621,
                    selectSite = {},
                    selected = Destination.Pools,
                    account = AccountUiState(),
                    bookmarks = 0,
                    downloading = 0,
                    about = {},
                    navigate = { navigated = it },
                )
            }
        }
        composeRule.onNodeWithText(label(Destination.History)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(Destination.History, navigated) }
    }

    @Test
    fun drawerNavigatesToSubscriptions() {
        var navigated: Destination? = null
        composeRule.setContent {
            MaterialTheme {
                LibraryDrawer(
                    drawer = rememberDrawerState(DrawerValue.Closed),
                    site = Site.E621,
                    selectSite = {},
                    selected = Destination.Pools,
                    account = AccountUiState(),
                    bookmarks = 0,
                    downloading = 0,
                    about = {},
                    navigate = { navigated = it },
                )
            }
        }
        composeRule.onNodeWithText(label(Destination.Subscriptions)).performClick()
        composeRule.runOnIdle { assertEquals(Destination.Subscriptions, navigated) }
    }

    @Test
    fun wideScreenNavigationRailIncludesPoolsSubscriptionsAndHistory() {
        assertEquals(
            listOf(
                Destination.Browse,
                Destination.Search,
                Destination.Popular,
                Destination.Pools,
                Destination.Subscriptions,
                Destination.History,
            ),
            railDestinations,
        )
        composeRule.setContent {
            MaterialTheme {
                AppNavigationRail(
                    selected = Destination.Pools,
                    navigate = {},
                    openMenu = {},
                )
            }
        }
        for (destination in mainDestinations) composeRule.onNodeWithText(label(destination)).assertIsDisplayed()
        composeRule.onNodeWithText(label(Destination.Pools)).assertIsDisplayed()
        composeRule.onNodeWithText(label(Destination.Subscriptions)).assertIsDisplayed()
        composeRule.onNodeWithText(label(Destination.History)).assertIsDisplayed()
    }

    @Test
    fun switchingSiteClearsBothReaderAndDetailForTheSamePoolId() {
        var site by mutableStateOf(Site.E621)
        composeRule.setContent {
            val navigation = rememberPoolNavigation(site, "reader")
            Column {
                Button(onClick = {
                    navigation.detail.value = PoolSummary(48, "comic", "", "series", true, 2, listOf(1, 2))
                    navigation.readerId.value = 48
                    navigation.startPost.value = 2
                    navigation.fromSnapshot.value = true
                }) { Text("Open comic") }
                if (navigation.readerId.value == 48L && navigation.startPost.value == 2L) Text("Reader open")
                if (navigation.detail.value?.id == 48L && navigation.fromSnapshot.value) Text("Detail open")
            }
        }
        composeRule.onNodeWithText("Open comic").performClick()
        composeRule.onNodeWithText("Reader open").assertIsDisplayed()
        composeRule.onNodeWithText("Detail open").assertIsDisplayed()
        composeRule.runOnIdle { site = Site.BLEP }
        composeRule.onNodeWithText("Reader open").assertDoesNotExist()
        composeRule.onNodeWithText("Detail open").assertDoesNotExist()
    }

    @Test
    fun bottomBarContainsExactlyBrowseSearchPopular() {
        assertEquals(
            listOf(Destination.Browse, Destination.Search, Destination.Popular),
            mainDestinations,
        )
        composeRule.setContent {
            MaterialTheme { AppNavigationBar(Destination.Browse, {}) }
        }
        for (destination in mainDestinations) composeRule.onAllNodesWithText(label(destination)).assertCountEquals(1)
        composeRule.onAllNodesWithText(label(Destination.Pools)).assertCountEquals(0)
        composeRule.onAllNodesWithText(label(Destination.Subscriptions)).assertCountEquals(0)
        composeRule.onAllNodesWithText(label(Destination.History)).assertCountEquals(0)
    }
}
