package net.exyz.app.ui.account

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.R
import net.exyz.app.data.BackupException
import net.exyz.app.data.BackupExportOptions
import net.exyz.app.data.BackupImportFile
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.BackupRestoreResult
import net.exyz.app.data.PreparedBackup
import net.exyz.app.data.RestoreOptions
import net.exyz.app.data.RestoreReport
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
    data class Result(val report: RestoreReport) : BackupScreen
    data class Unlock(val file: BackupImportFile, val checking: Boolean = false, val incorrect: Boolean = false) : BackupScreen
    data class Preview(val backup: PreparedBackup) : BackupScreen
}

internal class BackupNotice(@get:StringRes val message: Int)

/** Owns transient backup data during picker launches and configuration changes. */
internal class BackupRestoreViewModel(
    private val coordinator: BackupRestoreCoordinator,
    private val documents: BackupDocuments,
    private val refresh: (BackupRestoreResult) -> Unit,
) : ViewModel() {
    private val _screen = MutableStateFlow<BackupScreen>(BackupScreen.Idle)
    val screen = _screen.asStateFlow()
    private val _notice = MutableStateFlow<BackupNotice?>(null)
    val notice = _notice.asStateFlow()
    private var pendingExport: String? = null

    fun showExportOptions() {
        if (screen.value == BackupScreen.Idle) _screen.value = BackupScreen.ExportOptions
    }

    fun showImportPicker() {
        if (screen.value == BackupScreen.Idle) _screen.value = BackupScreen.PickImport
    }

    fun dismiss() {
        when (val current = screen.value) {
            BackupScreen.ExportOptions, is BackupScreen.Preview, is BackupScreen.Result -> _screen.value = BackupScreen.Idle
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
        runOperation(R.string.backup_export_failed) {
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
        finish(R.string.backup_picker_unavailable)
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
        runOperation(R.string.backup_export_failed) {
            documents.write(uri, backup)
            finish(R.string.backup_export_complete)
        }
    }

    fun importDocument(uri: Uri?) {
        if (screen.value != BackupScreen.AwaitImport) return
        if (uri == null) {
            _screen.value = BackupScreen.Idle
            return
        }
        _screen.value = BackupScreen.Working(R.string.backup_reading)
        runOperation(R.string.backup_read_failed) {
            val file = coordinator.inspect(documents.read(uri))
            _screen.value = if (file.info.encrypted) BackupScreen.Unlock(file)
            else BackupScreen.Preview(coordinator.preview(file))
        }
    }

    fun unlock(passphrase: CharArray) {
        val current = screen.value as? BackupScreen.Unlock
        if (current == null || current.checking || passphrase.isEmpty()) {
            passphrase.fill('\u0000')
            return
        }
        _screen.value = current.copy(checking = true, incorrect = false)
        runOperation(R.string.backup_read_failed) {
            try {
                _screen.value = BackupScreen.Preview(coordinator.preview(current.file, passphrase))
            } catch (_: BackupException.WrongPassphraseOrTampered) {
                _screen.value = current.copy(incorrect = true)
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun restore(options: RestoreOptions) {
        val current = screen.value as? BackupScreen.Preview ?: return
        _screen.value = BackupScreen.Working(R.string.backup_restoring)
        runOperation(R.string.backup_restore_failed) {
            _screen.value = BackupScreen.Result(coordinator.restore(current.backup, options, refresh))
        }
    }

    fun acknowledge(notice: BackupNotice) {
        _notice.compareAndSet(notice, null)
    }

    private fun runOperation(@StringRes failure: Int, action: suspend () -> Unit) {
        viewModelScope.launch {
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
    }

    private fun finish(@StringRes message: Int) {
        _screen.value = BackupScreen.Idle
        _notice.value = BackupNotice(message)
    }
}
