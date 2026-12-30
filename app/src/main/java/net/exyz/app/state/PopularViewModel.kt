package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post

/**
 * Pure Navigation 3 entry-scoped [ViewModel] wrapping [PopularBoard].
 * Reactively overlays [SiteSession.favoriteOverrides] and invalidates autonomously
 * on [SiteSession.observeQueryPolicy] changes.
 */
internal class PopularViewModel(
    val siteSession: SiteSession,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private var active = initialActive
    private var requested = false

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
        siteSession.observeQueryPolicy(vmScope) { change, safe ->
            when {
                safe == null -> board.invalidate()
                active && requested -> loadIfNeeded()
                change == QueryChange.SESSION -> board.invalidate()
                change == QueryChange.POLICY -> board.markDirty(safe)
            }
        }
    }

    fun setActive(active: Boolean) {
        this.active = active
        if (active) {
            requested = true
            loadIfNeeded()
        }
    }

    private fun loadIfNeeded() {
        if (siteSession.isFilterPolicyReady() && board.needsLoad(siteSession.isEffectiveSafe())) refresh()
    }

    fun load(period: PopularPeriod) {
        requested = true
        if (!siteSession.isFilterPolicyReady()) {
            board.invalidate(period)
            return
        }
        board.load(
            period = period,
            safeOnly = siteSession.isEffectiveSafe(),
            credentials = siteSession.credentials.get(),
        )
    }

    fun neighbors(postId: Long) = siteSession.listNeighbors(state.value.posts, postId)
    fun contains(postId: Long) = state.value.posts.any { it.id == postId }

    fun refresh() = load(board.state.value.period)

    fun invalidate() = board.invalidate()

    fun toggleFavorite(post: Post) = siteSession.toggleFavorite(post)
}
