package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.normalizeArtistTag
import net.exyz.app.model.validateArtistTag

internal class ArtistSuggestionController(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val subscribed: () -> Set<String> = { emptySet() },
    private val load: suspend (prefix: String, isCurrent: () -> Boolean) -> List<String>,
) {
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private var job: Job? = null
    private var epoch = 0L

    fun suggest(prefix: String) {
        job?.cancel()
        val request = ++epoch
        val normalized = normalizeArtistTag(prefix)
        if (normalized.isEmpty()) {
            _suggestions.value = emptyList()
            _loading.value = false
            return
        }
        _suggestions.value = emptyList()
        _loading.value = true
        job = scope.launch {
            try {
                delay(debounceMs)
                if (request != epoch) return@launch
                val tags = load(normalized) { request == epoch }
                if (request != epoch) return@launch
                val taken = subscribed()
                _suggestions.value = tags.asSequence()
                    .mapNotNull { raw -> (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag }
                    .filter { it !in taken }
                    .distinct()
                    .toList()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (request == epoch) _suggestions.value = emptyList()
            } finally {
                if (request == epoch) _loading.value = false
            }
        }
    }

    fun clear() {
        job?.cancel()
        epoch++
        _suggestions.value = emptyList()
        _loading.value = false
    }

    private companion object {
        const val DEFAULT_DEBOUNCE_MS = 280L
    }
}
