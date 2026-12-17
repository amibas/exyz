package net.exyz.app.ui.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import net.exyz.app.R
import net.exyz.app.state.AccountUiState
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun LibraryDrawer(
    drawer: DrawerState,
    selected: Destination,
    account: AccountUiState,
    bookmarks: Int,
    downloading: Int,
    about: () -> Unit,
    navigate: (Destination) -> Unit,
) {
    ModalDrawerSheet(drawerState = drawer) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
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
                            account.avatarUrl?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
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
