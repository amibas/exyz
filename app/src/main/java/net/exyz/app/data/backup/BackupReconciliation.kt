package net.exyz.app.data

import net.exyz.app.model.boundedBrowsingHistory
import net.exyz.app.model.mergeArtistSubscriptionSnapshots
import net.exyz.app.model.mergeBookmarkLibraries

internal enum class RestoreMode { MERGE, REPLACE }

internal data class RestoreOptions(
    val mode: RestoreMode = RestoreMode.MERGE,
    val applySettings: Boolean = mode == RestoreMode.REPLACE,
)

internal data class LocalBackupState(val snapshot: BackupSnapshot)
internal data class ReconciledBackupState(val snapshot: BackupSnapshot)

/** Produces the desired local state. An omitted category preserves its local value in either mode. */
internal fun reconcileBackup(
    local: LocalBackupState,
    incoming: BackupPayload,
    options: RestoreOptions = RestoreOptions(),
): ReconciledBackupState {
    val current = local.snapshot
    val backup = incoming.snapshot
    val replace = options.mode == RestoreMode.REPLACE
    val sites = buildMap {
        putAll(current.sites)
        for ((site, incomingSite) in backup.sites) {
            put(site, reconcileSite(current.sites.getValue(site), incomingSite, replace))
        }
    }
    val incomingAccounts = backup.accounts?.filterKeys { it in backup.sites }
    val accounts = when {
        incomingAccounts.isNullOrEmpty() -> current.accounts
        replace -> current.accounts.orEmpty() + incomingAccounts
        else -> incomingAccounts + current.accounts.orEmpty()
    }
    return ReconciledBackupState(BackupSnapshot(
        sites = sites,
        accounts = accounts,
        settings = backup.settings.takeIf { options.applySettings } ?: current.settings,
    ))
}

internal fun reconcileSite(local: BackupSiteSnapshot, incoming: BackupSiteSnapshot, replace: Boolean): BackupSiteSnapshot {
    val seed = local.takeUnless { replace }
    return incoming.copy(
        bookmarks = if (replace) incoming.bookmarks else mergeBookmarkLibraries(local.bookmarks, incoming.bookmarks),
        poolBookmarks = mergeBy(seed?.poolBookmarks.orEmpty(), incoming.poolBookmarks, { it.poolId }) { current, candidate ->
            val latest = if (candidate.updatedAt > current.updatedAt) candidate else current
            val createdAt = minOf(current.createdAt, candidate.createdAt)
            if (latest.createdAt == createdAt) latest else latest.copy(createdAt = createdAt)
        },
        readingProgress = mergeBy(seed?.readingProgress.orEmpty(), incoming.readingProgress, { it.poolId }) { current, candidate ->
            if (candidate.updatedAt > current.updatedAt) candidate else current
        },
        artistSubscriptions = incoming.artistSubscriptions?.let { artists ->
            mergeArtistSubscriptionSnapshots(seed?.artistSubscriptions.orEmpty().asSequence() + artists.asSequence())
        } ?: local.artistSubscriptions,
        browsingHistory = incoming.browsingHistory?.let { history ->
            boundedBrowsingHistory(seed?.browsingHistory.orEmpty().asSequence() + history.asSequence())
        } ?: local.browsingHistory,
        savedSearches = (seed?.savedSearches.orEmpty().asSequence() + incoming.savedSearches.asSequence()).distinct().toList(),
    )
}

/** Preserves the first position of each key, even if its value is updated. */
private inline fun <K, T : Any> mergeBy(
    local: List<T>,
    incoming: List<T>,
    key: (T) -> K,
    resolve: (T, T) -> T,
): List<T> {
    val result = linkedMapOf<K, T>()
    for (items in listOf(local, incoming)) {
        for (item in items) {
            val id = key(item)
            val previous = result[id]
            result[id] = if (previous == null) item else resolve(previous, item)
        }
    }
    return result.values.toList()
}
