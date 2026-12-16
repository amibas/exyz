package net.exyz.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import net.exyz.app.R

internal enum class Destination(
    @StringRes val label: Int,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
) {
    Browse(R.string.browse, Icons.Filled.Home, Icons.Outlined.Home),
    Search(R.string.search_page, Icons.Filled.Search, Icons.Filled.Search),
    Popular(R.string.popular, Icons.Filled.DateRange, Icons.Outlined.DateRange),
    Bookmarks(R.string.bookmarks, Icons.Filled.Star, Icons.Outlined.Star),
    Favorites(R.string.favorites, Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
    Account(R.string.settings, Icons.Filled.Settings, Icons.Outlined.Settings),
    Login(R.string.sign_in, Icons.Filled.Person, Icons.Filled.Person),
}

internal val mainDestinations = listOf(Destination.Browse, Destination.Search, Destination.Popular)

@Composable
internal fun AppNavigationBar(selected: Destination, navigate: (Destination) -> Unit) {
    NavigationBar {
        mainDestinations.forEach { item ->
            NavigationBarItem(
                selected = item == selected,
                onClick = { navigate(item) },
                icon = { DestinationIcon(item, selected) },
                label = { Text(stringResource(item.label)) },
            )
        }
    }
}

@Composable
internal fun AppNavigationRail(selected: Destination, navigate: (Destination) -> Unit) {
    NavigationRail {
        mainDestinations.forEach { item ->
            NavigationRailItem(
                selected = item == selected,
                onClick = { navigate(item) },
                icon = { DestinationIcon(item, selected) },
                label = { Text(stringResource(item.label)) },
            )
        }
    }
}

@Composable
private fun DestinationIcon(item: Destination, selected: Destination) {
    Icon(if (item == selected) item.selectedIcon else item.icon, contentDescription = null)
}
