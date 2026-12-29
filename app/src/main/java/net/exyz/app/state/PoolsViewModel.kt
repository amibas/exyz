package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
 * Pool queries do not include Post rules. Only the cover candidates need re-filtering.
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
        var epoch = siteSession.epoch.get()
        var reload = false
        vmScope.launch {
            combine(siteSession.sessionEpoch, siteSession.safeOnly, siteSession.preferences.state) { version, local, prefs ->
                version to prefs.filterPolicy?.let { it.copy(safe = local || it.safe) }
            }.distinctUntilChanged().collect { (version, policy) ->
                if (version != epoch) {
                    epoch = version
                    reload = state.value.loading || state.value.pools.isNotEmpty() || state.value.error != null
                    controller.resetForSite()
                }
                if (policy != null) {
                    controller.setCoverFilter(policy.safe, Blacklist(policy.blocked), policy.blockAuthors)
                    if (reload) controller.load()
                    reload = false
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
            blockAuthors = prefs.value.blockAuthors,
        )
    }
}
