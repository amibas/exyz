package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolBrowserUiState
import net.exyz.app.model.PoolCategoryFilter
import net.exyz.app.model.PoolSearchTarget
import net.exyz.app.model.PoolSortOrder
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.poolCoverFilterKey

internal class PoolBrowserController(
    private val scope: CoroutineScope,
    private val loadPools: suspend (PoolBrowserQuery, Int, Int) -> List<PoolSummary>,
    private val pageLimit: Int = 20,
    loadPosts: (suspend (String) -> List<Post>)? = null,
    private val coverResolver: PoolCoverResolver? = loadPosts?.let { PoolCoverResolver(loadPosts = it) },
    private val resolveBookmarkCovers: (suspend (List<PoolSummary>, Boolean, Blacklist) -> Map<Long, String?>)? = null,
) {
    private val _state = MutableStateFlow(PoolBrowserUiState())
    val state: StateFlow<PoolBrowserUiState> = _state.asStateFlow()
    private var generation = 0L
    private var job: Job? = null
    private var coverGeneration = 0L
    private var coverJob: Job? = null
    private var coverSafe = false
    private var coverRules = Blacklist("")
    private var appliedQuery = PoolBrowserQuery()
    private var failedRequestWasLoadMore = false

    fun load() {
        if (_state.value.loading || _state.value.pools.isNotEmpty()) return
        refresh(keepContent = false)
    }

    fun refresh(keepContent: Boolean = _state.value.pools.isNotEmpty()) {
        val token = ++generation
        job?.cancel()
        coverJob?.cancel()
        coverGeneration++
        failedRequestWasLoadMore = false
        val current = _state.value
        _state.value = if (keepContent) {
            current.copy(loading = true, loadingMore = false, error = null)
        } else {
            current.copy(
                pools = emptyList(),
                covers = emptyMap(),
                page = 0,
                loading = true,
                loadingMore = false,
                endReached = false,
                error = null,
            )
        }
        job = scope.launch { request(token, 1, more = false) }
    }

    fun loadMore(allowRetry: Boolean = false) {
        val current = _state.value
        if (current.loading || current.loadingMore || current.endReached) return
        if (current.error != null && !allowRetry) return
        val token = generation
        val nextPage = current.page + 1
        _state.value = current.copy(
            loadingMore = true,
            error = if (allowRetry) null else current.error,
        )
        job = scope.launch { request(token, nextPage, more = true) }
    }

    fun retry() {
        val current = _state.value
        if (current.pools.isEmpty() || !failedRequestWasLoadMore) {
            refresh(keepContent = current.pools.isNotEmpty())
        } else {
            loadMore(allowRetry = true)
        }
    }

    fun updateQuery(query: PoolBrowserQuery) {
        if (query == _state.value.query) return
        appliedQuery = query
        _state.value = _state.value.copy(query = query)
        refresh(keepContent = false)
    }

    fun setSearchText(text: String) {
        val current = _state.value
        if (current.query.searchText == text) return
        _state.value = current.copy(query = current.query.copy(searchText = text))
    }

    fun submitSearch() {
        val current = _state.value
        val query = current.query.copy(searchText = current.query.searchText.trim())
        appliedQuery = query
        _state.value = current.copy(query = query)
        refresh(keepContent = false)
    }

    fun clearSearch() {
        val current = _state.value
        val cleared = current.query.copy(searchText = "")
        if (current.query.searchText != cleared.searchText) {
            _state.value = current.copy(query = cleared)
        }
        if (appliedQuery.searchText.isNotBlank()) {
            appliedQuery = appliedQuery.copy(searchText = "")
            refresh(keepContent = false)
        }
    }

    fun setSearchTarget(target: PoolSearchTarget) {
        updateQuery(_state.value.query.copy(searchTarget = target))
    }

    fun setCategory(category: PoolCategoryFilter) {
        updateQuery(_state.value.query.copy(category = category))
    }

    fun setSortOrder(order: PoolSortOrder) {
        updateQuery(_state.value.query.copy(sortOrder = order))
    }

    fun setCoverFilter(safe: Boolean, rules: Blacklist) {
        if (coverSafe == safe && coverRules == rules) return
        coverSafe = safe
        coverRules = rules
        coverJob?.cancel()
        coverGeneration++
        val current = _state.value
        if (current.pools.isEmpty()) {
            if (current.covers.isNotEmpty()) _state.value = current.copy(covers = emptyMap())
            return
        }
        _state.value = current.copy(covers = emptyMap())
        startCoverResolution(generation, current.pools)
    }

    fun resetForSite() {
        generation++
        coverGeneration++
        job?.cancel()
        coverJob?.cancel()
        coverSafe = false
        coverRules = Blacklist("")
        appliedQuery = PoolBrowserQuery()
        failedRequestWasLoadMore = false
        _state.value = PoolBrowserUiState()
    }

    private fun startCoverResolution(token: Long, pools: List<PoolSummary>) {
        val resolver = coverResolver ?: return
        coverJob?.cancel()
        val coverToken = ++coverGeneration
        val safe = coverSafe
        val rules = coverRules
        coverJob = scope.launch {
            try {
                val resolved = resolveBookmarkCovers?.invoke(pools, safe, rules) ?: resolver.resolve(pools, safe, rules)
                val covers = resolved.mapNotNull { (id, url) -> url?.let { id to it } }.toMap()
                if (token == generation && coverToken == coverGeneration) {
                    val filterKey = poolCoverFilterKey(safe, rules)
                    _state.value = _state.value.copy(covers = covers, coverFilterKey = filterKey)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Cover failures leave the neutral placeholder and never fail the list.
            }
        }
    }

    private suspend fun request(token: Long, page: Int, more: Boolean) {
        try {
            val result = loadPools(appliedQuery, page, pageLimit)
            if (token != generation) return
            val current = _state.value
            val existing = if (more) current.pools else emptyList()
            val seen = existing.asSequence().map { it.id }.toMutableSet()
            val merged = existing + result.filter { seen.add(it.id) }
            failedRequestWasLoadMore = false
            _state.value = current.copy(
                pools = merged,
                covers = if (more) current.covers else emptyMap(),
                page = page,
                loading = false,
                loadingMore = false,
                endReached = result.size < pageLimit,
                error = null,
            )
            startCoverResolution(token, merged)
        } catch (error: Throwable) {
            if (error is CancellationException) {
                if (token == generation) {
                    _state.value = _state.value.copy(loading = false, loadingMore = false)
                }
                throw error
            }
            if (token == generation) {
                failedRequestWasLoadMore = more
                _state.value = _state.value.copy(
                    loading = false,
                    loadingMore = false,
                    error = userMessage(error),
                )
            }
        }
    }
}
