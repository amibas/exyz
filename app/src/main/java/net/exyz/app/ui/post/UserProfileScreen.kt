package net.exyz.app.ui.post

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.state.ProfileUploadsState
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.ui.account.retryWaitText
import net.exyz.app.ui.components.PageLoading
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.PostGridScrollStates
import androidx.compose.foundation.layout.fillMaxWidth
import net.exyz.app.state.UserProfileState
import net.exyz.app.ui.navigation.ProfileTab
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle

@Composable
internal fun ProfileGrid(
    vm: ProfileUploadsViewModel,
    state: ProfileUploadsState,
    posts: List<Post>,
    scroll: PostGridScrollStates,
    display: GalleryDisplaySettings,
    tab: ProfileTab,
    favoriteCount: Long?,
    waiting: Boolean,
    saved: Set<Long>,
    pendingFavorites: Set<Long>,
    showStats: Boolean,
    login: () -> Unit,
    open: (Post) -> Unit,
    bookmark: (Post) -> Unit,
    chooseBookmarkFolder: (Post) -> Unit,
    favorite: (Post) -> Unit,
) {
    Column {
        val appendError = state.error?.takeIf { error ->
            state.appendFailed && !display.paginated && !state.filtered && posts.isNotEmpty() &&
                !state.retryBlocked &&
                error != R.string.auth_error && error != R.string.denied && error != R.string.limited
        }
        if (state.error != null && appendError == null) {
            ProfileGridError(state.error, state.retryAfterMs, vm::retry, login)
            if (posts.isEmpty()) return@Column
        }
        val loading = state.loading || waiting || (state.page == 0 && !state.visibilityDenied)
        if (posts.isEmpty() && loading) {
            PageLoading(R.string.loading_art, Modifier.fillMaxSize())
            return@Column
        }
        PostGrid(
            posts = posts, saved = saved, states = scroll, display = display,
            loading = loading,
            page = state.page, ranked = false,
            hasMore = !state.endReached && (state.error == null || appendError != null), error = appendError,
            empty = when {
                tab == ProfileTab.UPLOADS -> R.string.user_profile_uploads_empty
                state.visibilityDenied || (state.emptyRaw && favoriteCount != 0L) -> R.string.user_profile_favorites_unavailable
                state.emptyRaw -> R.string.user_profile_favorites_empty
                else -> R.string.user_profile_end_page
            },
            more = if (appendError != null) vm::retry else vm::loadMore,
            previousPage = if (display.paginated) vm::previousPage else null,
            goToPage = if (display.paginated) vm::goToPage else null,
            pageChanging = state.loadingMore, refresh = if (state.retryBlocked) null else vm::refresh,
            open = open, bookmark = bookmark, chooseBookmarkFolder = chooseBookmarkFolder,
            pendingFavorites = pendingFavorites, showStats = showStats,
            filtered = state.filtered || (posts.isEmpty() && state.posts.isNotEmpty()), favorite = favorite,
        )
    }
}

@Composable
private fun ProfileGridError(error: Int, waitMs: Long, retry: () -> Unit, login: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (waitMs > 0) retryWaitText(waitMs) else stringResource(error),
            Modifier.weight(1f).semantics { if (waitMs == 0L) liveRegion = LiveRegionMode.Polite })
        TextButton(onClick = if (error == R.string.auth_error) login else retry, enabled = waitMs == 0L,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(stringResource(if (error == R.string.auth_error) R.string.sign_in else R.string.retry))
        }
    }
}

@Composable
internal fun ProfileLink(
    @StringRes label: Int,
    id: Long?,
    name: String?,
    openProfile: ((Long, String) -> Unit)?,
) {
    val display = name?.takeIf(String::isNotBlank) ?: id?.takeIf { it > 0 }?.let { "#$it" } ?: return
    val text = stringResource(label, display)
    if (id == null || id <= 0 || openProfile == null) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    } else {
        TextButton(onClick = { openProfile(id, display) }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(text)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun UserProfileScreen(
    state: UserProfileState,
    placeholder: String?,
    site: Site,
    back: () -> Unit,
    retry: () -> Unit,
    login: () -> Unit,
    uploads: @Composable () -> Unit = {},
    tab: ProfileTab = ProfileTab.UPLOADS,
    selectTab: (ProfileTab) -> Unit = {},
    favorites: @Composable () -> Unit = {},
) {
    Scaffold(topBar = {
        TopAppBar(
            title = {
                val title = placeholder?.takeIf { state.loading && state.profile == null && it.isNotBlank() } ?: stringResource(R.string.user_profile)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            actions = {
                if (state.loading && state.profile != null) {
                    PageLoading(R.string.user_profile_loading, Modifier.padding(end = 8.dp), refreshing = true)
                }
            },
            navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            },
        )
    }) { padding ->
        val content = Modifier.fillMaxSize().padding(padding)
        val profile = state.profile
        when {
            state.loading && profile == null -> PageLoading(R.string.user_profile_loading, content)
            profile == null -> Column(
                content.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (state.retryAfterMs > 0) retryWaitText(state.retryAfterMs)
                    else stringResource(state.error ?: R.string.user_profile_unavailable),
                    Modifier.semantics { if (!state.retryBlocked) liveRegion = LiveRegionMode.Polite },
                )
                if (state.error == R.string.auth_error) {
                    Button(onClick = login) { Text(stringResource(R.string.sign_in)) }
                }
                Button(onClick = retry, enabled = !state.retryBlocked) { Text(stringResource(R.string.retry)) }
            }
            else -> Column(content) {
                Column(
                    Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CommentAvatar(state.avatarUrl, profile.name, 64.dp)
                    Column {
                        Text(profile.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.user_profile_id, profile.id), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (profile.isBanned) Text(stringResource(R.string.user_profile_banned), color = MaterialTheme.colorScheme.error)
                val locale = LocalResources.current.configuration.locales[0]
                val joined = remember(profile.createdAt, locale) {
                    profile.createdAt?.let {
                        try {
                            LocalDate.parse(it.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                        } catch (_: DateTimeParseException) { null }
                    }
                }
                if (joined != null) Text(stringResource(R.string.user_profile_joined, joined))
                if (profile.uploadCount != null || profile.commentCount != null || profile.favoriteCount != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        profile.uploadCount?.let { Text(stringResource(R.string.user_profile_upload_count, it)) }
                        profile.commentCount?.let { Text(stringResource(R.string.user_profile_comment_count, it)) }
                        profile.favoriteCount?.let { Text(stringResource(R.string.user_profile_favorite_count, it)) }
                    }
                }
                if (profile.about.isNotBlank()) {
                    Text(stringResource(R.string.user_profile_about), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    RichText(profile.about, site)
                }
                if (profile.artInfo.isNotBlank()) {
                    Text(stringResource(R.string.user_profile_art_info), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    RichText(profile.artInfo, site)
                }
                }
                if (site.capabilities.publicFavorites) {
                    PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                        Tab(selected = tab == ProfileTab.UPLOADS, onClick = { selectTab(ProfileTab.UPLOADS) }, text = { Text(stringResource(R.string.user_profile_uploads)) })
                        Tab(selected = tab == ProfileTab.FAVORITES, onClick = { selectTab(ProfileTab.FAVORITES) }, text = { Text(stringResource(R.string.user_profile_public_favorites)) })
                    }
                } else {
                    Text(stringResource(R.string.user_profile_uploads), Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                }
                Box(Modifier.weight(1f)) { if (tab == ProfileTab.FAVORITES && site.capabilities.publicFavorites) favorites() else uploads() }
            }
        }
    }
}
