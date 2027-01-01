package net.exyz.app.model

import androidx.annotation.StringRes

enum class PoolKind { SERIES, COLLECTION, OTHER }

/** The normalized summary returned by the native Pool browser action. */
data class PoolSummary(
    val id: Long,
    val name: String,
    val description: String,
    val category: String,
    val isActive: Boolean,
    val postCount: Long,
    val postIds: List<Long>,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val creatorName: String? = null,
    val creatorId: Long? = null,
    val summaryOnly: Boolean = false,
) {
    val orderKnown: Boolean get() = postIds.isNotEmpty() || (!summaryOnly && postCount == 0L)
    val displayName: String get() = name.replace('_', ' ')

    val categoryKind: PoolKind get() = when (category.trim().lowercase()) {
        "series" -> PoolKind.SERIES
        "collection" -> PoolKind.COLLECTION
        else -> PoolKind.OTHER
    }
}

enum class PoolCategoryFilter { ALL, SERIES, COLLECTION }
enum class PoolSortOrder { UPDATED_AT, POST_COUNT, CREATED_AT, NAME }
enum class PoolSearchTarget { NAME, DESCRIPTION }

data class PoolBrowserQuery(
    val searchText: String = "",
    val searchTarget: PoolSearchTarget = PoolSearchTarget.NAME,
    val category: PoolCategoryFilter = PoolCategoryFilter.ALL,
    val sortOrder: PoolSortOrder = PoolSortOrder.UPDATED_AT,
)

data class PoolBrowserUiState(
    val query: PoolBrowserQuery = PoolBrowserQuery(),
    val pools: List<PoolSummary> = emptyList(),
    val covers: Map<Long, String> = emptyMap(),
    val coverFilterKey: String? = null,
    val page: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val endReached: Boolean = false,
    @StringRes val error: Int? = null,
    val appendFailed: Boolean = false,
)
