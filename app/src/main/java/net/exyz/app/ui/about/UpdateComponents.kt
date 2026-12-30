package net.exyz.app.ui.about

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import net.exyz.app.R
import net.exyz.app.data.AppRelease
import net.exyz.app.data.PROJECT_URL
import net.exyz.app.data.ReleaseNoteBlock
import net.exyz.app.data.ReleaseNoteSpan
import net.exyz.app.data.ReleaseNotesParser
import net.exyz.app.state.UpdateFailureReason
import net.exyz.app.state.UpdateSaveStep
import net.exyz.app.state.UpdateStatus
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.appFullShape
import java.text.DateFormat
import java.time.Instant
import java.util.Date

private const val RELEASES_LATEST_PAGE_URL = "$PROJECT_URL/releases/latest"

private enum class UpdatePhase {
    Idle,
    Checking,
    Current,
    NoRelease,
    Available,
    Downloading,
    Verifying,
    PermissionRequired,
    PermissionDenied,
    ReadyToInstall,
    FailedNetwork,
    FailedRateLimited,
    FailedInvalidRelease,
    FailedInsufficientStorage,
    FailedPackageMissing,
    FailedMetadataRequired,
    FailedIntegrity,
    FailedSave,
    FailedPermission,
    FailedInstaller,
}

private fun UpdateStatus.phase(): UpdatePhase = when (this) {
    UpdateStatus.Idle -> UpdatePhase.Idle
    UpdateStatus.Checking -> UpdatePhase.Checking
    UpdateStatus.Current -> UpdatePhase.Current
    UpdateStatus.NoRelease -> UpdatePhase.NoRelease
    is UpdateStatus.Available -> UpdatePhase.Available
    is UpdateStatus.Downloading -> UpdatePhase.Downloading
    is UpdateStatus.Verifying -> UpdatePhase.Verifying
    is UpdateStatus.PermissionRequired -> UpdatePhase.PermissionRequired
    is UpdateStatus.ReadyToInstall -> UpdatePhase.ReadyToInstall
    is UpdateStatus.Failed -> when (reason) {
        UpdateFailureReason.Network -> UpdatePhase.FailedNetwork
        is UpdateFailureReason.RateLimited -> UpdatePhase.FailedRateLimited
        is UpdateFailureReason.InvalidRelease -> UpdatePhase.FailedInvalidRelease
        is UpdateFailureReason.InsufficientStorage -> UpdatePhase.FailedInsufficientStorage
        UpdateFailureReason.PackageMissing -> UpdatePhase.FailedPackageMissing
        UpdateFailureReason.MetadataRequired -> UpdatePhase.FailedMetadataRequired
        UpdateFailureReason.IntegrityMismatch -> UpdatePhase.FailedIntegrity
        is UpdateFailureReason.SaveFailed -> UpdatePhase.FailedSave
        UpdateFailureReason.InstallPermissionUnavailable -> UpdatePhase.FailedPermission
        UpdateFailureReason.InstallerLaunchFailed -> UpdatePhase.FailedInstaller
    }
}

private fun UpdateStatus.fallbackBrowserUrl(): String = when (this) {
    is UpdateStatus.Available -> release.pageUrl
    is UpdateStatus.Downloading -> release.pageUrl
    is UpdateStatus.Verifying -> release.pageUrl
    is UpdateStatus.PermissionRequired -> release.pageUrl
    is UpdateStatus.ReadyToInstall -> release.pageUrl
    is UpdateStatus.Failed -> release?.pageUrl ?: RELEASES_LATEST_PAGE_URL
    else -> RELEASES_LATEST_PAGE_URL
}

/** Shared update status and action section reused by AboutScreen and the startup update sheet. */
@Composable
internal fun UpdateStatusSection(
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
    modifier: Modifier = Modifier,
    onSkipVersion: ((String) -> Unit)? = null,
    onLater: (() -> Unit)? = null,
    @StringRes downloadLabelRes: Int = R.string.update_download_and_install,
    showCheckOnAvailable: Boolean = true,
) {
    val context = LocalContext.current
    var nowMillis by remember(rateLimitResetAtMillis) { mutableLongStateOf(System.currentTimeMillis()) }
    val activeBackoffUntil = rateLimitResetAtMillis?.takeIf { nowMillis < it }
        ?: (status as? UpdateStatus.Failed)
            ?.let { it.reason as? UpdateFailureReason.RateLimited }
            ?.retryAtMillis
            ?.takeIf { nowMillis < it }

    LaunchedEffect(activeBackoffUntil) {
        if (activeBackoffUntil != null) {
            val remaining = (activeBackoffUntil - System.currentTimeMillis()).coerceAtLeast(0L)
            if (remaining > 0L) delay(remaining)
            nowMillis = System.currentTimeMillis()
        }
    }

    val phase = if (status is UpdateStatus.PermissionRequired && permissionDenied) UpdatePhase.PermissionDenied else status.phase()
    val browserUrl = status.fallbackBrowserUrl()
    val release = status.releaseOrNull()

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Phase-only polite live region: never includes changing byte counts or percentages.
        PhaseAnnouncement(phase = phase, status = status, context = context)

        if (release != null) {
            UpdateDetailContent(
                release = release,
                notesScrollable = status is UpdateStatus.Available,
            )
        }

        when (status) {
            UpdateStatus.Idle, UpdateStatus.Current, UpdateStatus.NoRelease -> {
                CheckButton(
                    checking = false,
                    enabled = activeBackoffUntil == null,
                    onClick = onCheck,
                )
                if (lastCheckedAtMillis != null && (status == UpdateStatus.Idle || status == UpdateStatus.Current)) {
                    Text(
                        text = stringResource(R.string.update_last_checked, formatDateTime(lastCheckedAtMillis)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                if (activeBackoffUntil != null) {
                    Text(
                        text = stringResource(R.string.update_error_rate_limited, formatTime(activeBackoffUntil)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            UpdateStatus.Checking -> {
                CheckButton(checking = true, enabled = false, onClick = onCheck)
            }

            is UpdateStatus.Available -> {
                UpdateActionRow {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = appFullShape(),
                    ) {
                        Text(stringResource(downloadLabelRes))
                    }
                    if (onSkipVersion != null) {
                        TextButton(
                            onClick = { onSkipVersion(status.release.tag) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_skip_version))
                        }
                    }
                    if (onLater != null) {
                        TextButton(
                            onClick = onLater,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_later))
                        }
                    }
                }
                if (showCheckOnAvailable) {
                    CheckTextButton(enabled = activeBackoffUntil == null, onClick = onCheck)
                }
            }

            is UpdateStatus.Downloading -> {
                DownloadProgressBlock(
                    bytesRead = status.bytesRead,
                    totalBytes = status.totalBytes,
                    context = context,
                )
                OutlinedButton(
                    onClick = onCancelDownload,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }

            is UpdateStatus.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is UpdateStatus.PermissionRequired -> {
                if (!permissionDenied) {
                    Text(
                        text = stringResource(R.string.update_permission_required_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                UpdateActionRow {
                    Button(
                        onClick = onOpenPermissionSettings,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = appFullShape(),
                    ) {
                        Text(stringResource(R.string.update_open_settings))
                    }
                    CheckTextButton(enabled = activeBackoffUntil == null, onClick = onCheck)
                    if (onLater != null) {
                        TextButton(
                            onClick = onLater,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_later))
                        }
                    }
                }
            }

            is UpdateStatus.ReadyToInstall -> {
                UpdateActionRow {
                    Button(
                        onClick = onInstallReady,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = appFullShape(),
                    ) {
                        Text(stringResource(R.string.update_install_now))
                    }
                    CheckTextButton(enabled = activeBackoffUntil == null, onClick = onCheck)
                    if (onLater != null) {
                        TextButton(
                            onClick = onLater,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_later))
                        }
                    }
                }
            }

            is UpdateStatus.Failed -> {
                val needsCheck = status.reason is UpdateFailureReason.MetadataRequired ||
                    (status.reason as? UpdateFailureReason.SaveFailed)?.requiresCheck == true
                if (needsCheck && activeBackoffUntil != null) {
                    Text(
                        text = stringResource(R.string.update_error_rate_limited, formatTime(activeBackoffUntil)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
                FailedActions(
                    reason = status.reason,
                    activeBackoffUntil = activeBackoffUntil,
                    hasVerifiedApk = status.release != null && status.apkFile != null,
                    downloadLabelRes = downloadLabelRes,
                    onCheck = onCheck,
                    onRetry = onRetry,
                    onInstallReady = onInstallReady,
                    onOpenPermissionSettings = onOpenPermissionSettings,
                )
            }
        }

        // Always-available browser fallback across every state.
        TextButton(
            onClick = { onOpenBrowser(browserUrl) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.update_open_in_browser))
        }
    }
}

/** Reusable release metadata and localized safe-rendered release notes for About and startup sheet. */
@Composable
internal fun UpdateDetailContent(
    release: AppRelease,
    modifier: Modifier = Modifier,
    notesScrollable: Boolean = true,
) {
    val context = LocalContext.current
    val sizeText = remember(release.asset.sizeBytes) {
        Formatter.formatFileSize(context, release.asset.sizeBytes)
    }
    val dateText = remember(release.publishedAt) {
        formatIsoDate(release.publishedAt)
    }
    val title = release.name?.takeIf { it.isNotBlank() } ?: release.tag
    val showTagInMeta = title != release.tag
    val metaLine = when {
        dateText != null && showTagInMeta -> stringResource(
            R.string.update_release_meta_with_tag,
            release.tag,
            sizeText,
            dateText,
        )
        dateText != null -> stringResource(R.string.update_release_meta, sizeText, dateText)
        showTagInMeta -> stringResource(R.string.update_download_size_with_tag, release.tag, sizeText)
        else -> stringResource(R.string.update_download_size, sizeText)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = metaLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (notesScrollable) {
                            Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        },
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.update_notes_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                UpdateReleaseNotes(release.body)
            }
        }
    }
}

@Composable
internal fun UpdateReleaseNotes(
    body: String?,
    modifier: Modifier = Modifier,
) {
    val config = LocalConfiguration.current
    val preferChinese = remember(config) {
        val locale = if (config.locales.isEmpty) null else config.locales[0]
        locale?.language == "zh"
    }
    val parsed = remember(body, preferChinese) {
        ReleaseNotesParser.parse(body, preferChinese)
    }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest

    if (parsed.isEmpty) {
        Text(
            text = stringResource(R.string.update_notes_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (block in parsed.blocks) {
            val annotated = remember(block.spans, codeBackground) {
                buildNoteAnnotatedString(block.spans, codeBackground)
            }
            when (block) {
                is ReleaseNoteBlock.Paragraph -> Text(
                    text = annotated,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                is ReleaseNoteBlock.Bullet -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = annotated,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhaseAnnouncement(
    phase: UpdatePhase,
    status: UpdateStatus,
    context: Context,
) {
    val text = when (phase) {
        UpdatePhase.Idle -> return
        UpdatePhase.Checking -> stringResource(R.string.update_checking)
        UpdatePhase.Current -> stringResource(R.string.update_current)
        UpdatePhase.NoRelease -> stringResource(R.string.update_no_release)
        UpdatePhase.Available -> {
            val tag = (status as? UpdateStatus.Available)?.release?.tag.orEmpty()
            stringResource(R.string.update_available, tag)
        }
        UpdatePhase.Downloading -> stringResource(R.string.update_downloading)
        UpdatePhase.Verifying -> stringResource(R.string.update_verifying)
        UpdatePhase.PermissionRequired -> stringResource(R.string.update_permission_required_title)
        UpdatePhase.PermissionDenied -> stringResource(R.string.update_permission_denied)
        UpdatePhase.ReadyToInstall -> stringResource(R.string.update_ready_to_install)
        UpdatePhase.FailedNetwork -> stringResource(R.string.update_error_network)
        UpdatePhase.FailedRateLimited -> {
            val resetAt = ((status as? UpdateStatus.Failed)?.reason as? UpdateFailureReason.RateLimited)
                ?.retryAtMillis ?: System.currentTimeMillis()
            stringResource(R.string.update_error_rate_limited, formatTime(resetAt))
        }
        UpdatePhase.FailedInvalidRelease -> stringResource(R.string.update_error_invalid_release)
        UpdatePhase.FailedInsufficientStorage -> {
            val storage = (status as? UpdateStatus.Failed)?.reason as? UpdateFailureReason.InsufficientStorage
            if (storage != null) {
                stringResource(
                    R.string.update_error_storage,
                    Formatter.formatFileSize(context, storage.requiredBytes),
                    Formatter.formatFileSize(context, storage.availableBytes),
                )
            } else {
                stringResource(R.string.update_error_network)
            }
        }
        UpdatePhase.FailedPackageMissing -> stringResource(R.string.update_package_missing)
        UpdatePhase.FailedMetadataRequired -> stringResource(R.string.update_metadata_required)
        UpdatePhase.FailedIntegrity -> stringResource(R.string.update_error_integrity)
        UpdatePhase.FailedSave -> {
            val reason = (status as UpdateStatus.Failed).reason as UpdateFailureReason.SaveFailed
            stringResource(
                when (reason.step) {
                    UpdateSaveStep.ReleaseSnapshot -> R.string.update_error_save_snapshot
                    UpdateSaveStep.PendingInstall -> R.string.update_error_save_pending
                    UpdateSaveStep.PermissionMarker -> R.string.update_error_save_permission
                    UpdateSaveStep.PermissionClaim -> R.string.update_error_save_claim
                },
            )
        }
        UpdatePhase.FailedPermission -> stringResource(R.string.update_error_permission)
        UpdatePhase.FailedInstaller -> stringResource(R.string.update_error_installer)
    }

    val isError = status is UpdateStatus.Failed

    val color = when {
        isError -> MaterialTheme.colorScheme.error
        phase == UpdatePhase.Available || phase == UpdatePhase.ReadyToInstall -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val style = if (phase == UpdatePhase.Available || phase == UpdatePhase.PermissionRequired) {
        MaterialTheme.typography.titleMedium
    } else {
        MaterialTheme.typography.bodyMedium
    }

    Text(
        text = text,
        color = color,
        style = style,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun DownloadProgressBlock(
    bytesRead: Long,
    totalBytes: Long,
    context: Context,
) {
    val safeTotal = totalBytes.coerceAtLeast(1L)
    val clampedRead = bytesRead.coerceIn(0L, safeTotal)
    val fraction = (clampedRead.toDouble() / safeTotal.toDouble()).toFloat().coerceIn(0f, 1f)
    val percent = (fraction * 100f).toInt().coerceIn(0, 100)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(
                R.string.update_download_progress,
                Formatter.formatFileSize(context, clampedRead),
                Formatter.formatFileSize(context, safeTotal),
                percent,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FailedActions(
    reason: UpdateFailureReason,
    activeBackoffUntil: Long?,
    hasVerifiedApk: Boolean,
    @StringRes downloadLabelRes: Int,
    onCheck: () -> Unit,
    onRetry: () -> Unit,
    onInstallReady: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
) {
    UpdateActionRow {
        when (reason) {
            is UpdateFailureReason.RateLimited -> {
                CheckButton(
                    checking = false,
                    enabled = activeBackoffUntil == null,
                    onClick = onCheck,
                )
            }
            is UpdateFailureReason.InvalidRelease -> {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(downloadLabelRes))
                }
                CheckTextButton(enabled = activeBackoffUntil == null, onClick = onCheck)
            }
            is UpdateFailureReason.InstallPermissionUnavailable -> {
                Button(
                    onClick = if (hasVerifiedApk) onOpenPermissionSettings else onRetry,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(R.string.update_open_settings))
                }
            }
            is UpdateFailureReason.InstallerLaunchFailed -> {
                Button(
                    onClick = if (hasVerifiedApk) onInstallReady else onRetry,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(R.string.update_install_now))
                }
            }
            is UpdateFailureReason.MetadataRequired -> {
                CheckButton(
                    checking = false,
                    enabled = activeBackoffUntil == null,
                    onClick = onCheck,
                )
            }
            is UpdateFailureReason.PackageMissing,
            is UpdateFailureReason.IntegrityMismatch -> {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(R.string.update_download_again))
                }
            }
            is UpdateFailureReason.SaveFailed,
            is UpdateFailureReason.Network,
            is UpdateFailureReason.InsufficientStorage -> {
                Button(
                    onClick = onRetry,
                    enabled = reason !is UpdateFailureReason.SaveFailed || !reason.requiresCheck || activeBackoffUntil == null,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) {
                    Text(stringResource(if (reason is UpdateFailureReason.SaveFailed) R.string.update_retry_save else R.string.retry))
                }
            }
        }
    }
}

@Composable
private fun CheckButton(
    checking: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = appFullShape(),
    ) {
        if (checking) {
            ExpressiveLoadingIndicator(Modifier.size(18.dp), color = LocalContentColor.current)
        } else {
            Icon(Icons.Default.Refresh, contentDescription = null)
        }
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (checking) R.string.update_checking else R.string.update_check))
    }
}

@Composable
private fun CheckTextButton(enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.update_check))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateActionRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

private fun UpdateStatus.releaseOrNull(): AppRelease? = when (this) {
    is UpdateStatus.Available -> release
    is UpdateStatus.Downloading -> release
    is UpdateStatus.Verifying -> release
    is UpdateStatus.PermissionRequired -> release
    is UpdateStatus.ReadyToInstall -> release
    is UpdateStatus.Failed -> release
    else -> null
}

private fun buildNoteAnnotatedString(
    spans: List<ReleaseNoteSpan>,
    codeBackground: androidx.compose.ui.graphics.Color,
): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        when (span) {
            is ReleaseNoteSpan.Text -> append(span.text)
            is ReleaseNoteSpan.Bold -> {
                val start = length
                append(span.text)
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
            }
            is ReleaseNoteSpan.Code -> {
                val start = length
                append(span.text)
                addStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground,
                    ),
                    start,
                    length,
                )
            }
        }
    }
}

private fun formatDateTime(epochMillis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

private fun formatTime(epochMillis: Long): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMillis))

private fun formatIsoDate(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    return runCatching {
        val instant = Instant.parse(iso.trim())
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(instant))
    }.getOrNull()
}
