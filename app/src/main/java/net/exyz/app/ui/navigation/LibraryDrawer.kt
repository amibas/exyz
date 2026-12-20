package net.exyz.app.ui.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.state.AccountUiState
import net.exyz.app.ui.media.rememberMediaRequest
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun LibraryDrawer(
    drawer: DrawerState,
    site: Site,
    selectSite: (Site) -> Unit,
    selected: Destination,
    account: AccountUiState,
    bookmarks: Int,
    downloading: Int,
    about: () -> Unit,
    navigate: (Destination) -> Unit,
    subscriptions: Int = 0,
) {
    ModalDrawerSheet(drawerState = drawer) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
            SitePicker(site, selectSite)
            val action = stringResource(if (account.signedIn) R.string.manage_account else R.string.sign_in)
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = action) {
                    navigate(if (account.signedIn) Destination.Account else Destination.Login)
                }.padding(horizontal = 16.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(Modifier.size(56.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                    Box(contentAlignment = Alignment.Center) {
                        if (account.signedIn) {
                            Text(account.username.take(1).uppercase(), style = MaterialTheme.typography.headlineSmall)
                            account.avatarUrl?.let { AsyncImage(rememberMediaRequest(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        } else Icon(Icons.Default.Person, null, Modifier.size(32.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(if (account.signedIn) account.username else stringResource(R.string.visitor),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (account.signedIn) action else stringResource(R.string.visitor_action),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            for (item in mainDestinations) {
                NavigationDrawerItem(
                    selected = selected == item,
                    onClick = { navigate(item) },
                    label = { Text(stringResource(item.label)) },
                    icon = { Icon(if (selected == item) item.selectedIcon else item.icon, null) },
                    shape = appFullShape(),
                )
            }
            NavigationDrawerItem(
                selected = selected == Destination.Pools,
                onClick = { navigate(Destination.Pools) },
                label = { Text(stringResource(Destination.Pools.label)) },
                icon = { Icon(if (selected == Destination.Pools) Destination.Pools.selectedIcon else Destination.Pools.icon, null) },
                shape = appFullShape(),
            )
            NavigationDrawerItem(
                selected = selected == Destination.Subscriptions,
                onClick = { navigate(Destination.Subscriptions) },
                label = { Text(stringResource(Destination.Subscriptions.label)) },
                icon = {
                    Icon(
                        if (selected == Destination.Subscriptions) Destination.Subscriptions.selectedIcon
                        else Destination.Subscriptions.icon,
                        null,
                    )
                },
                shape = appFullShape(),
                badge = if (subscriptions > 0) ({ Text(subscriptions.toString()) }) else null,
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            for (item in listOf(Destination.Bookmarks, Destination.Favorites, Destination.Downloads, Destination.Account)) {
                NavigationDrawerItem(
                    selected = selected == item,
                    onClick = { navigate(item) },
                    label = { Text(stringResource(item.label)) },
                    icon = { Icon(if (selected == item) item.selectedIcon else item.icon, null) },
                    shape = appFullShape(),
                    badge = when (item) {
                        Destination.Bookmarks -> ({ Text(bookmarks.toString()) })
                        Destination.Downloads -> if (downloading > 0) ({ Text(downloading.toString()) }) else null
                        else -> null
                    },
                )
            }
            NavigationDrawerItem(
                selected = false,
                onClick = about,
                label = { Text(stringResource(R.string.about)) },
                icon = { Icon(Icons.Default.Info, null) },
                shape = appFullShape(),
            )
        }
    }
}

@Composable
private fun SitePicker(site: Site, selectSite: (Site) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val action = stringResource(R.string.switch_site)
    Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = action) { expanded = true }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(site.title, style = MaterialTheme.typography.titleMedium)
                Text(site.host, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.KeyboardArrowDown, null)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.widthIn(min = 220.dp)) {
            for (target in Site.entries) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(target.title)
                            Text(target.host, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = { expanded = false; selectSite(target) },
                    modifier = Modifier.semantics { selected = target == site },
                    trailingIcon = if (target == site) ({ Icon(Icons.Default.Check, null) }) else null,
                )
            }
        }
    }
}
