package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post

/**
 * Pure Navigation 3 entry-scoped [ViewModel] wrapping [PopularBoard].
 * Reactively overlays [SiteSession.favoriteOverrides] and invalidates autonomously
 * on [SiteSession.sessionEpoch] and [SiteSession.effectiveSafe] changes.
 */
internal class PopularViewModel(
    val siteSession: SiteSession,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope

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
        vmScope.launch {
            siteSession.sessionEpoch
                .drop(1)
                .collect {
                    board.invalidate()
                }
        }
        vmScope.launch {
            siteSession.effectiveSafe
                .drop(1)
                .collect {
                    board.invalidate()
                }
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
