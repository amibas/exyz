package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.downloadKey
import net.exyz.app.ui.pools.toPoolLocalEvidence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.BridgeException
import net.exyz.app.data.allowsPoolFallback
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
    coroutineScope: CoroutineScope? = null,
    downloads: DownloadCoordinator? = null,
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
        confirmSinglePost = ::confirmSinglePostInternal,
        loadLocalEvidence = downloads?.let { coordinator ->
            { ids ->
                withContext(Dispatchers.IO) {
                    val records = coordinator.records.value
                    buildMap {
                        for (id in ids) {
                            val record = records[downloadKey(id, siteSession.site)] ?: continue
                            put(id, record.toPoolLocalEvidence(coordinator.displayUri(record) != null))
                        }
                    }
                }
            }
        },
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
                siteSession.poolCoordinator.deniedIds,
            ) { safe, rulesPair, revoked, denied -> Triple(safe, rulesPair, revoked to denied) }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    applyContentFilter()
                }
        }
    }

    private suspend fun loadBatchInternal(ids: List<Long>, expectedOrderVersion: Long?) =
        siteSession.poolCoordinator.loadPosts(ids, poolId, expectedOrderVersion)

    private suspend fun confirmSinglePostInternal(postId: Long, expectedOrderVersion: Long?) =
        siteSession.poolCoordinator.confirmSinglePost(
            postId = postId,
            poolId = poolId,
            expectedOrderVersion = expectedOrderVersion,
        )

    private fun hydrate(forceRemote: Boolean = false) {
        val requestSession = siteSession.epoch.get()
        val coordinator = siteSession.poolCoordinator
        val cached = siteSession.poolCache.get(poolId)
        loadingPool.value = true
        poolError.value = null
        orderRefreshFailed.value = false
        vmScope.launch {
            try {
                if (!forceRemote) {
                    // A browser result can seed the first visit, but a previous visit's order is stale.
                    val saved = when {
                        cached == null -> poolBookmarkRepository?.findBookmark(poolId)?.toPoolSummary()
                        coordinator.currentOrderSnapshot(poolId) != null -> cached.copy(postIds = emptyList(), summaryOnly = true)
                        else -> cached
                    }
                    if (requestSession != siteSession.epoch.get()) return@launch
                    if (saved != null) {
                        val snapshot = coordinator.freezeOrderSnapshot(saved, forceRefresh = true)
                        controller.open(saved, siteSession.site, orderVersionOverride = snapshot.orderVersion)
                        if (saved.orderKnown) return@launch
                    }
                }
                val loaded = coordinator.loadPoolSummary(poolId, requestSession, forceRefresh = true)
                if (requestSession != siteSession.epoch.get()) return@launch
                if (!loaded.orderKnown) {
                    if (controller.state.value.pool == null) controller.open(loaded, siteSession.site)
                    throw BridgeException.Decode("Missing Pool order")
                }
                val snapshot = coordinator.freezeOrderSnapshot(loaded, forceRefresh = true)
                controller.open(loaded, siteSession.site, orderVersionOverride = snapshot.orderVersion)
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                if (requestSession == siteSession.epoch.get()) {
                    poolError.value = userMessage(error)
                    orderRefreshFailed.value = error.allowsPoolFallback()
                }
            } finally {
                if (requestSession == siteSession.epoch.get()) loadingPool.value = false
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
                deniedIds = siteSession.poolCoordinator.deniedIds.value,
            ),
        )
    }

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }
}
