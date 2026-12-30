package net.exyz.app.ui.account

import android.icu.text.ListFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.BackupCategoryImpact
import net.exyz.app.data.BackupImpactStatus
import net.exyz.app.data.BackupSettingsRestorePlan
import net.exyz.app.data.BackupSiteRestorePlan
import net.exyz.app.data.RestoreCategory
import net.exyz.app.data.RestoreMode
import net.exyz.app.data.RestoreReport
import net.exyz.app.data.RestoreStatus
import net.exyz.app.data.RestoreTarget
import java.text.DateFormat
import java.util.Date

@Composable
internal fun RestoreBackupPreviewDialog(
    screen: BackupScreen.Preview,
    selectMode: (RestoreMode) -> Unit,
    setApplySettings: (Boolean) -> Unit,
    dismiss: () -> Unit,
    confirmRestore: () -> Unit,
) {
    val summary = screen.backup.summary
    val plan = screen.plan
    val progress = screen.progress
    val completedSettings = progress?.outcomes?.get(RestoreTarget(RestoreCategory.SETTINGS))?.takeIf { it.confirmed }
    val locale = LocalConfiguration.current.locales[0]
    val exportedAt = remember(summary.exportedAt, locale) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(summary.exportedAt))
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_restore_preview)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.backup_exported_at, exportedAt), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (summary.includesSettings) R.string.backup_settings_included else R.string.backup_settings_omitted))
                    Text(stringResource(if (summary.includesBrowsingHistory) R.string.backup_history_included else R.string.backup_history_omitted))
                    Text(stringResource(if (summary.includesAccounts) R.string.backup_accounts_included else R.string.backup_accounts_omitted))
                }
                if (summary.omittedSites.isNotEmpty() || summary.skippedSiteIds.isNotEmpty()) {
                    val formatter = remember(locale) { ListFormatter.getInstance(locale) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (summary.omittedSites.isNotEmpty()) {
                            Text(stringResource(R.string.backup_sites_omitted, formatter.format(summary.omittedSites.map { it.title })))
                        }
                        if (summary.skippedSiteIds.isNotEmpty()) {
                            Text(stringResource(R.string.backup_sites_skipped, formatter.format(summary.skippedSiteIds.sorted())))
                        }
                    }
                }
                if (screen.confirmationRequired) {
                    Text(
                        stringResource(R.string.backup_preview_changed_notice),
                        Modifier.testTag("backup_preview_changed_notice").semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (progress != null) {
                    Text(stringResource(R.string.backup_preview_resume_notice), style = MaterialTheme.typography.bodyMedium)
                }
                if (plan?.hasUnknownImpact == true) {
                    Text(
                        stringResource(R.string.backup_preview_unknown_notice),
                        Modifier.testTag("backup_preview_unknown_notice").semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Column(Modifier.selectableGroup()) {
                    RestoreModeChoice(
                        label = R.string.backup_merge,
                        description = R.string.backup_merge_description,
                        selected = screen.options.mode == RestoreMode.MERGE,
                        enabled = progress == null,
                    ) { selectMode(RestoreMode.MERGE) }
                    RestoreModeChoice(
                        label = R.string.backup_replace,
                        description = R.string.backup_replace_description,
                        selected = screen.options.mode == RestoreMode.REPLACE,
                        enabled = progress == null,
                    ) { selectMode(RestoreMode.REPLACE) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val settingsEnabled = summary.includesSettings && progress == null
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = screen.options.applySettings,
                            enabled = settingsEnabled,
                            role = Role.Checkbox,
                            onValueChange = setApplySettings,
                        ).padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = screen.options.applySettings, onCheckedChange = null, enabled = settingsEnabled)
                        Text(stringResource(R.string.backup_apply_settings))
                    }
                    if (completedSettings != null) {
                        OutcomeRow(RestoreCategory.SETTINGS, completedSettings)
                    } else if (plan != null) {
                        SettingsImpactLines(plan.settings)
                    }
                }
                if (screen.loadingPlan) {
                    Row(
                        Modifier.testTag("backup_preview_loading"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp))
                        Text(stringResource(R.string.backup_preview_loading), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (plan != null) {
                    val showSettingsPerSite = plan.settings.overall != BackupImpactStatus.OMITTED &&
                        plan.settings.overall != BackupImpactStatus.NOT_SELECTED
                    for ((site, sitePlan) in plan.sites) {
                        SiteImpactSection(
                            sitePlan = sitePlan,
                            targetsGuest = plan.basis.sites.getValue(site).targetScope == null,
                            includesAccounts = summary.includesAccounts,
                            showSettingsPerSite = showSettingsPerSite && completedSettings == null,
                            progress = progress,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !screen.loadingPlan && plan != null,
                onClick = confirmRestore,
            ) {
                Text(stringResource(R.string.backup_restore_action))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) {
                Text(stringResource(if (progress == null) R.string.cancel else R.string.close))
            }
        },
    )
}

@Composable
private fun SettingsImpactLines(settings: BackupSettingsRestorePlan) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val error = MaterialTheme.colorScheme.error
    when (settings.overall) {
        BackupImpactStatus.OMITTED -> Unit
        BackupImpactStatus.NOT_SELECTED ->
            Text(stringResource(R.string.backup_preview_settings_preserved), color = muted, style = MaterialTheme.typography.bodySmall)
        BackupImpactStatus.UNCHANGED ->
            Text(stringResource(R.string.backup_preview_settings_matching), color = muted, style = MaterialTheme.typography.bodySmall)
        BackupImpactStatus.CHANGE ->
            Text(stringResource(R.string.backup_preview_settings_change), style = MaterialTheme.typography.bodySmall)
        BackupImpactStatus.CLEAR -> {
            Text(stringResource(R.string.backup_preview_settings_clear_guest), color = error, style = MaterialTheme.typography.bodySmall)
        }
        BackupImpactStatus.UNKNOWN ->
            Text(stringResource(R.string.backup_preview_settings_unknown), color = error, style = MaterialTheme.typography.bodySmall)
    }
    if (settings.overall != BackupImpactStatus.OMITTED && settings.overall != BackupImpactStatus.NOT_SELECTED) {
        when (settings.downloadSettings) {
            BackupImpactStatus.CHANGE ->
                Text(stringResource(R.string.backup_preview_download_settings_change), style = MaterialTheme.typography.bodySmall)
            BackupImpactStatus.UNCHANGED ->
                Text(stringResource(R.string.backup_preview_download_settings_matching), color = muted, style = MaterialTheme.typography.bodySmall)
            BackupImpactStatus.UNKNOWN ->
                Text(stringResource(R.string.backup_preview_download_settings_unknown), color = error, style = MaterialTheme.typography.bodySmall)
            else -> Unit
        }
    }
}

@Composable
private fun SiteImpactSection(
    sitePlan: BackupSiteRestorePlan,
    targetsGuest: Boolean,
    includesAccounts: Boolean,
    showSettingsPerSite: Boolean,
    progress: RestoreReport?,
) {
    fun pending(category: RestoreCategory): Boolean {
        val outcome = progress?.outcomes?.get(RestoreTarget(category, sitePlan.site)) ?: return true
        return !outcome.confirmed && outcome.status != RestoreStatus.UNSELECTED
    }
    Column(Modifier.testTag("backup_preview_site_${sitePlan.site.id}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(sitePlan.site.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        if (progress != null) {
            for ((target, outcome) in progress.outcomes) {
                if (target.site == sitePlan.site && (!pending(target.category) || target.category == RestoreCategory.SESSION)) {
                    OutcomeRow(target.category, outcome)
                }
            }
        }
        if (pending(RestoreCategory.POST_BOOKMARKS)) {
            CategoryImpactLine(R.string.backup_preview_category_post_bookmarks, sitePlan.postBookmarks)
            CategoryImpactLine(R.string.backup_preview_category_bookmark_folders, sitePlan.bookmarkFolders)
        }
        if (pending(RestoreCategory.POOL_BOOKMARKS)) CategoryImpactLine(R.string.backup_preview_category_pool_bookmarks, sitePlan.poolBookmarks)
        if (pending(RestoreCategory.READING_PROGRESS)) CategoryImpactLine(R.string.backup_preview_category_reading_progress, sitePlan.readingProgress)
        if (pending(RestoreCategory.ARTIST_SUBSCRIPTIONS)) CategoryImpactLine(R.string.backup_preview_category_artist_subscriptions, sitePlan.artistSubscriptions)
        if (pending(RestoreCategory.BROWSING_HISTORY)) CategoryImpactLine(R.string.backup_preview_category_browsing_history, sitePlan.browsingHistory)
        if (pending(RestoreCategory.SAVED_SEARCHES)) CategoryImpactLine(R.string.backup_preview_category_saved_searches, sitePlan.savedSearches)
        if (sitePlan.accountScopeChanges && pending(RestoreCategory.SAVED_SEARCHES)) {
            Text(
                stringResource(if (targetsGuest) R.string.backup_preview_guest_scope_searches else R.string.backup_preview_account_scope_searches),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (pending(RestoreCategory.ACCOUNT) && (includesAccounts || sitePlan.account.status != BackupImpactStatus.OMITTED)) {
            AccountImpactLine(sitePlan)
        }
        if (showSettingsPerSite) {
            when (sitePlan.guestPreferencesImpact) {
                BackupImpactStatus.CHANGE ->
                    Text(stringResource(R.string.backup_preview_guest_preferences_change), style = MaterialTheme.typography.bodySmall)
                BackupImpactStatus.CLEAR ->
                    Text(
                        stringResource(R.string.backup_preview_guest_preferences_clear),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                BackupImpactStatus.UNKNOWN ->
                    Text(
                        stringResource(R.string.backup_preview_guest_preferences_unknown),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                else -> Unit
            }
            when (sitePlan.siteContentImpact) {
                BackupImpactStatus.CHANGE ->
                    Text(stringResource(R.string.backup_preview_site_content_change), style = MaterialTheme.typography.bodySmall)
                BackupImpactStatus.OMITTED ->
                    Text(
                        stringResource(R.string.backup_preview_site_content_omitted),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                else -> Unit
            }
        }
    }
}

@Composable
private fun CategoryImpactLine(labelRes: Int, impact: BackupCategoryImpact) {
    val label = stringResource(labelRes)
    val text = when (impact.status) {
        BackupImpactStatus.CHANGE -> {
            val local = impact.localCount
            val desired = impact.desiredCount
            val incoming = impact.incomingCount
            if (local != null && desired != null && incoming != null) {
                if (local == desired) stringResource(R.string.backup_preview_impact_update_same_count, label, local, incoming)
                else stringResource(R.string.backup_preview_impact_change, label, local, desired, incoming)
            } else {
                stringResource(R.string.backup_preview_impact_unknown_no_count, label)
            }
        }
        BackupImpactStatus.CLEAR ->
            stringResource(R.string.backup_preview_impact_clear, label, impact.localCount ?: 0)
        BackupImpactStatus.UNCHANGED ->
            stringResource(R.string.backup_preview_impact_unchanged, label, impact.localCount ?: 0)
        BackupImpactStatus.OMITTED -> {
            val local = impact.localCount
            if (local != null) stringResource(R.string.backup_preview_impact_omitted_count, label, local)
            else stringResource(R.string.backup_preview_impact_omitted, label)
        }
        BackupImpactStatus.NOT_SELECTED ->
            stringResource(R.string.backup_preview_impact_not_selected, label)
        BackupImpactStatus.UNKNOWN -> {
            val incoming = impact.incomingCount
            if (incoming != null) stringResource(R.string.backup_preview_impact_unknown, label, incoming)
            else stringResource(R.string.backup_preview_impact_unknown_no_count, label)
        }
    }
    val color = when (impact.status) {
        BackupImpactStatus.CLEAR, BackupImpactStatus.UNKNOWN -> MaterialTheme.colorScheme.error
        BackupImpactStatus.UNCHANGED, BackupImpactStatus.OMITTED, BackupImpactStatus.NOT_SELECTED ->
            MaterialTheme.colorScheme.onSurfaceVariant
        BackupImpactStatus.CHANGE -> MaterialTheme.colorScheme.onSurface
    }
    Text(text, color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun AccountImpactLine(sitePlan: BackupSiteRestorePlan) {
    val impact = sitePlan.account
    val label = stringResource(R.string.backup_preview_category_account)
    val (text, color) = when {
        impact.status == BackupImpactStatus.UNKNOWN -> {
            val incoming = impact.incomingCount
            val message = if (incoming != null) stringResource(R.string.backup_preview_impact_unknown, label, incoming)
            else stringResource(R.string.backup_preview_impact_unknown_no_count, label)
            message to MaterialTheme.colorScheme.error
        }
        impact.status == BackupImpactStatus.OMITTED ->
            stringResource(R.string.backup_preview_impact_omitted, label) to MaterialTheme.colorScheme.onSurfaceVariant
        sitePlan.preservesLocalAccount ->
            stringResource(R.string.backup_preview_account_preserved) to MaterialTheme.colorScheme.onSurfaceVariant
        impact.status == BackupImpactStatus.UNCHANGED ->
            stringResource(R.string.backup_preview_account_matching) to MaterialTheme.colorScheme.onSurfaceVariant
        impact.localCount == 0 ->
            stringResource(R.string.backup_preview_account_sign_in) to MaterialTheme.colorScheme.onSurface
        sitePlan.accountScopeChanges ->
            stringResource(R.string.backup_preview_account_switch) to MaterialTheme.colorScheme.onSurface
        else ->
            stringResource(R.string.backup_preview_account_update) to MaterialTheme.colorScheme.onSurface
    }
    Text(text, color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun RestoreModeChoice(
    label: Int,
    description: Int,
    selected: Boolean,
    enabled: Boolean,
    select: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        }
    }
}
