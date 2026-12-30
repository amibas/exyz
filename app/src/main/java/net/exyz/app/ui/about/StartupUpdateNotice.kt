package net.exyz.app.ui.about

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.state.AppUpdateViewModel

@Composable
internal fun StartupUpdateNotice(
    updates: AppUpdateViewModel,
    isAbout: Boolean,
    snacks: SnackbarHostState,
    scope: CoroutineScope,
) {
    val startupNotice by updates.startupNotice.collectAsStateWithLifecycle()
    val updateStatus by updates.status.collectAsStateWithLifecycle()
    val lastCheckedAtMillis by updates.lastCheckedAtMillis.collectAsStateWithLifecycle()
    val rateLimitResetAtMillis by updates.rateLimitResetAtMillis.collectAsStateWithLifecycle()
    val permissionDenied by updates.permissionDenied.collectAsStateWithLifecycle()
    LaunchedEffect(startupNotice, isAbout) {
        if (startupNotice != null && isAbout) {
            updates.dismissStartupNotice()
        }
    }
    if (startupNotice == null || isAbout) return

    val context = LocalContext.current
    val downloadContinuesHint = stringResource(R.string.update_download_continues_in_about)
    StartupUpdateSheet(
        status = updateStatus,
        lastCheckedAtMillis = lastCheckedAtMillis,
        rateLimitResetAtMillis = rateLimitResetAtMillis,
        permissionDenied = permissionDenied,
        onCheck = updates::checkNow,
        onDownload = updates::startDownload,
        onCancelDownload = updates::cancelDownload,
        onInstallReady = updates::installReady,
        onOpenPermissionSettings = updates::openInstallPermissionSettings,
        onRetry = updates::retry,
        onOpenBrowser = context::openWeb,
        onSkipVersion = { tag ->
            updates.skipVersion(tag)
            if (isStartupSheetDismissedForSkip(startupNotice?.tag, tag)) updates.dismissStartupNotice()
        },
        onLater = updates::dismissStartupNotice,
        onDismiss = {
            val keepTransferHint = isActiveUpdateTransfer(updateStatus)
            updates.dismissStartupNotice()
            if (keepTransferHint) {
                scope.launch {
                    snacks.showSnackbar(
                        message = downloadContinuesHint,
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        },
    )
}
