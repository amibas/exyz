package net.exyz.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.data.RestoreCategory
import net.exyz.app.data.RestoreOutcome
import net.exyz.app.data.RestoreReport
import net.exyz.app.data.RestoreStatus
import net.exyz.app.model.Site

@Composable
internal fun RestoreResultDialog(report: RestoreReport, retry: () -> Unit, dismiss: () -> Unit) {
    val title = when {
        !report.complete && report.changed -> R.string.backup_result_partial
        !report.complete -> R.string.backup_result_stopped
        report.outcomes.values.any { it.skipped } -> R.string.backup_result_finished
        report.changed -> R.string.backup_restore_complete
        else -> R.string.backup_result_unchanged
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                report.stoppedAt?.let { target ->
                    val category = stringResource(target.category.label())
                    val name = target.site?.let { stringResource(R.string.backup_result_site_category, it.title, category) } ?: category
                    val message = if (report.outcomes.getValue(target).status == RestoreStatus.RESTORED) {
                        R.string.backup_result_error_after_commit
                    } else R.string.backup_result_error
                    Text(stringResource(message, name), color = MaterialTheme.colorScheme.error)
                }
                if (!report.complete) Text(stringResource(R.string.backup_result_retry_notice))
                for (site in Site.entries) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(site.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary)
                        if (site in report.omittedSites) {
                            Text(stringResource(R.string.backup_result_omitted))
                        } else {
                            for ((target, outcome) in report.outcomes) {
                                if (target.site == site) OutcomeRow(target.category, outcome)
                            }
                        }
                    }
                }
                if (report.skippedSiteCount > 0) {
                    Text(pluralStringResource(R.plurals.backup_result_skipped, report.skippedSiteCount, report.skippedSiteCount))
                }
                for ((target, outcome) in report.outcomes) {
                    if (target.site == null) OutcomeRow(target.category, outcome)
                }
            }
        },
        confirmButton = {
            if (report.complete) TextButton(onClick = dismiss) { Text(stringResource(R.string.close)) }
            else TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
        },
        dismissButton = {
            if (!report.complete) TextButton(onClick = dismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
internal fun OutcomeRow(category: RestoreCategory, outcome: RestoreOutcome) {
    val status = when (outcome.status) {
        RestoreStatus.RESTORED -> if (outcome.skipped) R.string.backup_result_previously_restored else R.string.backup_result_restored
        RestoreStatus.MATCHING -> if (outcome.skipped) R.string.backup_result_previously_matching else R.string.backup_result_matching
        RestoreStatus.OMITTED -> R.string.backup_result_omitted
        RestoreStatus.UNSELECTED -> R.string.backup_result_unselected
        RestoreStatus.FAILED -> R.string.backup_result_failed
        RestoreStatus.NOT_ATTEMPTED -> R.string.backup_result_pending
        RestoreStatus.UNKNOWN -> R.string.backup_result_unknown
    }
    val error = outcome.status == RestoreStatus.UNKNOWN || outcome.status == RestoreStatus.FAILED
    Text(
        stringResource(R.string.backup_result_row, category.description(outcome), stringResource(status)),
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun RestoreCategory.label() = when (this) {
    RestoreCategory.POST_BOOKMARKS -> R.string.backup_result_posts
    RestoreCategory.POOL_BOOKMARKS -> R.string.backup_result_pools
    RestoreCategory.READING_PROGRESS -> R.string.backup_result_progress
    RestoreCategory.ARTIST_SUBSCRIPTIONS -> R.string.backup_result_artists
    RestoreCategory.BROWSING_HISTORY -> R.string.backup_result_history
    RestoreCategory.ACCOUNT -> R.string.profile
    RestoreCategory.SAVED_SEARCHES -> R.string.saved_searches
    RestoreCategory.SETTINGS -> R.string.settings
    RestoreCategory.DOWNLOAD_SETTINGS -> R.string.backup_result_downloads
    RestoreCategory.SESSION -> R.string.backup_result_session
}

@Composable
private fun RestoreCategory.description(outcome: RestoreOutcome): String {
    val count = outcome.count ?: return stringResource(label())
    val plural = when (this) {
        RestoreCategory.POST_BOOKMARKS -> {
            val folders = checkNotNull(outcome.folderCount)
            return stringResource(
                R.string.backup_result_bookmark_counts,
                pluralStringResource(R.plurals.backup_post_bookmark_count, count, count),
                pluralStringResource(R.plurals.backup_bookmark_folder_count, folders, folders),
            )
        }
        RestoreCategory.POOL_BOOKMARKS -> R.plurals.backup_pool_bookmark_count
        RestoreCategory.READING_PROGRESS -> R.plurals.backup_reading_progress_count
        RestoreCategory.ARTIST_SUBSCRIPTIONS -> R.plurals.backup_artist_subscription_count
        RestoreCategory.BROWSING_HISTORY -> R.plurals.backup_browsing_history_count
        RestoreCategory.SAVED_SEARCHES -> R.plurals.backup_saved_search_count
        RestoreCategory.ACCOUNT -> R.plurals.backup_account_count
        else -> return stringResource(label())
    }
    return pluralStringResource(plural, count, count)
}
