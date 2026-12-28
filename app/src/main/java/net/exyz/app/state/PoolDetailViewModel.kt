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
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.toPoolSummary

/**
 * Pure Navigation 3 entry-scoped [ViewModel] backing **Pool** detail.
 * Checks [SiteSession.poolCache] and local **Pool Bookmarks** for instant rendering,
 * falls back to fetching the [PoolSummary] by ID through [GalleryGateway] on cold process
 * restoration, overlays [SiteSession.favoriteOverrides], and reacts to [SiteSession.sessionEpoch]
 * and effective safe/`Blacklist` changes.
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

    val detailController = PoolDetailController(
        scope = vmScope,
        loadBatch = { tags ->
            val requestSession = siteSession.epoch.get()
            val cacheVersion = siteSession.postCache.revocationVersion()
            val auth = siteSession.credentials.get()
            val loaded = gateway.search(tags, page = 1, limit = 40, credentials = auth) {
                requestSession == siteSession.epoch.get()
            }
            siteSession.cacheIfCurrent(requestSession) { siteSession.postCache.putAll(loaded, cacheVersion) }
            loaded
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
                    controller.close()
                    applyContentFilter()
                    hydrate(forceRemote = false)
                }
        }
        vmScope.launch {
            combine(
                siteSession.effectiveSafe,
                siteSession.preferences.state.map { it.value.blocked }.distinctUntilChanged(),
            ) { safe, blocked -> safe to blocked }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    applyContentFilter()
                }
        }
    }

    fun hydrate(forceRemote: Boolean = false) {
        if (!forceRemote) {
            val cached = siteSession.poolCache.get(poolId)
            if (cached != null) {
                poolError.value = null
                loadingPool.value = false
                controller.open(cached, siteSession.site)
                return
            }
        }
        loadingPool.value = true
        poolError.value = null
        val requestSession = siteSession.epoch.get()
        val auth = siteSession.credentials.get()
        vmScope.launch {
            try {
                val bookmark = if (forceRemote) null else poolBookmarkRepository?.findBookmark(poolId)
                if (requestSession != siteSession.epoch.get()) return@launch
                val loaded = bookmark?.toPoolSummary() ?: gateway.poolSummary(poolId, auth) {
                    requestSession == siteSession.epoch.get()
                }
                if (requestSession != siteSession.epoch.get()) return@launch
                if (bookmark == null) siteSession.cacheIfCurrent(requestSession) { siteSession.poolCache.put(loaded) }
                loadingPool.value = false
                poolError.value = null
                controller.open(loaded, siteSession.site)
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

    fun retry() {
        if (controller.state.value.pool == null) {
            hydrate(forceRemote = true)
        } else {
            controller.retry()
        }
    }

    fun loadMore() = controller.loadMore()

    private fun applyContentFilter() {
        val prefs = siteSession.preferences.state.value
        controller.setContentFilter(
            safe = siteSession.isEffectiveSafe(),
            rules = Blacklist(prefs.value.blocked),
        )
    }

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }
}
