package net.exyz.app.state

import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post

enum class SortMode { NEWEST, HOT, TOP_SCORE, FAVORITES }

enum class RankingPeriod(val days: Int?) { DAY(1), WEEK(7), MONTH(30), ALL_TIME(null) }

data class GalleryUiState(
    val query: String = "",
    val filters: Map<String, String> = emptyMap(),
    val sort: SortMode = SortMode.NEWEST,
    val rankingPeriod: RankingPeriod = RankingPeriod.DAY,
    val posts: List<Post> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 0,
    val endReached: Boolean = false,
    val error: Int? = null,
) {
    val hasSearch: Boolean get() = query.isNotEmpty() || filters.isNotEmpty()
}

data class AccountUiState(
    val username: String = "",
    val avatarUrl: String? = null,
    val signedIn: Boolean = false,
    val busy: Boolean = false,
    val error: Int? = null,
    val favorites: List<Post> = emptyList(),
    val favoritesLoading: Boolean = false,
    val favoritesLoadingMore: Boolean = false,
    val favoritesPage: Int = 0,
    val favoritesEndReached: Boolean = false,
    val pendingFavoriteIds: Set<Long> = emptySet(),
)

internal fun changedGalleryDisplayPages(
    previous: GalleryDisplayState,
    next: GalleryDisplayState,
): Set<GalleryPage> = GalleryPage.entries.filterTo(mutableSetOf()) { page ->
    val before = previous.forPage(page)
    val after = next.forPage(page)
    before.pageSize != after.pageSize || before.paginated != after.paginated
}
