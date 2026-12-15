package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class Paginator<T>(
    private val scope: CoroutineScope,
    private val pageSize: Int,
    private val idOf: (T) -> Long,
) {
    private var job: Job? = null
    private var generation = 0L

    fun invalidate() {
        generation++
        job?.cancel()
        job = null
    }

    fun load(
        reset: Boolean,
        isCurrent: () -> Boolean,
        onStart: () -> Unit,
        fetch: suspend () -> List<T>,
        onSuccess: (loaded: List<T>, endReached: Boolean, reset: Boolean) -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        if (reset) {
            generation++
            job?.cancel()
        }
        val currentGeneration = generation
        onStart()
        job = scope.launch {
            try {
                val loaded = fetch()
                if (currentGeneration != generation || !isCurrent()) return@launch
                onSuccess(loaded, loaded.size < pageSize, reset)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (currentGeneration == generation && isCurrent()) onFailure(e)
            }
        }
    }

    fun merge(existing: List<T>, incoming: List<T>): List<T> {
        if (incoming.isEmpty()) return existing
        val seen = existing.mapTo(HashSet<Long>(), idOf)
        return existing + incoming.filter { seen.add(idOf(it)) }
    }
}
