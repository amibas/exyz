package net.exyz.app.ui.subscriptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.SubscriptionUnreadState
import net.exyz.app.model.formatUnreadCount
import net.exyz.app.state.SubscriptionsFeedUiState
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.ui.gallery.PostGrid
import net.exyz.app.ui.gallery.PostGridScrollStates
import net.exyz.app.ui.theme.appFullShape

internal class SubscriptionUiState(private val model: SubscriptionsViewModel) {
    var managing by mutableStateOf(false)
        private set

    fun openManagement() { managing = true }
    fun dismissManagement() {
        managing = false
        model.clearArtistSuggestions()
    }
}

@Composable
internal fun rememberSubscriptionUiState(model: SubscriptionsViewModel, epoch: Long): SubscriptionUiState =
    remember(model, epoch) { SubscriptionUiState(model) }

@Composable
internal fun SubscriptionManagement(model: SubscriptionsViewModel, state: SubscriptionUiState) {
    if (!state.managing) return
    val subscriptions by model.subscriptions.collectAsStateWithLifecycle()
    val suggestions by model.artistSuggestions.collectAsStateWithLifecycle()
    val loading by model.artistSuggestionsLoading.collectAsStateWithLifecycle()
    ManageSubscriptionsSheet(
        site = model.siteSession.site,
        subscriptions = subscriptions.map { it.artistTag },
        suggestions = suggestions,
        suggestionsLoading = loading,
        onArtistPrefixChange = model::suggestArtists,
        onSubscribe = model::subscribeArtist,
        onUnsubscribe = model::unsubscribeArtist,
        onDismiss = state::dismissManagement,
    )
}

@Composable
internal fun SubscriptionsScreen(
    subscriptions: List<String>,
    state: SubscriptionsFeedUiState,
    posts: List<Post>,
    rawPosts: List<Post>,
    saved: Set<Long>,
    states: PostGridScrollStates,
    display: GalleryDisplaySettings,
    showStats: Boolean,
    pendingFavorites: Set<Long>,
    onSelectArtist: (String?) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (Post) -> Unit,
    onBookmark: (Post) -> Unit,
    onFavorite: (Post) -> Unit,
    toolbarBottomPadding: Dp = 24.dp,
    reserveBottomBar: Boolean = false,
    bottomBarHeight: Dp = 0.dp,
    onManageSubscriptions: (() -> Unit)? = null,
    unread: SubscriptionUnreadState = SubscriptionUnreadState(),
    chooseBookmarkFolder: ((Post) -> Unit)? = null,
) {
    if (subscriptions.isEmpty()) {
        SubscriptionsEmptyState(
            onManageSubscriptions = onManageSubscriptions,
            bottomPadding = if (reserveBottomBar) bottomBarHeight else 0.dp,
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        ArtistFilterStrip(subscriptions, state.selectedArtist, unread, onSelectArtist)
        PostGrid(
            posts = posts,
            saved = saved,
            states = states,
            display = display,
            loading = state.loading,
            page = state.page,
            ranked = false,
            hasMore = !state.endReached,
            error = state.error,
            refreshError = state.refreshFailed,
            empty = R.string.subscriptions_empty,
            more = { if (state.error != null) onRetry() else onLoadMore() },
            previousPage = null,
            pageChanging = state.loadingMore,
            refresh = onRefresh,
            open = onOpen,
            bookmark = onBookmark,
            chooseBookmarkFolder = chooseBookmarkFolder,
            pendingFavorites = pendingFavorites,
            showStats = showStats,
            filtered = posts.size < rawPosts.size || (posts.isEmpty() && state.hasLoaded && !state.endReached),
            favorite = onFavorite,
            toolbarBottomPadding = toolbarBottomPadding,
            reserveBottomBar = reserveBottomBar,
            bottomBarHeight = bottomBarHeight,
            newPostIds = unread.newPostIds,
        )
    }
}

@Composable
private fun ArtistFilterStrip(
    artists: List<String>,
    selectedArtist: String?,
    unread: SubscriptionUnreadState,
    onSelect: (String?) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().testTag("subscriptions_filters"),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all") {
            val totalUnread = unread.totalNewPosts
            FilterChip(
                selected = selectedArtist == null,
                onClick = { onSelect(null) },
                label = { Text(stringResource(R.string.subscriptions_all_artists)) },
                trailingIcon = if (totalUnread > 0) {
                    { UnreadCountBadge(totalUnread, "subscriptions_unread_all") }
                } else null,
                shape = appFullShape(),
                modifier = Modifier.testTag("subscriptions_filter_all"),
            )
        }
        items(artists, key = { it }) { artist ->
            val count = unread.countsByArtist[artist] ?: 0
            FilterChip(
                selected = selectedArtist == artist,
                onClick = { onSelect(artist) },
                label = { Text(artist.replace('_', ' ')) },
                trailingIcon = if (count > 0) {
                    { UnreadCountBadge(count, "subscriptions_unread_$artist") }
                } else null,
                shape = appFullShape(),
                modifier = Modifier.testTag("subscriptions_filter_$artist"),
            )
        }
    }
}

@Composable
private fun UnreadCountBadge(count: Int, tag: String) {
    val description = pluralStringResource(R.plurals.subscriptions_unread_count, count, count)
    Badge(
        containerColor = MaterialTheme.colorScheme.error,
        contentColor = MaterialTheme.colorScheme.onError,
        modifier = Modifier.testTag(tag).semantics { contentDescription = description },
    ) {
        Text(formatUnreadCount(count))
    }
}

@Composable
private fun SubscriptionsEmptyState(
    onManageSubscriptions: (() -> Unit)?,
    bottomPadding: Dp = 0.dp,
) {
    Column(
        Modifier.fillMaxSize().padding(32.dp).padding(bottom = bottomPadding).testTag("subscriptions_empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.Notifications,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.subscriptions_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.subscriptions_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onManageSubscriptions != null) {
            Spacer(Modifier.height(20.dp))
            Button(onClick = onManageSubscriptions, shape = appFullShape()) {
                Text(stringResource(R.string.subscriptions_add_artist))
            }
        }
    }
}
