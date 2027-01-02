package net.exyz.app.ui.gallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.model.Post
import net.exyz.app.model.BookmarkFilter
import net.exyz.app.model.filterByBookmarkFolder
import net.exyz.app.ui.navigation.SubscriptionScope
import net.exyz.app.state.FavoritesViewModel
import net.exyz.app.state.FeedViewModel
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PopularViewModel
import net.exyz.app.state.PostBrowsingSequences
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.SubscriptionsViewModel
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource

internal data class PostOpening(
    val post: Post,
    val source: PostDetailSource,
    val sequenceId: String? = null,
    val bookmarkFilter: BookmarkFilter? = null,
    val subscriptionScope: SubscriptionScope? = null,
)

/** A displayed pair may expire between composition and the click. Resolve again before navigating. */
internal class PostTraversal(private val resolve: () -> Pair<Post?, Post?>) {
    val neighbors = resolve()

    fun select(id: Long): Post? {
        val (previous, next) = resolve()
        return when (id) {
            previous?.id -> previous
            next?.id -> next
            else -> null
        }
    }
}

/** Only the originating list can supply a live order. Frozen orders stay in the Site sequence cache. */
internal class PostLists(
    private val browse: FeedViewModel,
    private val popular: PopularViewModel,
    private val favorites: FavoritesViewModel,
    private val subscriptions: SubscriptionsViewModel,
    private val library: LibraryViewModel,
    private val sequences: PostBrowsingSequences,
) {
    fun historyOpening(selected: Post, displayed: List<Post>): PostOpening? {
        if (displayed.none { it.id == selected.id } || library.browsingHistory.value.none { it.postId == selected.id }) return null
        val post = sequences.permitted(selected) ?: return null
        return PostOpening(post, PostDetailSource.HISTORY, sequenceId = sequences.history(displayed))
    }

    fun bookmarkOpening(selected: Post, filter: BookmarkFilter): PostOpening? {
        val members = library.bookmarks.value.filterByBookmarkFolder(library.bookmarkFolderByPostId.value, filter, library.bookmarkFolders.value)
        val listed = members.firstOrNull { it.id == selected.id } ?: return null
        return PostOpening(sequences.permitted(listed) ?: return null, PostDetailSource.BOOKMARKS, bookmarkFilter = filter)
    }

    fun subscriptionOpening(selected: Post): PostOpening? {
        val scope = subscriptions.scopeFor(selected.id) ?: return null
        val post = sequences.permitted(selected) ?: return null
        return PostOpening(post, PostDetailSource.SUBSCRIPTIONS, subscriptionScope = scope)
    }

    @Composable
    fun traversal(
        route: AppRoute.PostDetail,
        profile: ProfileUploadsViewModel?,
        hasOrigin: Boolean,
    ): PostTraversal {
        val session = library.siteSession
        val preferences by session.preferences.state.collectAsStateWithLifecycle()
        val safe by session.safeOnly.collectAsStateWithLifecycle()
        val revoked by session.postCache.revokedIds.collectAsStateWithLifecycle()
        val id = route.postId
        if (!hasOrigin || !preferences.filterReady || id in revoked) return PostTraversal { null to null }
        return when (route.source) {
            PostDetailSource.SEARCH -> remember(route, preferences, safe, revoked) {
                PostTraversal { sequences.neighbors(route, emptyList()) }
            }
            PostDetailSource.HISTORY -> {
                val history by library.browsingHistory.collectAsStateWithLifecycle()
                remember(route, history, preferences, safe, revoked) {
                    PostTraversal { sequences.neighbors(route, library.browsingHistory.value.map { it.post }) }
                }
            }
            PostDetailSource.BOOKMARKS -> {
                val bookmarks by library.bookmarks.collectAsStateWithLifecycle()
                val folders by library.bookmarkFolders.collectAsStateWithLifecycle()
                val assignments by library.bookmarkFolderByPostId.collectAsStateWithLifecycle()
                remember(route, bookmarks, folders, assignments, preferences, safe, revoked) {
                    PostTraversal { library.bookmarkNeighbors(id, route.bookmarkFilter) }
                }
            }
            PostDetailSource.BROWSE -> {
                val feed by browse.state.collectAsStateWithLifecycle()
                remember(id, feed.posts, preferences, safe, revoked) { PostTraversal { browse.neighbors(id) } }
            }
            PostDetailSource.POPULAR -> {
                val board by popular.state.collectAsStateWithLifecycle()
                remember(id, board.posts, preferences, safe, revoked) { PostTraversal { popular.neighbors(id) } }
            }
            PostDetailSource.FAVORITES -> {
                val state by favorites.state.collectAsStateWithLifecycle()
                remember(id, state.posts, preferences, safe, revoked) { PostTraversal { favorites.neighbors(id) } }
            }
            PostDetailSource.SUBSCRIPTIONS -> {
                val feed by subscriptions.state.collectAsStateWithLifecycle()
                val artists by subscriptions.subscribedArtistTags.collectAsStateWithLifecycle()
                remember(route, feed, artists, preferences, safe, revoked) {
                    PostTraversal { subscriptions.neighbors(id, route.subscriptionScope) }
                }
            }
            PostDetailSource.PROFILE -> {
                val posts = profile?.state?.collectAsStateWithLifecycle()?.value?.posts
                remember(id, profile, posts, preferences, safe, revoked) {
                    PostTraversal { profile?.neighbors(id) ?: (null to null) }
                }
            }
            PostDetailSource.DOWNLOADS, PostDetailSource.RELATED -> PostTraversal { null to null }
        }
    }
}
