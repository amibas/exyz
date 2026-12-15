package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.Credentials
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.model.SitePreferences

internal data class PreferenceState(
    val value: SitePreferences,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: Int? = null,
    val saved: Int = 0,
)

internal class PreferenceController(
    private val scope: CoroutineScope,
    private val gateway: PreferencesGateway,
    private val credentials: () -> Credentials,
    private val applied: (SitePreferences) -> Unit,
) {
    private val current = MutableStateFlow(PreferenceState(gateway.guest()))
    val state = current.asStateFlow()
    private var job: Job? = null

    fun switchAccount() {
        job?.cancel()
        current.value = PreferenceState(if (credentials().isSignedIn) SitePreferences() else gateway.guest())
        if (credentials().isSignedIn) refresh()
    }

    fun refresh() {
        if (credentials().isSignedIn && !current.value.saving) request(null)
    }

    fun save(value: SitePreferences) {
        if (!current.value.saving && !current.value.loading) request(value)
    }

    private fun request(change: SitePreferences?) {
        val auth = credentials()
        val before = current.value
        job?.cancel()
        current.value = before.copy(loading = change == null, saving = change != null, error = null)
        job = scope.launch {
            try {
                val settings = if (change == null) gateway.fetch(auth) else gateway.save(auth, before.value, change)
                if (auth !== credentials()) return@launch
                current.value = PreferenceState(settings, saved = before.saved + if (change == null) 0 else 1)
                applied(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (auth === credentials()) current.value = before.copy(loading = false, saving = false, error = userMessage(e))
            }
        }
    }
}
