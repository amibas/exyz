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

internal class PoolBrowserController(
    private val scope: CoroutineScope,
    private val loadPools: suspend (PoolBrowserQuery, Int, Int) -> List<PoolSummary>,
    private val pageLimit: Int = 20,
    loadPosts: (suspend (String) -> List<Post>)? = null,
    private val coverResolver: PoolCoverResolver? = loadPosts?.let { PoolCoverResolver(loadPosts = it) },
) {
    private val _state = MutableStateFlow(PoolBrowserUiState())
    val state: StateFlow<PoolBrowserUiState> = _state.asStateFlow()
    private var generation = 0L
    private var job: Job? = null
    private var coverGeneration = 0L
    private var coverJob: Job? = null
    private var coverSafe = false
    private var coverRules = Blacklist("")

    fun load() {
        if (_state.value.loading || _state.value.pools.isNotEmpty()) return
        refresh()
    }

    fun refresh() {
        val token = ++generation
        job?.cancel()
        coverJob?.cancel()
        coverGeneration++
        _state.value = _state.value.copy(pools = emptyList(), covers = emptyMap(), page = 0, loading = true,
            loadingMore = false, endReached = false, error = null)
        job = scope.launch { request(token, 1, false) }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || current.endReached || current.error != null) return
        val token = generation
        val nextPage = current.page + 1
        _state.value = current.copy(loadingMore = true)
        job = scope.launch { request(token, nextPage, true) }
    }

    fun retry() {
        if (_state.value.pools.isEmpty()) refresh() else loadMore()
    }

    fun updateQuery(query: PoolBrowserQuery) {
        if (query == _state.value.query) return
        _state.value = _state.value.copy(query = query)
        refresh()
    }

    fun setSearchText(text: String) {
        updateQuery(_state.value.query.copy(searchText = text))
    }

    fun submitSearch() {
        refresh()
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
        if (coverSafe == safe && coverRules === rules) return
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
        _state.value = PoolBrowserUiState()
    }

    private fun startCoverResolution(token: Long, pools: List<PoolSummary>) {
        val resolver = coverResolver ?: return
        coverJob?.cancel()
        val coverToken = ++coverGeneration
        coverJob = scope.launch {
            try {
                val covers = resolver.resolve(pools, coverSafe, coverRules)
                if (token == generation && coverToken == coverGeneration) {
                    _state.value = _state.value.copy(covers = covers)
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
            val result = loadPools(_state.value.query, page, pageLimit)
            if (token != generation) return
            val existing = if (more) _state.value.pools else emptyList()
            val seen = existing.asSequence().map { it.id }.toMutableSet()
            val merged = existing + result.filter { seen.add(it.id) }
            _state.value = _state.value.copy(
                pools = merged,
                covers = if (more) _state.value.covers else emptyMap(),
                page = page,
                loading = false,
                loadingMore = false,
                endReached = result.size < pageLimit,
                error = null,
            )
            startCoverResolution(token, merged)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            if (token == generation) {
                _state.value = _state.value.copy(loading = false, loadingMore = false,
                    error = error.message ?: "network")
            }
        }
    }
}
