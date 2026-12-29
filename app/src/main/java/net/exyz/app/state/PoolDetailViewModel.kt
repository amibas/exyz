package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PoolBookmarkRepository
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.toPoolSummary

/**
 * Pure Navigation 3 entry-scoped [ViewModel] backing **Pool** detail.
 * Checks [SiteSession.poolCache] and local **Pool Bookmarks** for instant rendering,
 * refreshes authoritative online order once per entry via [SiteSession.poolCoordinator],
 * overlays [SiteSession.favoriteOverrides], and reacts immediately to [SiteSession.sessionEpoch],
 * effective safe/`Blacklist`/author-block rules, and [SiteSession.postCache.revokedIds].
 */
internal class PoolDetailViewModel(
    val siteSession: SiteSession,
    private val poolId: Long,
    private val poolBookmarkRepository: PoolBookmarkRepository? = null,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val loadingPool = MutableStateFlow(false)
    private val poolError = MutableStateFlow<Int?>(null)
    val orderRefreshFailed = MutableStateFlow(false)

    val detailController = PoolDetailController(
        scope = vmScope,
        loadBatch = { tags ->
            val ids = parsePoolIdBatchQuery(tags).orEmpty()
            val result = loadBatchInternal(ids, expectedOrderVersion = null)
            result.error?.let { throw it }
            ids.mapNotNull(result.postsById::get)
        },
        loadBatchResult = ::loadBatchInternal,
    )
    private val controller get() = detailController

    val state: StateFlow<PoolDetailUiState> = combine(
        controller.state,
        siteSession.favoriteOverrides,
        loadingPool,
        poolError,
    ) { detail, overrides, isLoadingPool, loadError ->
        val loaded = detail.loadedPosts.withFavoriteOverrides(overrides)
        val visible = detail.visiblePosts.withFavoriteOverrides(overrides)
        detail.copy(
            loadedPosts = loaded,
            visiblePosts = visible,
            loading = detail.loading || isLoadingPool,
            error = loadError ?: detail.error,
        )
    }.stateIn(vmScope, SharingStarted.Eagerly, controller.state.value)

    init {
        applyContentFilter()
        hydrate()
        vmScope.launch {
            siteSession.sessionEpoch
                .drop(1)
                .collect {
                    orderRefreshFailed.value = false
                    controller.close()
                    applyContentFilter()
                    hydrate(forceRemote = false)
                }
        }
        vmScope.launch {
            combine(
                siteSession.effectiveSafe,
                siteSession.preferences.state.map { it.value.blocked to it.value.blockAuthors }.distinctUntilChanged(),
                siteSession.postCache.revokedIds,
            ) { safe, rulesPair, revoked -> Triple(safe, rulesPair, revoked) }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    applyContentFilter()
                }
        }
    }

    private suspend fun loadBatchInternal(ids: List<Long>, expectedOrderVersion: Long?): PoolBatchFetchResult {
        if (gateway === siteSession.galleryGateway) {
            return siteSession.poolCoordinator.loadPosts(
                ids = ids,
                poolId = poolId,
                expectedOrderVersion = expectedOrderVersion,
            )
        }
        val requestSession = siteSession.epoch.get()
        val cacheVersion = siteSession.postCache.revocationVersion()
        val auth = siteSession.credentials.get()
        val query = ids.joinToString(",", prefix = "id:")
        val loaded = gateway.search(query, page = 1, limit = maxOf(40, ids.size), credentials = auth) {
            requestSession == siteSession.epoch.get()
        }
        val requested = ids.toHashSet()
        val matched = LinkedHashMap<Long, net.exyz.app.model.Post>()
        for (post in loaded) {
            if (post.site == siteSession.site && post.id in requested) matched.putIfAbsent(post.id, post)
        }
        siteSession.cacheIfCurrent(requestSession) { siteSession.postCache.putAll(matched.values, cacheVersion) }
        return PoolBatchFetchResult(postsById = matched, omittedIds = requested - matched.keys)
    }

    fun hydrate(forceRemote: Boolean = false) {
        if (!forceRemote) {
            val cached = siteSession.poolCache.get(poolId)
            if (cached != null) {
                poolError.value = null
                loadingPool.value = false
                orderRefreshFailed.value = false
                val snapshot = siteSession.poolCoordinator.freezeOrderSnapshot(cached, forceRefresh = !cached.orderKnown)
                controller.open(cached, siteSession.site, keepFrozenOrder = cached.orderKnown, orderVersionOverride = snapshot.orderVersion)
                if (cached.orderKnown) return
                refreshOrderInBackground(requestSession = siteSession.epoch.get())
                return
            }
        }
        loadingPool.value = true
        poolError.value = null
        orderRefreshFailed.value = false
        val requestSession = siteSession.epoch.get()
        val auth = siteSession.credentials.get()
        vmScope.launch {
            try {
                val bookmark = if (forceRemote) null else poolBookmarkRepository?.findBookmark(poolId)
                if (requestSession != siteSession.epoch.get()) return@launch
                if (bookmark != null) {
                    val summary = bookmark.toPoolSummary()
                    val summarySnapshot = siteSession.poolCoordinator.freezeOrderSnapshot(summary, forceRefresh = true)
                    loadingPool.value = false
                    poolError.value = null
                    controller.open(summary, siteSession.site, orderVersionOverride = summarySnapshot.orderVersion)
                    refreshOrderInBackground(requestSession)
                    return@launch
                }
                val loaded = if (gateway === siteSession.galleryGateway) {
                    siteSession.poolCoordinator.loadPoolSummary(poolId, requestSession, forceRefresh = forceRemote)
                } else {
                    gateway.poolSummary(poolId, auth) { requestSession == siteSession.epoch.get() }.also {
                        siteSession.cacheIfCurrent(requestSession) { if (it.orderKnown) siteSession.poolCache.put(it) }
                    }
                }
                if (requestSession != siteSession.epoch.get()) return@launch
                val snapshot = siteSession.poolCoordinator.freezeOrderSnapshot(loaded, forceRefresh = true)
                loadingPool.value = false
                poolError.value = null
                orderRefreshFailed.value = false
                controller.open(loaded, siteSession.site, orderVersionOverride = snapshot.orderVersion)
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                if (requestSession == siteSession.epoch.get()) {
                    loadingPool.value = false
                    poolError.value = userMessage(error)
                }
            }
        }
    }

    private fun refreshOrderInBackground(requestSession: Long) {
        loadingPool.value = true
        vmScope.launch {
            try {
                val auth = siteSession.credentials.get()
                val loaded = if (gateway === siteSession.galleryGateway) {
                    siteSession.poolCoordinator.loadPoolSummary(poolId, requestSession, forceRefresh = true)
                } else {
                    gateway.poolSummary(poolId, auth) { requestSession == siteSession.epoch.get() }.also {
                        siteSession.cacheIfCurrent(requestSession) { if (it.orderKnown) siteSession.poolCache.put(it) }
                    }
                }
                if (requestSession != siteSession.epoch.get()) return@launch
                loadingPool.value = false
                orderRefreshFailed.value = false
                if (loaded.orderKnown) {
                    val snapshot = siteSession.poolCoordinator.freezeOrderSnapshot(loaded, forceRefresh = true)
                    controller.open(loaded, siteSession.site, orderVersionOverride = snapshot.orderVersion)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (requestSession == siteSession.epoch.get()) {
                    loadingPool.value = false
                    orderRefreshFailed.value = true
                }
            }
        }
    }

    fun retry() {
        if (controller.state.value.pool == null || controller.state.value.pool?.orderKnown == false) {
            hydrate(forceRemote = true)
        } else {
            controller.retry()
        }
    }

    fun loadMore() = controller.loadMore()

    private fun applyContentFilter() {
        val prefs = siteSession.preferences.state.value
        controller.setPolicy(
            PoolReadingPolicy(
                safe = siteSession.isEffectiveSafe(),
                rules = Blacklist(prefs.value.blocked),
                blockAuthors = prefs.value.blockAuthors,
                revokedIds = siteSession.postCache.revokedIds.value,
            ),
        )
    }

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }
}
