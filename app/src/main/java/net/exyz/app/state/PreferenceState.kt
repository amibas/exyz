package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.Credentials
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.model.Site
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
    private val site: Site,
    private val gateway: PreferencesGateway,
    private val credentials: () -> Credentials,
    private val session: () -> Long,
    private val applied: (SitePreferences) -> Unit,
) {
    private val current = MutableStateFlow(PreferenceState())
    val state = current.asStateFlow()
    private var job: Job? = null
    private var generation = 0L

    fun switchAccount() {
        job?.cancel()
        job = null
        current.value = PreferenceState()
        launchLoad(null)
    }

    fun refresh() {
        if (!current.value.saving) launchLoad(null)
    }

    fun save(value: SitePreferences) {
        if (!current.value.saving && !current.value.loading && current.value.ready) launchLoad(value)
    }

    private fun launchLoad(change: SitePreferences?) {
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
                    gateway.fetch(auth)
                } else {
                    gateway.save(auth, before.value, change)
                }
                if (requestSession != session() || requestGeneration != generation) return@launch
                val ready = if (auth.isSignedIn && site.supportsRemotePreferences) settings.id > 0L else true
                current.value = PreferenceState(
                    value = settings,
                    ready = ready,
                    saved = before.saved + if (change == null) 0 else 1,
                )
                applied(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestSession != session() || requestGeneration != generation) return@launch
                current.value = before.copy(loading = false, saving = false, error = userMessage(e))
            }
        }
    }
}
