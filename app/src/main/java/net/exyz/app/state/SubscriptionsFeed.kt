package net.exyz.app.state

import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.filterBySafety
import net.exyz.app.model.isSafeRating
import net.exyz.app.model.Site
import net.exyz.app.model.validateArtistTag

internal data class SubscriptionsFeedUiState(
    val selectedArtist: String? = null,
    val posts: List<Post> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val endReached: Boolean = false,
    @StringRes val error: Int? = null,
    val refreshFailed: Boolean = false,
    val hasLoaded: Boolean = false,
    val page: Int = 0,
)

internal class SubscriptionsFeed(
    private val scope: CoroutineScope,
    private val site: Site,
    private val searchPosts: suspend (tags: String, page: Int, limit: Int) -> List<Post>,
    private val pageSize: () -> Int = { GalleryDisplaySettings.DEFAULT_PAGE_SIZE },
    private val safeOnly: () -> Boolean = { false },
    private val ready: () -> Boolean = { true },
    private val autoLoad: Boolean = true,
    initialActive: Boolean = true,
    initialSelectedArtist: String? = null,
    private val onLoaded: (List<Post>) -> Unit = {},
) {
    private class Batch(
        val artists: List<String>,
        val query: String,
        var nextPage: Int = 1,
        var exhausted: Boolean = false,
        val buffer: ArrayDeque<Post> = ArrayDeque(),
    )

    private class WorkingBatch(
        val batch: Batch,
        var nextPage: Int = batch.nextPage,
        var exhausted: Boolean = batch.exhausted,
        val buffer: ArrayDeque<Post> = ArrayDeque(batch.buffer),
    )

    private val _state = MutableStateFlow(SubscriptionsFeedUiState(selectedArtist = initialSelectedArtist))
    val state: StateFlow<SubscriptionsFeedUiState> = _state.asStateFlow()

    private var artists: List<String> = emptyList()
    private var subscriptionsLoaded = false
    private var batches: List<Batch> = emptyList()
    private var seenIds: MutableSet<Long> = emptySet<Long>().toMutableSet()
    private var generation = 0L
    private var job: Job? = null
    private var failedRequestWasLoadMore = false
    private var loadingEnabled = autoLoad
    private var active = initialActive
    private var dirty = false

    fun onSubscriptionsChanged(subscribed: List<String>) {
        val firstLoad = !subscriptionsLoaded
        subscriptionsLoaded = true
        val normalized = subscribed.mapNotNull { raw ->
            (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag
        }.distinct().sorted()
        val previousSelected = _state.value.selectedArtist
        val selected = previousSelected?.takeIf { it in normalized }
        val changed = firstLoad || normalized != artists || selected != previousSelected
        artists = normalized
        if (!changed) return
        if (normalized.isEmpty()) {
            cancel()
            resetBatches()
            dirty = false
            _state.value = SubscriptionsFeedUiState(selectedArtist = null, hasLoaded = true)
            return
        }
        _state.value = _state.value.copy(selectedArtist = selected)
        if (!loadingEnabled) return
        if (!active) {
            markDirty(keepContent = false)
            return
        }
        refresh(keepContent = false)
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active && loadingEnabled && dirty && ready()) {
            dirty = false
            refresh(keepContent = _state.value.posts.isNotEmpty())
        }
    }

    fun markDirty(keepContent: Boolean = true) {
        if (!loadingEnabled || artists.isEmpty()) return
        cancel()
        resetBatches()
        seenIds.clear()
        failedRequestWasLoadMore = false
        dirty = true
        val safe = safeOnly()
        _state.update { current ->
            val kept = if (keepContent) current.posts.filterBySafety(safe) else emptyList()
            current.copy(
                posts = kept,
                loading = false,
                loadingMore = false,
                error = null,
                refreshFailed = false,
            )
        }
    }

    fun activate() {
        if (loadingEnabled) return
        loadingEnabled = true
        if (artists.isEmpty()) return
        if (active && ready()) {
            dirty = false
            refresh(keepContent = false)
        } else {
            dirty = true
        }
    }

    fun refresh(keepContent: Boolean = _state.value.posts.isNotEmpty()) {
        if (!subscriptionsLoaded) return
        val token = ++generation
        job?.cancel()
        resetBatches()
        seenIds.clear()
        failedRequestWasLoadMore = false
        if (artists.isEmpty()) {
            dirty = false
            _state.value = SubscriptionsFeedUiState(selectedArtist = null, hasLoaded = true)
            return
        }
        if (!loadingEnabled || !ready()) {
            dirty = loadingEnabled
            _state.value = _state.value.copy(loading = false, loadingMore = false)
            return
        }
        dirty = false
        val current = _state.value
        val kept = if (keepContent) current.posts.filterBySafety(safeOnly()) else emptyList()
        val keep = keepContent && kept.isNotEmpty()
        _state.value = if (keep) {
            current.copy(posts = kept, loading = true, loadingMore = false, error = null, refreshFailed = false)
        } else {
            current.copy(
                posts = emptyList(),
                page = 0,
                endReached = false,
                loading = true,
                loadingMore = false,
                error = null,
                refreshFailed = false,
                hasLoaded = false,
            )
        }
        batches = buildBatches(_state.value.selectedArtist)
        job = scope.launch { request(token, more = false, keepContent = keep) }
    }

    fun clearSelection() {
        if (_state.value.selectedArtist == null) return
        _state.update { it.copy(selectedArtist = null) }
        markDirty(keepContent = false)
    }

    fun selectArtist(artistTag: String?) {
        val normalized = artistTag?.let { raw ->
            (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag
        }
        if (normalized == _state.value.selectedArtist) return
        _state.value = _state.value.copy(selectedArtist = normalized)
        refresh(keepContent = false)
    }

    fun loadMore(allowRetry: Boolean = false) {
        val current = _state.value
        if (current.loading || current.loadingMore || current.endReached || current.page == 0) return
        if (current.error != null && !allowRetry) return
        if (!loadingEnabled || artists.isEmpty() || !ready()) return
        val token = generation
        _state.value = current.copy(
            loadingMore = true,
            error = if (allowRetry) null else current.error,
        )
        job = scope.launch { request(token, more = true, keepContent = true) }
    }

    fun retry() {
        val current = _state.value
        if (current.posts.isEmpty() || !failedRequestWasLoadMore) {
            refresh(keepContent = current.posts.isNotEmpty())
        } else {
            loadMore(allowRetry = true)
        }
    }

    fun reset() {
        cancel()
        resetBatches()
        seenIds.clear()
        dirty = loadingEnabled
        _state.value = SubscriptionsFeedUiState(selectedArtist = _state.value.selectedArtist)
    }

    fun updateFavorite(postId: Long, favorited: Boolean) {
        _state.update { state ->
            if (state.posts.none { it.id == postId }) state
            else state.copy(posts = state.posts.map {
                if (it.id == postId) it.copy(favorited = favorited) else it
            })
        }
    }

    private fun cancel() {
        generation++
        job?.cancel()
        job = null
    }

    private fun resetBatches() {
        batches = emptyList()
    }

    private suspend fun request(token: Long, more: Boolean, keepContent: Boolean) {
        val collected = ArrayList<Post>()
        try {
            val limit = pageSize().coerceAtLeast(1)
            val end = fillPage(token, limit, collected)
            if (token != generation) return
            failedRequestWasLoadMore = false
            val current = _state.value
            val merged = if (more) {
                val mergedIds = current.posts.mapTo(HashSet()) { it.id }
                current.posts + collected.filter { mergedIds.add(it.id) }
            } else {
                collected
            }
            _state.value = current.copy(
                posts = merged,
                page = if (more) current.page + 1 else 1,
                loading = false,
                loadingMore = false,
                endReached = end,
                error = null,
                refreshFailed = false,
                hasLoaded = true,
            )
            onLoaded(collected)
        } catch (error: Throwable) {
            if (error is CancellationException) {
                if (token == generation) {
                    _state.value = _state.value.copy(loading = false, loadingMore = false)
                }
                throw error
            }
            if (token == generation) {
                failedRequestWasLoadMore = more
                val current = _state.value
                val retainCollected = more || !(keepContent && current.posts.isNotEmpty())
                val retained = when {
                    more -> {
                        val ids = current.posts.mapTo(HashSet()) { it.id }
                        current.posts + collected.filter { ids.add(it.id) }
                    }
                    keepContent && current.posts.isNotEmpty() -> current.posts
                    else -> collected
                }
                if (retainCollected) collected.forEach { seenIds.add(it.id) }
                _state.value = current.copy(
                    posts = retained,
                    loading = false,
                    loadingMore = false,
                    error = userMessage(error),
                    refreshFailed = !more && retained.isNotEmpty(),
                    hasLoaded = true,
                )
                if (retainCollected && collected.isNotEmpty()) onLoaded(emptyList())
            }
        }
    }

    private suspend fun fillPage(token: Long, limit: Int, out: MutableList<Post>): Boolean {
        val safe = safeOnly()
        val workingSeen = seenIds.toMutableSet()
        val working = batches.map { WorkingBatch(it) }
        while (out.size < limit) {
            if (token != generation) throw CancellationException()
            for (item in working) {
                if (!item.exhausted && item.buffer.isEmpty()) {
                    val page = item.nextPage
                    val loaded = searchPosts(item.batch.query, page, limit)
                    if (token != generation) throw CancellationException()
                    item.nextPage = page + 1
                    if (loaded.size < limit) item.exhausted = true
                    if (loaded.isNotEmpty()) item.buffer.addAll(loaded.sortedByDescending { it.id })
                }
            }
            if (token != generation) throw CancellationException()
            var best: WorkingBatch? = null
            for (item in working) {
                val head = item.buffer.firstOrNull() ?: continue
                val bestHead = best?.buffer?.firstOrNull()
                if (bestHead == null || head.id > bestHead.id) best = item
            }
            if (best == null) {
                commit(working, workingSeen)
                return working.all { it.exhausted }
            }
            val post = best.buffer.removeFirst()
            if (!workingSeen.add(post.id)) continue
            if (safe && !post.rating.isSafeRating()) continue
            out += post
        }
        commit(working, workingSeen)
        return working.all { it.exhausted && it.buffer.isEmpty() }
    }

    private fun commit(working: List<WorkingBatch>, workingSeen: Set<Long>) {
        for (item in working) {
            item.batch.nextPage = item.nextPage
            item.batch.exhausted = item.exhausted
            item.batch.buffer.clear()
            item.batch.buffer.addAll(item.buffer)
        }
        seenIds.clear()
        seenIds.addAll(workingSeen)
    }

    private fun buildBatches(selectedArtist: String?): List<Batch> {
        val safe = safeOnly()
        val modifiers = buildList {
            if (safe) add("rating:s")
            site.searchDialect.explicitNewestOrder?.let(::add)
        }
        fun queryFor(tags: List<String>): String {
            val artistTerms = if (tags.size == 1) tags[0] else tags.joinToString(" ") { "~$it" }
            return (listOf(artistTerms) + modifiers).joinToString(" ")
        }
        return if (selectedArtist != null) {
            listOf(Batch(listOf(selectedArtist), queryFor(listOf(selectedArtist))))
        } else {
            artists.chunked(MAX_ARTISTS_PER_BATCH).map { chunk ->
                Batch(chunk, queryFor(chunk))
            }
        }
    }

    private companion object {
        const val MAX_ARTISTS_PER_BATCH = 30
    }
}
