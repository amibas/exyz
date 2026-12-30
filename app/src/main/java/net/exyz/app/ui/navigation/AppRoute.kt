package net.exyz.app.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import net.exyz.app.model.BookmarkFilter
import net.exyz.app.model.GalleryPage
import net.exyz.app.ui.account.SettingsSection

/** Origin surface of a [AppRoute.PostDetail] entry, used for neighbor traversal and fallback rules. */
@Serializable
internal enum class PostDetailSource {
    BROWSE,
    SEARCH,
    POPULAR,
    SUBSCRIPTIONS,
    BOOKMARKS,
    HISTORY,
    FAVORITES,
    DOWNLOADS,
    PROFILE;

    fun toDestination(): Destination = when (this) {
        BROWSE -> Destination.Browse
        SEARCH -> Destination.Search
        POPULAR -> Destination.Popular
        SUBSCRIPTIONS -> Destination.Subscriptions
        BOOKMARKS -> Destination.Bookmarks
        HISTORY -> Destination.History
        FAVORITES -> Destination.Favorites
        DOWNLOADS -> Destination.Downloads
        PROFILE -> Destination.Browse
    }

    companion object {
        fun from(destination: Destination): PostDetailSource = when (destination) {
            Destination.Browse -> BROWSE
            Destination.Search -> SEARCH
            Destination.Popular -> POPULAR
            Destination.Subscriptions -> SUBSCRIPTIONS
            Destination.Bookmarks -> BOOKMARKS
            Destination.History -> HISTORY
            Destination.Favorites -> FAVORITES
            Destination.Downloads -> DOWNLOADS
            Destination.Pools, Destination.Account, Destination.Login -> BROWSE
        }
    }
}

@Serializable
internal enum class ProfileTab { UPLOADS, FAVORITES }

/**
 * Lightweight, serializable Navigation 3 route keys for the entire app.
 *
 * Route payloads must stay strictly limited to IDs, enums, booleans, and query strings.
 * Domain objects such as Post and PoolSummary are hydrated from session caches or reloaded by ID.
 */
@Serializable
internal sealed interface AppRoute : NavKey {
    @Serializable data object Browse : AppRoute
    @Serializable data class Search(
        val query: String = "",
        val filters: Map<String, String> = emptyMap(),
        val entryId: String = java.util.UUID.randomUUID().toString(),
        val sort: net.exyz.app.state.SortMode = net.exyz.app.state.SortMode.NEWEST,
        val rankingPeriod: net.exyz.app.state.RankingPeriod = net.exyz.app.state.RankingPeriod.DAY,
    ) : AppRoute {
        val isBlank: Boolean get() = query.isBlank() && filters.isEmpty()
    }
    @Serializable data object Popular : AppRoute
    @Serializable data object Pools : AppRoute
    @Serializable data object Subscriptions : AppRoute
    @Serializable data object Bookmarks : AppRoute
    @Serializable data object History : AppRoute
    @Serializable data object Favorites : AppRoute
    @Serializable data object Downloads : AppRoute
    @Serializable data object Account : AppRoute
    @Serializable data object Login : AppRoute

    @Serializable data class PostDetail(
        val postId: Long,
        val source: PostDetailSource = PostDetailSource.BROWSE,
        val profileEntryId: String? = null,
        val profileTab: ProfileTab = ProfileTab.UPLOADS,
        val entryId: String = java.util.UUID.randomUUID().toString(),
        val bookmarkFilter: BookmarkFilter? = null,
        val sequenceId: String? = null,
    ) : AppRoute

    @Serializable data class UserProfile(
        val userId: Long,
        @kotlinx.serialization.Transient val displayName: String? = null,
        val entryId: String = java.util.UUID.randomUUID().toString(),
        val initialTab: ProfileTab = ProfileTab.UPLOADS,
    ) : AppRoute

    @Serializable data class PoolDetail(
        val poolId: Long,
        val fromBookmark: Boolean = false,
    ) : AppRoute

    @Serializable data class PoolReader(
        val poolId: Long,
        val startPostId: Long,
        val offlineOnly: Boolean = false,
    ) : AppRoute

    @Serializable data class Settings(
        val section: SettingsSection,
    ) : AppRoute

    @Serializable data class GalleryDisplaySettings(
        val page: GalleryPage,
    ) : AppRoute

    @Serializable data object About : AppRoute
}

internal val AppRoute.isTopLevel: Boolean
    get() = when (this) {
        AppRoute.Browse,
        is AppRoute.Search,
        AppRoute.Popular,
        AppRoute.Pools,
        AppRoute.Subscriptions,
        AppRoute.Bookmarks,
        AppRoute.History,
        AppRoute.Favorites,
        AppRoute.Downloads,
        AppRoute.Account,
        AppRoute.Login,
        -> true

        is AppRoute.PostDetail,
        is AppRoute.UserProfile,
        is AppRoute.PoolDetail,
        is AppRoute.PoolReader,
        is AppRoute.Settings,
        is AppRoute.GalleryDisplaySettings,
        AppRoute.About,
        -> false
    }

internal fun Destination.toTopLevelRoute(): AppRoute = when (this) {
    Destination.Browse -> AppRoute.Browse
    Destination.Search -> AppRoute.Search()
    Destination.Popular -> AppRoute.Popular
    Destination.Pools -> AppRoute.Pools
    Destination.Subscriptions -> AppRoute.Subscriptions
    Destination.Bookmarks -> AppRoute.Bookmarks
    Destination.History -> AppRoute.History
    Destination.Favorites -> AppRoute.Favorites
    Destination.Downloads -> AppRoute.Downloads
    Destination.Account -> AppRoute.Account
    Destination.Login -> AppRoute.Login
}

internal val AppRoute.topLevelDestination: Destination?
    get() = when (this) {
        AppRoute.Browse -> Destination.Browse
        is AppRoute.Search -> Destination.Search
        AppRoute.Popular -> Destination.Popular
        AppRoute.Pools -> Destination.Pools
        AppRoute.Subscriptions -> Destination.Subscriptions
        AppRoute.Bookmarks -> Destination.Bookmarks
        AppRoute.History -> Destination.History
        AppRoute.Favorites -> Destination.Favorites
        AppRoute.Downloads -> Destination.Downloads
        AppRoute.Account -> Destination.Account
        AppRoute.Login -> Destination.Login
        else -> null
    }
