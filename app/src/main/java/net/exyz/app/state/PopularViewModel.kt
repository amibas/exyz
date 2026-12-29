package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post

/**
 * Pure Navigation 3 entry-scoped [ViewModel] wrapping [PopularBoard].
 * Reactively overlays [SiteSession.favoriteOverrides] and invalidates autonomously
 * on [SiteSession.queryPolicy] changes.
 */
internal class PopularViewModel(
    val siteSession: SiteSession,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private var active = initialActive

    private val board = PopularBoard(
        scope = vmScope,
        gateway = gateway,
        session = siteSession.epoch::get,
    )

    val state: StateFlow<PopularState> = combine(
        board.state,
        siteSession.favoriteOverrides,
    ) { current, overrides ->
        val overlaid = current.posts.withFavoriteOverrides(overrides)
        if (overlaid === current.posts) current else current.copy(posts = overlaid)
    }.stateIn(vmScope, SharingStarted.Eagerly, board.state.value)

    init {
        var epoch = siteSession.epoch.get()
        var initial = true
        vmScope.launch {
            siteSession.queryPolicy.collect { policy ->
                if (epoch != policy.epoch) {
                    epoch = policy.epoch
                    board.invalidate()
                } else if (policy.safe != null) {
                    if (!initial && board.hasLoaded()) {
                        if (active) load(board.state.value.period)
                        else board.markDirty(policy.safe)
                    }
                } else if (board.hasLoaded()) {
                    board.invalidate()
                }
                initial = false
            }
        }
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active && board.hasLoaded() && board.state.value.needsLoad && siteSession.isFilterPolicyReady()) {
            load(board.state.value.period)
        }
    }

    fun load(period: PopularPeriod) {
        board.load(
            period = period,
            safeOnly = siteSession.isEffectiveSafe(),
            credentials = siteSession.credentials.get(),
        )
    }

    fun refresh() = load(board.state.value.period)

    fun invalidate() = board.invalidate()

    fun toggleFavorite(post: Post) = siteSession.toggleFavorite(post)
}
