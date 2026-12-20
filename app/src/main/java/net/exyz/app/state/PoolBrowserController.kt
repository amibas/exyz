package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.model.PoolBrowserQuery
import net.exyz.app.model.PoolBrowserUiState
import net.exyz.app.model.PoolSummary

internal class PoolBrowserController(
    private val scope: CoroutineScope,
    private val loadPools: suspend (PoolBrowserQuery, Int, Int) -> List<PoolSummary>,
    private val pageLimit: Int = 20,
) {
    private val _state = MutableStateFlow(PoolBrowserUiState())
    val state: StateFlow<PoolBrowserUiState> = _state.asStateFlow()
    private var generation = 0L
    private var job: Job? = null

    fun load() {
        if (_state.value.loading || _state.value.pools.isNotEmpty()) return
        refresh()
    }

    fun refresh() {
        val token = ++generation
        job?.cancel()
        _state.value = _state.value.copy(pools = emptyList(), page = 0, loading = true,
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

    fun resetForSite() {
        generation++
        job?.cancel()
        _state.value = PoolBrowserUiState()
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
                page = page,
                loading = false,
                loadingMore = false,
                endReached = result.size < pageLimit,
                error = null,
            )
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            if (token == generation) {
                _state.value = _state.value.copy(loading = false, loadingMore = false,
                    error = error.message ?: "network")
            }
        }
    }
}
