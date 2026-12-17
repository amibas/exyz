package net.exyz.app.state

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.BuildConfig
import net.exyz.app.data.AppRelease
import net.exyz.app.data.ReleaseGateway
import net.exyz.app.data.ReleaseVersion
import net.exyz.app.data.SettingsRepository
import org.json.JSONException
import java.io.IOException

internal sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object Current : UpdateStatus
    data object NoRelease : UpdateStatus
    data object Failed : UpdateStatus
    data class Available(val release: AppRelease) : UpdateStatus
}

internal class AppUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsRepository.get(application)
    private val gateway = ReleaseGateway()
    private val _checkOnStartup = MutableStateFlow(store.settings.value.checkUpdatesOnStartup)
    val checkOnStartup = _checkOnStartup.asStateFlow()
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status = _status.asStateFlow()
    private val _startupNotice = MutableStateFlow<AppRelease?>(null)
    val startupNotice = _startupNotice.asStateFlow()

    init {
        if (_checkOnStartup.value) check(startup = true)
    }

    fun setCheckOnStartup(enabled: Boolean) {
        store.edit { it.copy(checkUpdatesOnStartup = enabled) }
        _checkOnStartup.value = enabled
        if (!enabled) dismissStartupNotice()
    }

    fun checkNow() = check(startup = false)

    fun dismissStartupNotice() {
        _startupNotice.value = null
    }

    private fun check(startup: Boolean) {
        if (_status.value == UpdateStatus.Checking) return
        _status.value = UpdateStatus.Checking
        viewModelScope.launch {
            val result = try {
                checkRelease()
            } catch (_: IOException) {
                UpdateStatus.Failed
            } catch (_: JSONException) {
                UpdateStatus.Failed
            }
            _status.value = result
            if (startup && _checkOnStartup.value && result is UpdateStatus.Available) {
                _startupNotice.value = result.release
            }
        }
    }

    private suspend fun checkRelease(): UpdateStatus {
        val installed = ReleaseVersion.parse(BuildConfig.VERSION_NAME) ?: return UpdateStatus.Failed
        val release = gateway.latest() ?: return UpdateStatus.NoRelease
        return if (release.version > installed) UpdateStatus.Available(release) else UpdateStatus.Current
    }
}
