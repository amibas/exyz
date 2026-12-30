package net.exyz.app.ui.account

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.BackupException
import net.exyz.app.data.BackupExportOptions
import net.exyz.app.data.BackupImportFile
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestorePlan
import net.exyz.app.data.BackupRestoreResult
import net.exyz.app.data.PreparedBackup
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.RestoreOptions
import net.exyz.app.data.RestoreReport
import net.exyz.app.data.plan
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException

internal interface BackupDocuments {
    suspend fun read(uri: Uri): String
    suspend fun write(uri: Uri, backup: String)
}

internal class SafBackupDocuments(private val resolver: ContentResolver) : BackupDocuments {
    override suspend fun read(uri: Uri): String = withContext(Dispatchers.IO) {
        val input = resolver.openInputStream(uri) ?: throw IOException("Unable to open backup document")
        readBackupDocument(input)
    }

    override suspend fun write(uri: Uri, backup: String) = withContext(Dispatchers.IO) {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Unable to open backup document")
        output.bufferedWriter(Charsets.UTF_8).use { it.write(backup) }
    }
}

private const val MAX_BACKUP_DOCUMENT_BYTES = 16 * 1024 * 1024

internal fun readBackupDocument(input: InputStream, maxBytes: Int = MAX_BACKUP_DOCUMENT_BYTES): String {
    val bounded = object : FilterInputStream(input) {
        private var remaining = maxBytes

        override fun read(): Int {
            val byte = super.read()
            if (byte != -1 && remaining-- == 0) throw BackupException.MalformedBackup()
            return byte
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val count = super.read(buffer, offset, if (length <= remaining) length else remaining + 1)
            if (count > remaining) throw BackupException.MalformedBackup()
            if (count > 0) remaining -= count
            return count
        }
    }
    return InputStreamReader(bounded, Charsets.UTF_8.newDecoder()).buffered().use { it.readText() }
}

internal sealed interface BackupScreen {
    data object Idle : BackupScreen
    data object ExportOptions : BackupScreen
    data object PickExport : BackupScreen
    data object PickImport : BackupScreen
    data object AwaitExport : BackupScreen
    data object AwaitImport : BackupScreen
    data class Working(@get:StringRes val message: Int) : BackupScreen
    class Result(val report: RestoreReport, val retryPlan: BackupRestorePlan?) : BackupScreen
    data class Unlock(val file: BackupImportFile, val checking: Boolean = false, val incorrect: Boolean = false) : BackupScreen
    data class Preview(
        val backup: PreparedBackup,
        val options: RestoreOptions = RestoreOptions(),
        val plan: BackupRestorePlan? = null,
        val loadingPlan: Boolean = false,
        val progress: RestoreReport? = null,
        val confirmationRequired: Boolean = false,
    ) : BackupScreen
}

internal class BackupNotice(@get:StringRes val message: Int)

/** The picker and document access belong to this Activity. Only prepared restores survive its removal. */
internal class BackupRestoreViewModel(
    private val coordinator: BackupRestoreCoordinator,
    private val documents: BackupDocuments,
    private val session: BackupRestoreSession = BackupRestoreSession(),
    refresh: suspend (BackupRestoreResult) -> Unit,
) : ViewModel() {
    private val _screen = session.screen
    val screen = _screen.asStateFlow()
    val notice = session.notice.asStateFlow()
    private var pendingExport: String? = null
    private val hostScope = viewModelScope

    init {
        session.attach(hostScope, refresh)
    }

    override fun onCleared() {
        session.detach(hostScope)
    }

    fun showExportOptions() {
        if (screen.value == BackupScreen.Idle) _screen.value = BackupScreen.ExportOptions
    }

    fun showImportPicker() {
        if (screen.value == BackupScreen.Idle) _screen.value = BackupScreen.PickImport
    }

    fun dismiss() {
        when (val current = screen.value) {
            BackupScreen.ExportOptions, is BackupScreen.Preview, is BackupScreen.Result -> session.close()
            is BackupScreen.Unlock -> if (!current.checking) _screen.value = BackupScreen.Idle
            else -> Unit
        }
    }

    fun prepareExport(options: BackupExportOptions, passphrase: CharArray) {
        if (screen.value != BackupScreen.ExportOptions) {
            passphrase.fill('\u0000')
            return
        }
        _screen.value = BackupScreen.Working(R.string.backup_preparing)
        session.runOperation(viewModelScope, R.string.backup_export_failed) {
            try {
                pendingExport = coordinator.export(options, passphrase)
            } finally {
                passphrase.fill('\u0000')
            }
            _screen.value = BackupScreen.PickExport
        }
    }

    fun pickerLaunched() {
        when (screen.value) {
            BackupScreen.PickExport -> _screen.value = BackupScreen.AwaitExport
            BackupScreen.PickImport -> _screen.value = BackupScreen.AwaitImport
            else -> Unit
        }
    }

    fun pickerUnavailable() {
        pendingExport = null
        session.finish(R.string.backup_picker_unavailable)
    }

    fun exportDocument(uri: Uri?) {
        if (screen.value != BackupScreen.AwaitExport) return
        val backup = checkNotNull(pendingExport)
        pendingExport = null
        if (uri == null) {
            _screen.value = BackupScreen.Idle
            return
        }
        _screen.value = BackupScreen.Working(R.string.backup_writing)
        session.runOperation(viewModelScope, R.string.backup_export_failed) {
            documents.write(uri, backup)
            session.finish(R.string.backup_export_complete)
        }
    }

    fun importDocument(uri: Uri?) {
        if (screen.value != BackupScreen.AwaitImport) return
        if (uri == null) {
            _screen.value = BackupScreen.Idle
            return
        }
        _screen.value = BackupScreen.Working(R.string.backup_reading)
        session.runOperation(viewModelScope, R.string.backup_read_failed) {
            val file = coordinator.inspect(documents.read(uri))
            if (file.info.encrypted) {
                _screen.value = BackupScreen.Unlock(file)
            } else {
                val prepared = coordinator.preview(file)
                val options = RestoreOptions()
                val plan = coordinator.plan(prepared, options)
                _screen.value = BackupScreen.Preview(prepared, options, plan)
            }
        }
    }

    fun unlock(passphrase: CharArray) {
        val current = screen.value as? BackupScreen.Unlock
        if (current == null || current.checking || passphrase.isEmpty()) {
            passphrase.fill('\u0000')
            return
        }
        _screen.value = current.copy(checking = true, incorrect = false)
        session.runOperation(viewModelScope, R.string.backup_read_failed) {
            val prepared = try {
                coordinator.preview(current.file, passphrase)
            } catch (_: BackupException.WrongPassphraseOrTampered) {
                _screen.value = current.copy(incorrect = true)
                return@runOperation
            } finally {
                passphrase.fill('\u0000')
            }
            val options = RestoreOptions()
            val plan = coordinator.plan(prepared, options)
            _screen.value = BackupScreen.Preview(prepared, options, plan)
        }
    }

    fun selectRestoreMode(mode: RestoreMode) {
        val current = screen.value as? BackupScreen.Preview ?: return
        if (current.progress != null || mode == current.options.mode) return
        val next = RestoreOptions(
            mode = mode,
            applySettings = current.backup.summary.includesSettings && mode == RestoreMode.REPLACE,
        )
        session.refreshPreviewPlan(coordinator, current, next)
    }

    fun setApplySettings(enabled: Boolean) {
        val current = screen.value as? BackupScreen.Preview ?: return
        if (current.progress != null || !current.backup.summary.includesSettings) return
        val next = current.options.copy(applySettings = enabled)
        if (next == current.options) return
        session.refreshPreviewPlan(coordinator, current, next)
    }

    fun confirmPreview() {
        val current = screen.value as? BackupScreen.Preview ?: return
        session.restore(coordinator, current.plan ?: return, current.progress)
    }

    fun retry() {
        val current = screen.value as? BackupScreen.Result ?: return
        session.restore(coordinator, current.retryPlan ?: return, current.report)
    }

    fun acknowledge(notice: BackupNotice) {
        session.notice.compareAndSet(notice, null)
    }
}

/** Main-thread, in-memory state. Publication targets only hosts still open after persistence. */
internal class BackupRestoreSession {
    val screen = MutableStateFlow<BackupScreen>(BackupScreen.Idle)
    val notice = MutableStateFlow<BackupNotice?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hosts = mutableMapOf<CoroutineScope, suspend (BackupRestoreResult) -> Unit>()
    private var planJob: Job? = null
    private var restoreJob: Job? = null

    fun attach(host: CoroutineScope, refresh: suspend (BackupRestoreResult) -> Unit) {
        hosts[host] = refresh
    }

    fun detach(host: CoroutineScope) {
        hosts.remove(host)
        if (hosts.isNotEmpty() || restoreJob?.isActive == true) return
        when (screen.value) {
            is BackupScreen.Preview, is BackupScreen.Result -> Unit
            else -> close()
        }
    }

    fun close() {
        planJob?.cancel()
        planJob = null
        restoreJob = null
        screen.value = BackupScreen.Idle
    }

    private suspend fun refresh(result: BackupRestoreResult) {
        // A host created after persistence bootstraps from storage. Clearing an old one cancels only its refresh.
        var failure: Exception? = null
        for ((host, publish) in hosts.toMap()) {
            try {
                host.async { publish(result) }.await()
            } catch (e: Exception) {
                if (host.isActive) failure = e
            }
        }
        failure?.let { throw it }
    }

    fun restore(coordinator: BackupRestoreCoordinator, approved: BackupRestorePlan, previous: RestoreReport?) {
        planJob?.cancel()
        screen.value = BackupScreen.Working(R.string.backup_restoring)
        restoreJob = runOperation(scope, R.string.backup_restore_failed) {
            val run = coordinator.restore(approved, previous, ::refresh)
            screen.value = if (run.needsConfirmation) {
                BackupScreen.Preview(
                    backup = run.plan.backup,
                    options = run.plan.options,
                    plan = run.plan,
                    confirmationRequired = true,
                    progress = run.report.takeIf { previous != null || it.outcomes.values.any { outcome -> outcome.confirmed } },
                )
            } else BackupScreen.Result(run.report, run.plan.takeUnless { run.report.complete })
        }
    }

    fun refreshPreviewPlan(coordinator: BackupRestoreCoordinator, current: BackupScreen.Preview, nextOptions: RestoreOptions) {
        val backup = current.backup
        planJob?.cancel()
        screen.value = current.copy(
            options = nextOptions,
            plan = null,
            loadingPlan = true,
            confirmationRequired = false,
        )
        planJob = scope.launch {
            val computed = try {
                coordinator.plan(backup, nextOptions)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val stillCurrent = screen.value as? BackupScreen.Preview ?: return@launch
                if (stillCurrent.backup === backup && stillCurrent.options == nextOptions) {
                    screen.value = stillCurrent.copy(loadingPlan = false)
                    notice.value = BackupNotice(R.string.backup_read_failed)
                }
                return@launch
            }
            val stillCurrent = screen.value as? BackupScreen.Preview ?: return@launch
            if (stillCurrent.backup === backup && stillCurrent.options == nextOptions) {
                screen.value = stillCurrent.copy(plan = computed, loadingPlan = false)
            }
        }
    }

    fun runOperation(scope: CoroutineScope, @StringRes failure: Int, action: suspend () -> Unit): Job =
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: BackupException.UnsupportedSchemaVersion) {
                finish(R.string.backup_unsupported_version)
            } catch (_: BackupException.MalformedBackup) {
                finish(R.string.backup_invalid_file)
            } catch (_: CharacterCodingException) {
                finish(R.string.backup_invalid_file)
            } catch (_: BackupException.PassphraseRequiredForAccounts) {
                finish(if (failure == R.string.backup_read_failed) R.string.backup_invalid_file else failure)
            } catch (_: Exception) {
                finish(failure)
            }
        }

    fun finish(@StringRes message: Int) {
        screen.value = BackupScreen.Idle
        notice.value = BackupNotice(message)
    }
}
