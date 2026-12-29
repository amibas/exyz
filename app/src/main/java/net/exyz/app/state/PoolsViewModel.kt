package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolBrowserUiState
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSortOrder
import net.exyz.app.model.PoolSummary

/**
 * Pure Navigation 3 entry-scoped [ViewModel] backing the **Pools** browser destination.
 * Wraps [PoolBrowserController] and autonomously refreshes on [SiteSession.sessionEpoch],
 * effective safe mode, and `Blacklist` changes.
 */
internal class PoolsViewModel(
    val siteSession: SiteSession,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope

    internal val controller = PoolBrowserController(
        scope = vmScope,
        loadPools = { query, page, limit ->
            val requestSession = siteSession.epoch.get()
            val auth = siteSession.credentials.get()
            val pools = gateway.pools(query, page, limit, auth) {
                requestSession == siteSession.epoch.get()
            }
            siteSession.cacheIfCurrent(requestSession) { siteSession.poolCache.putAll(pools) }
            pools
        },
        loadPosts = { tags ->
            val requestSession = siteSession.epoch.get()
            val auth = siteSession.credentials.get()
            gateway.search(tags, page = 1, limit = 40, credentials = auth) {
                requestSession == siteSession.epoch.get()
            }
        },
    )

    val state: StateFlow<PoolBrowserUiState> = controller.state

    init {
        vmScope.launch {
            siteSession.sessionEpoch
                .drop(1)
                .collect {
                    controller.resetForSite()
                    if (siteSession.isFilterPolicyReady()) {
                        controller.refresh(keepContent = false)
                        resolveCovers()
                    }
                }
        }
        vmScope.launch {
            combine(
                siteSession.effectiveSafe,
                siteSession.preferences.state.map { it.filterReady to it.value.blocked }.distinctUntilChanged(),
            ) { safe, (ready, blocked) -> Triple(safe, ready, blocked) }
                .distinctUntilChanged()
                .drop(1)
                .collect { (_, ready, _) ->
                    if (ready) {
                        controller.refresh(keepContent = false)
                        resolveCovers()
                    }
                }
        }
    }

    fun load() {
        controller.load()
        resolveCovers()
    }

    fun refresh(keepContent: Boolean = state.value.pools.isNotEmpty()) {
        controller.refresh(keepContent = keepContent)
        resolveCovers()
    }

    fun loadMore() = controller.loadMore()

    fun retry() = controller.retry()

    fun updateQuery(query: PoolBrowserQuery) {
        controller.updateQuery(query)
        resolveCovers()
    }

    fun setSearchText(text: String) = controller.setSearchText(text)

    fun submitSearch() {
        controller.submitSearch()
        resolveCovers()
    }

    fun clearSearch() {
        controller.clearSearch()
        resolveCovers()
    }

    fun setSearchTarget(target: PoolSearchTarget) {
        controller.setSearchTarget(target)
        resolveCovers()
    }

    fun setCategory(category: PoolCategoryFilter) {
        controller.setCategory(category)
        resolveCovers()
    }

    fun setSortOrder(order: PoolSortOrder) {
        controller.setSortOrder(order)
        resolveCovers()
    }

    fun seedPoolCache(pool: PoolSummary) {
        siteSession.poolCache.put(pool)
    }

    private fun resolveCovers() {
        val prefs = siteSession.preferences.state.value
        controller.setCoverFilter(
            safe = siteSession.isEffectiveSafe(),
            rules = Blacklist(prefs.value.blocked),
        )
    }
}
