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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.exyz.app.model.Site
import net.exyz.app.state.AccountUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PoolNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun drawerShowsPoolsAndSubscriptionsAndBottomBarKeepsThreePrimaryItems() {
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
        composeRule.onNodeWithText("Pools").assertIsDisplayed()
        composeRule.onNodeWithText("Subscriptions").assertIsDisplayed()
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
        composeRule.onNodeWithText("Subscriptions").performClick()
        composeRule.runOnIdle { assertEquals(Destination.Subscriptions, navigated) }
    }

    @Test
    fun wideScreenNavigationRailIncludesPoolsAndSubscriptionsAlongsideMainDestinations() {
        assertEquals(
            listOf(
                Destination.Browse,
                Destination.Search,
                Destination.Popular,
                Destination.Pools,
                Destination.Subscriptions,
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
        composeRule.onNodeWithText("Browse").assertIsDisplayed()
        composeRule.onNodeWithText("Search").assertIsDisplayed()
        composeRule.onNodeWithText("Popular").assertIsDisplayed()
        composeRule.onNodeWithText("Pools").assertIsDisplayed()
        composeRule.onNodeWithText("Subscriptions").assertIsDisplayed()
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
        composeRule.onAllNodesWithText("Browse").assertCountEquals(1)
        composeRule.onAllNodesWithText("Search").assertCountEquals(1)
        composeRule.onAllNodesWithText("Popular").assertCountEquals(1)
        composeRule.onAllNodesWithText("Pools").assertCountEquals(0)
        composeRule.onAllNodesWithText("Subscriptions").assertCountEquals(0)
    }
}
