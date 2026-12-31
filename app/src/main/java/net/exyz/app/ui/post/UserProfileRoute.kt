package net.exyz.app.ui.post

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Post
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.UserProfileViewModel
import net.exyz.app.state.withFavoriteOverrides
import net.exyz.app.ui.gallery.BookmarkPickerState
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.navigation.ProfileTab
import net.exyz.app.ui.savedPostIds

@Composable
internal fun UserProfileRoute(
    route: AppRoute.UserProfile,
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    libraryVm: LibraryViewModel,
    navigator: AppNavigator,
    bookmarkPicker: BookmarkPickerState,
    profileUploads: MutableMap<Pair<String, ProfileTab>, ProfileUploadsViewModel>,
) {
    val siteSession = session.session
    val sessionEpoch = siteSession.sessionEpoch.collectAsStateWithLifecycle().value
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    val safeOnly by siteSession.safeOnly.collectAsStateWithLifecycle()
    val safe = prefState.effectiveSafe(safeOnly)
    val waiting = !prefState.filterReady
    val prefs = prefState.value
    val account by siteSession.account.collectAsStateWithLifecycle()
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val savedIds = libraryVm.savedPostIds()

    val profileVm: UserProfileViewModel = viewModel(
        factory = viewModelFactory { initializer { UserProfileViewModel(siteSession, route.userId) } },
    )
    val profileState by profileVm.state.collectAsStateWithLifecycle()
    val uploadsVm: ProfileUploadsViewModel = viewModel(
        factory = viewModelFactory { initializer { ProfileUploadsViewModel(siteSession, route.userId, settingsStore) } },
    )
    val favoritesVm: ProfileUploadsViewModel = viewModel(
        key = "profile-favorites",
        factory = viewModelFactory { initializer { ProfileUploadsViewModel(siteSession, route.userId, settingsStore, publicFavorites = true) } },
    )
    val uploads by uploadsVm.state.collectAsStateWithLifecycle()
    val favorites by favoritesVm.state.collectAsStateWithLifecycle()
    val favoriteOverrides by siteSession.favoriteOverrides.collectAsStateWithLifecycle()
    fun visible(posts: List<Post>, vm: ProfileUploadsViewModel) = if (waiting) emptyList() else posts.filter {
        vm.permits(it, safe, prefs.rules, prefs.blockAuthors)
    }.withFavoriteOverrides(favoriteOverrides)
    val visibleUploads = visible(uploads.posts, uploadsVm)
    val visibleFavorites = visible(favorites.posts, favoritesVm)
    val uploadGrid = rememberPostGridScrollStates()
    val favoriteGrid = rememberPostGridScrollStates()
    var profileTab by rememberSaveable(route.entryId) { mutableStateOf(route.initialTab) }
    LaunchedEffect(route.entryId, uploadsVm, favoritesVm) {
        profileUploads[route.entryId to ProfileTab.UPLOADS] = uploadsVm
        profileUploads[route.entryId to ProfileTab.FAVORITES] = favoritesVm
    }
    @Composable
    fun grid(tab: ProfileTab) {
        val favoritesTab = tab == ProfileTab.FAVORITES
        ProfileGrid(
            vm = if (favoritesTab) favoritesVm else uploadsVm,
            state = if (favoritesTab) favorites else uploads,
            posts = if (favoritesTab) visibleFavorites else visibleUploads,
            scroll = if (favoritesTab) favoriteGrid else uploadGrid,
            display = appSettings.galleryDisplay, tab = tab, favoriteCount = profileState.profile?.favoriteCount,
            waiting = waiting, saved = savedIds, pendingFavorites = account.pendingFavoriteIds,
            showStats = prefState.fullPreferences?.showStats == true, login = navigator::openLogin,
            open = { selected ->
                synchronized(siteSession) {
                    if (navigator.current != route || sessionEpoch != siteSession.epoch.get()) return@synchronized
                    val model = if (favoritesTab) favoritesVm else uploadsVm
                    val post = model.listedPost(selected.id) ?: return@synchronized
                    siteSession.postCache.put(post)
                    navigator.openPost(post.id, PostDetailSource.PROFILE, tab)
                }
            },
            bookmark = libraryVm::toggleBookmark,
            chooseBookmarkFolder = { post -> bookmarkPicker.open(post, route.userId.takeIf { tab == ProfileTab.UPLOADS }) },
            favorite = { if (account.signedIn) siteSession.toggleFavorite(it) else navigator.openLogin() },
        )
    }
    UserProfileScreen(
        profileState, route.displayName, session.site,
        back = { navigator.pop() }, retry = profileVm::reload, login = navigator::openLogin,
        tab = profileTab, selectTab = { profileTab = it },
        favorites = { grid(ProfileTab.FAVORITES) }, uploads = { grid(ProfileTab.UPLOADS) },
    )
}
