package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.model.Blacklist
import net.exyz.app.model.Post
import net.exyz.app.model.passesContentFilter
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Site

internal data class PoolDetailUiState(
    val pool: PoolSummary? = null,
    val site: Site? = null,
    val loadedPosts: List<Post> = emptyList(),
    val visiblePosts: List<Post> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: Int? = null,
    val endReached: Boolean = false,
) {
    val hasMore: Boolean get() = pool != null && !endReached
    val poolEmpty: Boolean get() = pool != null && pool.postIds.isEmpty()
    val filteredEmpty: Boolean get() = loadedPosts.isNotEmpty() && visiblePosts.isEmpty()
}

/**
 * Loads a single [PoolSummary]'s Posts in [PoolSummary.postIds] order, one batch at a time.
 * Filtering is applied to the already-ordered loaded Posts so safe mode and blacklist changes
 * never expose hidden Posts.
 */
internal class PoolDetailController(
    private val scope: CoroutineScope,
    private val loadBatch: suspend (String) -> List<Post>,
    private val batchSize: Int = PoolMetadataLoader.BATCH_SIZE,
) {
    private val _state = MutableStateFlow(PoolDetailUiState())
    val state: StateFlow<PoolDetailUiState> = _state.asStateFlow()

    private var generation = 0L
    private var job: Job? = null
    private var currentPool: PoolSummary? = null
    private var currentSite: Site? = null
    private var currentLocalPosts: List<Post>? = null
    private var orderedIds: List<Long> = emptyList()
    private var batches: List<List<Long>> = emptyList()
    private var nextBatch = 0
    private var failedBatch: Int? = null
    private val fetched = HashMap<Long, Post>()
    private var accept: (Post) -> Boolean = { true }

    /**
     * Opens [pool] on [site]. Calling this again for the same Pool and Site keeps the loaded state;
     * switching Pool or Site cancels any in-flight batch and discards late results.
     */
    fun open(pool: PoolSummary, site: Site, localPosts: List<Post>? = null) {
        if (currentPool == pool && currentSite == site && currentLocalPosts == localPosts) return
        val token = ++generation
        job?.cancel()
        currentPool = pool
        currentSite = site
        currentLocalPosts = localPosts
        orderedIds = pool.postIds.distinct()
        batches = if (localPosts == null) orderedIds.chunked(batchSize) else emptyList()
        nextBatch = 0
        failedBatch = null
        fetched.clear()
        val empty = batches.isEmpty()
        _state.value = PoolDetailUiState(
            pool = pool,
            site = site,
            loading = !empty,
            endReached = empty,
        )
        if (localPosts != null) {
            for (post in localPosts) fetched[post.id] = post
            publish()
        } else if (!empty) {
            job = scope.launch { fetch(token, batchIndex = 0) }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.pool == null || current.loading || current.loadingMore ||
            current.endReached || current.error != null
        ) return
        val batch = nextBatch
        if (batch >= batches.size) {
            _state.value = current.copy(endReached = true)
            return
        }
        val token = generation
        _state.value = current.copy(loadingMore = true)
        job = scope.launch { fetch(token, batch) }
    }

    fun retry() {
        val current = _state.value
        val batch = failedBatch ?: return
        if (current.pool == null || current.loading || current.loadingMore) return
        if (batch >= batches.size) return
        val token = generation
        val initial = current.loadedPosts.isEmpty()
        _state.value = current.copy(
            error = null,
            loading = initial,
            loadingMore = !initial,
        )
        job = scope.launch { fetch(token, batch) }
    }

    fun setContentFilter(safe: Boolean, rules: Blacklist) {
        updateFilter { post ->
            post.passesContentFilter(safe, rules)
        }
    }

    fun updateFilter(accept: (Post) -> Boolean) {
        this.accept = accept
        val current = _state.value
        if (current.pool == null) return
        _state.value = current.copy(visiblePosts = current.loadedPosts.filter(accept))
    }

    fun close() {
        generation++
        job?.cancel()
        job = null
        currentPool = null
        currentSite = null
        currentLocalPosts = null
        orderedIds = emptyList()
        batches = emptyList()
        nextBatch = 0
        failedBatch = null
        fetched.clear()
        _state.value = PoolDetailUiState()
    }

    private suspend fun fetch(token: Long, batchIndex: Int) {
        val query = batches[batchIndex].joinToString(",", prefix = "id:")
        try {
            val posts = loadBatch(query)
            if (token != generation) return
            for (post in posts) fetched[post.id] = post
            nextBatch = batchIndex + 1
            failedBatch = null
            publish()
        } catch (error: Throwable) {
            if (error is CancellationException) {
                if (token == generation) {
                    _state.value = _state.value.copy(loading = false, loadingMore = false)
                }
                throw error
            }
            if (token != generation) return
            failedBatch = batchIndex
            _state.value = _state.value.copy(
                loading = false,
                loadingMore = false,
                error = userMessage(error),
            )
        }
    }

    private fun publish() {
        val ordered = orderedIds.mapNotNull(fetched::get)
        val visible = ordered.filter(accept)
        _state.value = _state.value.copy(
            loadedPosts = ordered,
            visiblePosts = visible,
            loading = false,
            loadingMore = false,
            error = null,
            endReached = nextBatch >= batches.size,
        )
    }
}

internal fun adjacentPosts(posts: List<Post>, currentId: Long): Pair<Post?, Post?> {
    val index = posts.indexOfFirst { it.id == currentId }
    if (index < 0) return null to null
    return posts.getOrNull(index - 1) to posts.getOrNull(index + 1)
}
