package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post

internal data class PopularState(
    val period: PopularPeriod = PopularPeriod(),
    val posts: List<Post> = emptyList(),
    val needsLoad: Boolean = true,
    val loading: Boolean = false,
    val error: Int? = null,
)

internal class PopularBoard(private val scope: CoroutineScope, private val gateway: GalleryGateway) {
    private val current = MutableStateFlow(PopularState())
    val state = current.asStateFlow()
    private var request: Job? = null

    fun invalidate() {
        request?.cancel()
        current.value = PopularState(current.value.period)
    }

    fun load(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials) {
        request?.cancel()
        current.value = PopularState(period, needsLoad = false, loading = true)
        request = scope.launch {
            try {
                val posts = gateway.popular(period, safeOnly, credentials)
                current.value = PopularState(period, posts, needsLoad = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.value = PopularState(period, needsLoad = false, error = userMessage(e))
            }
        }
    }

    fun updateFavorite(id: Long, enabled: Boolean) {
        current.update { board ->
            if (board.posts.none { it.id == id }) board
            else board.copy(posts = board.posts.map { if (it.id == id) it.copy(favorited = enabled) else it })
        }
    }
}
