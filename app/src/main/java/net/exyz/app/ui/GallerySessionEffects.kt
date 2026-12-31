package net.exyz.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import kotlinx.coroutines.flow.merge
import net.exyz.app.R
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.SiteSession
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.ui.gallery.BookmarkPickerState
import net.exyz.app.ui.gallery.BookmarkPostsState
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.Destination
import net.exyz.app.ui.navigation.ProfileTab

private class AccountTransition(var epoch: Long, var generation: Long) : ViewModel()

@Composable
internal fun AccountChanges(
    siteSession: SiteSession,
    sessionEpoch: Long,
    navigator: AppNavigator,
    bookmarkPicker: BookmarkPickerState,
    bookmarkPostsState: BookmarkPostsState,
    onLoginReturn: (String?) -> Unit,
) {
    val accountTransition: AccountTransition = viewModel { AccountTransition(sessionEpoch, siteSession.accountGeneration) }
    LaunchedEffect(siteSession, sessionEpoch) {
        if (accountTransition.epoch == sessionEpoch || sessionEpoch != siteSession.epoch.get()) return@LaunchedEffect
        val switched = accountTransition.generation != siteSession.accountGeneration
        accountTransition.epoch = sessionEpoch
        accountTransition.generation = siteSession.accountGeneration
        bookmarkPicker.dismiss()
        bookmarkPostsState.selection = null
        val target = navigator.onAccountChanged(
            signedIn = siteSession.credentials.get().isSignedIn,
            switched = switched,
            fromLogin = siteSession.activatedByLogin,
        )
        onLoginReturn(target?.entryId)
    }
}

@Composable
internal fun GalleryNotices(
    navigator: AppNavigator,
    libraryVm: LibraryViewModel,
    subscriptionsVm: SubscriptionsViewModel,
    snacks: SnackbarHostState,
) {
    val siteSession = libraryVm.siteSession
    val resources = LocalResources.current
    val account by siteSession.account.collectAsStateWithLifecycle()
    val currentRoute = navigator.current
    val remote = navigator.activeDestination() == Destination.Favorites
    val showAccount = currentRoute == AppRoute.Login ||
        currentRoute == AppRoute.Account ||
        currentRoute is AppRoute.Settings ||
        currentRoute is AppRoute.GalleryDisplaySettings ||
        (remote && !account.signedIn)
    LaunchedEffect(subscriptionsVm, libraryVm) {
        merge(subscriptionsVm.readFailures, libraryVm.historyWriteFailures).collect {
            snacks.showSnackbar(resources.getString(R.string.generic_error))
        }
    }
    LaunchedEffect(account.error, showAccount, remote, currentRoute) {
        if (!showAccount && (!remote || currentRoute is AppRoute.PostDetail)) {
            account.error?.let {
                snacks.showSnackbar(resources.getString(it))
                siteSession.account.value = siteSession.account.value.copy(error = null)
            }
        }
    }
}

@Composable
internal fun ActivateFeeds(
    navigator: AppNavigator,
    browseVm: FeedViewModel,
    popularVm: PopularViewModel,
    favoritesVm: FavoritesViewModel,
    subscriptionsVm: SubscriptionsViewModel,
) {
    val readingDestination = navigator.activeReadingDestination()
    val activeDestination = navigator.activeDestination()
    LaunchedEffect(readingDestination) {
        browseVm.setActive(readingDestination == Destination.Browse)
        popularVm.setActive(readingDestination == Destination.Popular)
        favoritesVm.setActive(readingDestination == Destination.Favorites)
        subscriptionsVm.setActive(readingDestination == Destination.Subscriptions)
    }

    LaunchedEffect(activeDestination) {
        if (activeDestination == Destination.Subscriptions) subscriptionsVm.ensureLoaded()
    }
}

@Composable
internal fun rememberProfileLists(
    session: SiteSession,
    stack: NavBackStack<AppRoute>,
): MutableMap<Pair<String, ProfileTab>, ProfileUploadsViewModel> {
    val profileUploads = remember(session, session.accountGeneration) { mutableStateMapOf<Pair<String, ProfileTab>, ProfileUploadsViewModel>() }
    LaunchedEffect(stack.toList(), profileUploads) {
        val activeProfiles = stack.filterIsInstance<AppRoute.UserProfile>().mapTo(hashSetOf()) { it.entryId }
        profileUploads.keys.retainAll { it.first in activeProfiles }
    }
    return profileUploads
}
