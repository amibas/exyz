package net.exyz.app.ui.account

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import net.exyz.app.R
import net.exyz.app.data.BackupExportOptions
import net.exyz.app.ui.components.OperationIndicator

@Composable
internal fun BackupSettingsSection(flow: BackupRestoreViewModel) {
    val screen by flow.screen.collectAsStateWithLifecycle()
    Text(
        stringResource(R.string.backup_restore_title),
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    for ((label, action) in listOf(
        R.string.backup_export to flow::showExportOptions,
        R.string.backup_import to flow::showImportPicker,
    )) {
        val enabled = screen == BackupScreen.Idle
        ListItem(
            content = { Text(stringResource(label)) },
            modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action),
        )
    }
}

@Composable
internal fun BackupRestoreHost(flow: BackupRestoreViewModel) {
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), flow::exportDocument)
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), flow::importDocument)
    BackupRestoreDialogs(
        flow,
        chooseDocument = { createDocument.launch("exyz-backup-${LocalDate.now()}.json") },
        openDocument = { openDocument.launch(arrayOf("application/json", "*/*")) },
    )
}

@Composable
internal fun BackupRestoreDialogs(flow: BackupRestoreViewModel, chooseDocument: () -> Unit, openDocument: () -> Unit) {
    val screen by flow.screen.collectAsStateWithLifecycle()
    when (val current = screen) {
        is BackupScreen.Result -> RestoreResultDialog(current.report, flow::retry, flow::dismiss)
        BackupScreen.ExportOptions -> ExportBackupDialog(flow::dismiss, flow::prepareExport)
        is BackupScreen.Unlock -> UnlockBackupDialog(current, flow::dismiss, flow::unlock)
        is BackupScreen.Preview -> RestoreBackupPreviewDialog(
            screen = current,
            selectMode = flow::selectRestoreMode,
            setApplySettings = flow::setApplySettings,
            dismiss = flow::dismiss,
            confirmRestore = flow::confirmPreview,
        )
        is BackupScreen.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(current.message), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
            text = { OperationIndicator(busy = true, size = 24.dp) },
            confirmButton = {},
        )
        else -> Unit
    }
    LaunchedEffect(screen) {
        val launch = when (screen) {
            BackupScreen.PickExport -> chooseDocument
            BackupScreen.PickImport -> openDocument
            else -> return@LaunchedEffect
        }
        flow.pickerLaunched()
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            flow.pickerUnavailable()
        }
    }
}

@Composable
internal fun BackupRestoreFeedback(flow: BackupRestoreViewModel, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    val notice by flow.notice.collectAsStateWithLifecycle()
    val current = notice
    if (current != null) {
        val message = stringResource(current.message)
        LaunchedEffect(current, message) {
            host.showSnackbar(message)
            flow.acknowledge(current)
        }
    }
    SnackbarHost(host, modifier.navigationBarsPadding())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportBackupDialog(dismiss: () -> Unit, confirm: (BackupExportOptions, CharArray) -> Unit) {
    var options by remember { mutableStateOf(BackupExportOptions()) }
    val password = remember { TextFieldState() }
    val confirmation = remember { TextFieldState() }
    val mismatch = !password.text.contentEquals(confirmation.text)
    val missing = options.includeAccounts && password.text.isEmpty()
    val passwordHint = when {
        missing -> R.string.backup_required_passphrase
        !options.includeAccounts -> R.string.backup_optional_passphrase
        else -> null
    }
    val cancel = {
        password.clearText()
        confirmation.clearText()
        dismiss()
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.backup_export)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupSwitch(R.string.backup_include_history, options.includeHistory) {
                    options = options.copy(includeHistory = it)
                }
                BackupSwitch(R.string.backup_include_accounts, options.includeAccounts) {
                    options = options.copy(includeAccounts = it)
                }
                OutlinedSecureTextField(
                    state = password,
                    modifier = Modifier.fillMaxWidth().testTag("backup_password"),
                    label = { Text(stringResource(R.string.backup_passphrase)) },
                    isError = missing,
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    supportingText = if (passwordHint != null) {
                        @Composable { Text(stringResource(passwordHint)) }
                    } else null,
                )
                OutlinedSecureTextField(
                    state = confirmation,
                    modifier = Modifier.fillMaxWidth().testTag("backup_confirmation"),
                    label = { Text(stringResource(R.string.backup_confirm_passphrase)) },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    isError = confirmation.text.isNotEmpty() && mismatch,
                    supportingText = if (confirmation.text.isNotEmpty() && mismatch) {
                        @Composable { Text(stringResource(R.string.backup_mismatched_passphrase)) }
                    } else null,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !missing && !mismatch, onClick = {
                val passphrase = password.takePassphrase()
                confirmation.clearText()
                confirm(options, passphrase)
            }) { Text(stringResource(R.string.backup_choose_location)) }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun BackupSwitch(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = change).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnlockBackupDialog(screen: BackupScreen.Unlock, dismiss: () -> Unit, unlock: (CharArray) -> Unit) {
    val password = remember { TextFieldState() }
    val cancel = {
        if (!screen.checking) {
            password.clearText()
            dismiss()
        }
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.backup_unlock)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedSecureTextField(
                    state = password,
                    modifier = Modifier.fillMaxWidth().testTag("backup_unlock_password"),
                    label = { Text(stringResource(R.string.backup_passphrase)) },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    enabled = !screen.checking,
                    isError = screen.incorrect,
                )
                if (screen.incorrect) {
                    Text(
                        stringResource(R.string.backup_unlock_failed),
                        Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            val checking = stringResource(R.string.backup_unlocking)
            val canUnlock = !screen.checking && password.text.isNotEmpty()
            // The passphrase is cleared on submission. Keep the focused button mounted for retry.
            TextButton(
                onClick = { if (!screen.checking && password.text.isNotEmpty()) unlock(password.takePassphrase()) },
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    if (!canUnlock) disabled()
                    if (screen.checking) {
                        stateDescription = checking
                        liveRegion = LiveRegionMode.Polite
                    }
                },
            ) {
                OperationIndicator(screen.checking, 18.dp, LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.backup_unlock_action),
                    color = if (canUnlock || screen.checking) LocalContentColor.current
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                )
            }
        },
        dismissButton = { TextButton(onClick = cancel, enabled = !screen.checking) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun TextFieldState.takePassphrase(): CharArray {
    val passphrase = CharArray(text.length) { text[it] }
    clearText()
    return passphrase
}
