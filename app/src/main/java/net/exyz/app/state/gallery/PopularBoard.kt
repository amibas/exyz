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
import net.exyz.app.model.filterBySafety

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
    private var lastSafe = false

    fun needsLoad(safeOnly: Boolean): Boolean =
        current.value.needsLoad || lastSession != session() || lastSafe != safeOnly

    fun invalidate(period: PopularPeriod = current.value.period) {
        generation++
        request?.cancel()
        request = null
        lastSession = null
        current.value = PopularState(period)
    }

    fun markDirty(safeOnly: Boolean) {
        if (lastSession == null) return
        generation++
        request?.cancel()
        request = null
        val kept = current.value.posts.filterBySafety(safeOnly)
        current.value = PopularState(current.value.period, kept, needsLoad = true)
    }

    fun load(period: PopularPeriod, safeOnly: Boolean, credentials: Credentials) {
        val requestSession = session()
        val requestGeneration = ++generation
        val samePeriod = lastSession == requestSession && period == current.value.period
        val kept = if (samePeriod) {
            current.value.posts.filterBySafety(safeOnly)
        } else emptyList()
        lastSession = requestSession
        lastSafe = safeOnly
        request?.cancel()
        current.value = PopularState(period, kept, needsLoad = false, loading = true)
        request = scope.launch {
            try {
                if (requestSession != session() || requestGeneration != generation) throw CancellationException()
                val posts = gateway.popular(period, safeOnly, credentials)
                if (requestSession != session() || requestGeneration != generation) return@launch
                current.value = PopularState(
                    period,
                    posts.filterBySafety(safeOnly),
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
