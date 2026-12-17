package net.exyz.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.ui.theme.LocalCornerScale
import net.exyz.app.ui.theme.appCornerShape

internal enum class Destination(
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
) {
    Browse(R.string.browse, Icons.Filled.Home, Icons.Outlined.Home),
    Search(R.string.search_page, Icons.Filled.Search, Icons.Filled.Search),
    Popular(R.string.popular, Icons.Filled.DateRange, Icons.Outlined.DateRange),
    Bookmarks(R.string.bookmarks, Icons.Filled.Star, Icons.Outlined.Star),
    Favorites(R.string.favorites, Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
    Downloads(R.string.downloads, Icons.Filled.KeyboardArrowDown, Icons.Outlined.KeyboardArrowDown),
    Account(R.string.settings, Icons.Filled.Settings, Icons.Outlined.Settings),
    Login(R.string.sign_in, Icons.Filled.Person, Icons.Filled.Person),
}

internal val mainDestinations = listOf(Destination.Browse, Destination.Search, Destination.Popular)

@Composable
internal fun AppNavigationBar(
    selected: Destination,
    navigate: (Destination) -> Unit,
    blurEnabled: Boolean = false,
    backdrop: BackdropState? = null,
) {
    val blurActive = blurEnabled && backdropBlurSupported && backdrop != null
    val cornerScale = LocalCornerScale.current
    val shape = appCornerShape(cornerScale, 18.dp)
    Box(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.glassBackdrop(backdrop, blurActive, cornerRadius = 18.dp * cornerScale).widthIn(max = 280.dp).fillMaxWidth()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = if (blurActive) {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                tonalElevation = 0.dp,
                shadowElevation = 8.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            ) {
                Row(
                    Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    mainDestinations.forEach { item ->
                        val isSelected = item == selected
                        Box(
                            Modifier.weight(1f).fillMaxHeight().clip(shape)
                                .clickable(role = Role.Tab) { navigate(item) },
                            contentAlignment = Alignment.Center,
                        ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Box(
                                        Modifier.clip(shape)
                                            .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                            .padding(horizontal = 17.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                    DestinationIcon(
                                        item,
                                        selected,
                                        Modifier.size(22.dp),
                                        if (isSelected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    stringResource(item.label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppNavigationRail(selected: Destination, navigate: (Destination) -> Unit) {
    Surface(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
        shape = appCornerShape(LocalCornerScale.current, 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        NavigationRail(
            containerColor = Color.Transparent,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
            mainDestinations.forEach { item ->
                NavigationRailItem(
                    selected = item == selected,
                    onClick = { navigate(item) },
                    icon = { DestinationIcon(item, selected) },
                    label = { Text(stringResource(item.label), style = MaterialTheme.typography.labelMedium) },
                    colors = NavigationRailItemDefaults.colors(
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    item: Destination,
    selected: Destination,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
) {
    Icon(
        if (item == selected) item.selectedIcon else item.icon,
        contentDescription = null,
        modifier = modifier,
        tint = if (tint == Color.Unspecified) androidx.compose.material3.LocalContentColor.current else tint,
    )
}
