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

internal class PopularBoard(
    private val scope: CoroutineScope,
    private val gateway: GalleryGateway,
    private val session: () -> Long,
) {
    private val current = MutableStateFlow(PopularState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private var generation = 0L
    private var lastSession: Long? = null
    private var loaded = false

    fun hasLoaded(): Boolean = loaded

    fun invalidate() {
        generation++
        request?.cancel()
        request = null
        lastSession = null
        loaded = false
        current.value = PopularState(current.value.period)
    }

    fun markDirty(safeOnly: Boolean) {
        if (!loaded && request == null && current.value.error == null) return
        generation++
        request?.cancel()
        request = null
        val kept = if (safeOnly) current.value.posts.filter { it.rating == "s" } else current.value.posts
        current.value = PopularState(current.value.period, kept, needsLoad = true)
    }

    fun load(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials) {
        val requestSession = session()
        val requestGeneration = ++generation
        val samePeriod = lastSession == requestSession && period == current.value.period
        val kept = if (samePeriod) {
            if (safeOnly) current.value.posts.filter { it.rating == "s" } else current.value.posts
        } else emptyList()
        lastSession = requestSession
        loaded = true
        request?.cancel()
        current.value = PopularState(period, kept, needsLoad = false, loading = true)
        request = scope.launch {
            try {
                if (requestSession != session() || requestGeneration != generation) throw CancellationException()
                val posts = gateway.popular(period, safeOnly, credentials)
                if (requestSession != session() || requestGeneration != generation) return@launch
                current.value = PopularState(
                    period,
                    if (safeOnly) posts.filter { it.rating == "s" } else posts,
                    needsLoad = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestSession == session() && requestGeneration == generation) {
                    current.value = PopularState(period, kept, needsLoad = false, error = userMessage(e))
                }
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
