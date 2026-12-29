package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.BridgeException
import net.exyz.app.data.Credentials
import net.exyz.app.model.SitePreferences

internal data class PreferenceState(
    val value: SitePreferences = SitePreferences(),
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: Int? = null,
    val saved: Int = 0,
    val ready: Boolean = false,
)

internal class PreferenceController(
    private val scope: CoroutineScope,
    private val fetch: suspend (Credentials) -> SitePreferences,
    private val savePreferences: suspend (Credentials, SitePreferences, SitePreferences) -> SitePreferences,
    private val credentials: () -> Credentials,
    private val session: () -> Long,
    private val fetchFresh: suspend (Credentials) -> SitePreferences = fetch,
    private val applied: (SitePreferences) -> Unit,
) {
    private val current = MutableStateFlow(PreferenceState())
    val state = current.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var accessDenied = false

    fun switchAccount(requireFresh: Boolean = false) {
        job?.cancel()
        job = null
        current.value = PreferenceState()
        accessDenied = false
        launchLoad(null, requireFresh = requireFresh)
    }

    fun restoreGuest(value: SitePreferences) {
        job?.cancel()
        job = null
        generation++
        accessDenied = false
        current.value = PreferenceState(value = value, ready = true)
        applied(value)
    }

    fun refresh() {
        if (!current.value.saving) launchLoad(null)
    }

    fun save(value: SitePreferences) {
        if (!current.value.saving && !current.value.loading && current.value.ready) launchLoad(value)
    }

    private fun launchLoad(change: SitePreferences?, requireFresh: Boolean = false) {
        job?.cancel()
        val auth = credentials()
        val before = current.value
        val requestSession = session()
        val requestGeneration = ++generation
        current.value = before.copy(
            loading = change == null,
            saving = change != null,
            error = null,
        )
        job = scope.launch {
            try {
                if (requestSession != session() || requestGeneration != generation) throw CancellationException()
                val settings = if (change == null) {
                    if (requireFresh || accessDenied) fetchFresh(auth) else fetch(auth)
                } else {
                    savePreferences(auth, before.value, change)
                }
                if (requestSession != session() || requestGeneration != generation) return@launch
                accessDenied = false
                current.value = PreferenceState(
                    value = settings,
                    ready = true,
                    saved = before.saved + if (change == null) 0 else 1,
                )
                applied(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestSession != session() || requestGeneration != generation) return@launch
                // A failed retry must not reinstate a cached policy after a Site refusal.
                if (change == null && (e is BridgeException.Auth || e is BridgeException.Denied)) accessDenied = true
                current.value = before.copy(
                    loading = false, saving = false, error = userMessage(e), ready = before.ready && !accessDenied,
                )
            }
        }
    }
}
