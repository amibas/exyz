package net.exyz.app.ui.about

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.AppRelease
import net.exyz.app.state.UpdateStatus

internal fun isActiveUpdateTransfer(status: UpdateStatus): Boolean =
    status is UpdateStatus.Downloading || status is UpdateStatus.Verifying

internal fun startupUpdateSheetStatus(
    status: UpdateStatus,
    startupRelease: AppRelease,
): UpdateStatus = when (status) {
    is UpdateStatus.Available,
    is UpdateStatus.Downloading,
    is UpdateStatus.Verifying,
    is UpdateStatus.PermissionRequired,
    is UpdateStatus.ReadyToInstall,
    is UpdateStatus.Failed -> status
    else -> UpdateStatus.Available(startupRelease)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StartupUpdateSheet(
    status: UpdateStatus,
    lastCheckedAtMillis: Long?,
    rateLimitResetAtMillis: Long?,
    permissionDenied: Boolean,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReady: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onRetry: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onSkipVersion: (String) -> Unit,
    onLater: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        StartupUpdateSheetContent(
            status = status,
            lastCheckedAtMillis = lastCheckedAtMillis,
            rateLimitResetAtMillis = rateLimitResetAtMillis,
            permissionDenied = permissionDenied,
            onCheck = onCheck,
            onDownload = onDownload,
            onCancelDownload = onCancelDownload,
            onInstallReady = onInstallReady,
            onOpenPermissionSettings = onOpenPermissionSettings,
            onRetry = onRetry,
            onOpenBrowser = onOpenBrowser,
            onSkipVersion = onSkipVersion,
            onLater = onLater,
        )
    }
}

@Composable
internal fun StartupUpdateSheetContent(
    status: UpdateStatus,
    lastCheckedAtMillis: Long?,
    rateLimitResetAtMillis: Long?,
    permissionDenied: Boolean,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReady: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onRetry: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onSkipVersion: (String) -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(top = 8.dp, bottom = 24.dp)
            .testTag("startup_update_sheet"),
    ) {
        UpdateStatusSection(
            status = status,
            lastCheckedAtMillis = lastCheckedAtMillis,
            rateLimitResetAtMillis = rateLimitResetAtMillis,
            permissionDenied = permissionDenied,
            onCheck = onCheck,
            onDownload = onDownload,
            onCancelDownload = onCancelDownload,
            onInstallReady = onInstallReady,
            onOpenPermissionSettings = onOpenPermissionSettings,
            onRetry = onRetry,
            onOpenBrowser = onOpenBrowser,
            onSkipVersion = onSkipVersion,
            onLater = onLater,
            downloadLabelRes = R.string.update_now,
            showCheckOnAvailable = false,
        )
    }
}
