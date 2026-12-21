package net.exyz.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.exyz.app.R

private val BottomBarContentHeight = 64.dp
private val BottomBarLabelTopPadding = 4.dp

internal enum class Destination(
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
) {
    Browse(R.string.browse, Icons.Filled.Home, Icons.Outlined.Home),
    Search(R.string.search_page, Icons.Filled.Search, Icons.Filled.Search),
    Popular(R.string.popular, Icons.Filled.DateRange, Icons.Outlined.DateRange),
    Pools(R.string.pools, Icons.AutoMirrored.Filled.List, Icons.AutoMirrored.Outlined.List),
    Subscriptions(R.string.subscriptions, Icons.Filled.Notifications, Icons.Outlined.Notifications),
    Bookmarks(R.string.bookmarks, Icons.Filled.Star, Icons.Outlined.Star),
    History(R.string.history, Icons.Filled.Refresh, Icons.Outlined.Refresh),
    Favorites(R.string.favorites, Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
    Downloads(R.string.downloads, Icons.Filled.KeyboardArrowDown, Icons.Outlined.KeyboardArrowDown),
    Account(R.string.settings, Icons.Filled.Settings, Icons.Outlined.Settings),
    Login(R.string.sign_in, Icons.Filled.Person, Icons.Filled.Person),
}

internal val mainDestinations = listOf(Destination.Browse, Destination.Search, Destination.Popular)
internal val railDestinations = mainDestinations + listOf(Destination.Pools, Destination.Subscriptions, Destination.History)

@Composable
internal fun AppNavigationRail(
    selected: Destination,
    navigate: (Destination) -> Unit,
    openMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationRail(
        modifier = modifier,
        header = {
            IconButton(openMenu) {
                Icon(Icons.Filled.Menu, stringResource(R.string.open_menu))
            }
        },
    ) {
        railDestinations.forEach { item ->
            val isSelected = selected == item
            NavigationRailItem(
                selected = isSelected,
                onClick = { navigate(item) },
                icon = {
                    Icon(
                        imageVector = if (isSelected) item.selectedIcon else item.icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                label = {
                    Text(
                        stringResource(item.label),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
internal fun appBottomBarHeight(showLabels: Boolean): Dp {
    val windowInsets = NavigationBarDefaults.windowInsets
    val bottomPadding = windowInsets.asPaddingValues().calculateBottomPadding().coerceAtLeast(0.dp)
    val labelTopPadding = if (showLabels) BottomBarLabelTopPadding else 0.dp
    return BottomBarContentHeight + labelTopPadding + bottomPadding
}

@Composable
internal fun AppNavigationBar(
    selected: Destination,
    navigate: (Destination) -> Unit,
    blurEnabled: Boolean = false,
    backdrop: BackdropState? = null,
    showLabels: Boolean = true,
) {
    val blurActive = blurEnabled && backdropBlurSupported && backdrop != null
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val windowInsets = NavigationBarDefaults.windowInsets
    val bottomPadding = windowInsets.asPaddingValues().calculateBottomPadding().coerceAtLeast(0.dp)
    val labelTopPadding = if (showLabels) BottomBarLabelTopPadding else 0.dp
    val compactInsets = WindowInsets(
        left = windowInsets.getLeft(density, layoutDirection),
        top = with(density) { labelTopPadding.roundToPx() },
        right = windowInsets.getRight(density, layoutDirection),
        bottom = with(density) { bottomPadding.roundToPx() },
    )
    val barHeight = BottomBarContentHeight + labelTopPadding + bottomPadding
    NavigationBar(
        modifier = (if (blurActive) Modifier.glassBackdrop(backdrop, true, cornerRadius = 0.dp) else Modifier)
            .height(barHeight),
        windowInsets = compactInsets,
        containerColor = if (blurActive) {
            MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        tonalElevation = 0.dp,
    ) {
        mainDestinations.forEach { item ->
            NavigationBarItem(
                selected = item == selected,
                onClick = { navigate(item) },
                icon = {
                    DestinationIcon(
                        item = item,
                        selected = selected,
                        modifier = Modifier.size(24.dp),
                        contentDescription = if (showLabels) null else stringResource(item.label),
                    )
                },
                label = if (showLabels) {
                    {
                        Text(
                            stringResource(item.label),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else null,
                alwaysShowLabel = showLabels,
            )
        }
    }
}

@Composable
private fun DestinationIcon(
    item: Destination,
    selected: Destination,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    contentDescription: String? = null,
) {
    Icon(
        if (item == selected) item.selectedIcon else item.icon,
        contentDescription = contentDescription,
        modifier = modifier,
        tint = if (tint == Color.Unspecified) androidx.compose.material3.LocalContentColor.current else tint,
    )
}
