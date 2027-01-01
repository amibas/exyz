package net.exyz.app.data

import net.exyz.app.model.Site

internal data class BackupItemCounts(
    val postBookmarks: Int = 0,
    val bookmarkFolders: Int = 0,
    val poolBookmarks: Int = 0,
    val readingProgress: Int = 0,
    val artistSubscriptions: Int = 0,
    val browsingHistory: Int = 0,
    val savedSearches: Int = 0,
    val accounts: Int = 0,
)

internal data class BackupPreviewSummary(
    val schemaVersion: Int,
    val exportedAt: Long,
    val encrypted: Boolean,
    val includesSettings: Boolean,
    val includesBrowsingHistory: Boolean,
    val includesAccounts: Boolean,
    val perSite: Map<Site, BackupItemCounts>,
    val totals: BackupItemCounts,
    val omittedSites: Set<Site>,
    val skippedSiteIds: Set<String>,
)

internal fun summarizeBackup(payload: BackupPayload): BackupPreviewSummary {
    val snapshot = payload.snapshot
    val counts = snapshot.sites.mapValues { (site, data) ->
        BackupItemCounts(
            postBookmarks = data.bookmarks.bookmarks.size,
            bookmarkFolders = data.bookmarks.folders.size,
            poolBookmarks = data.poolBookmarks.size,
            readingProgress = data.readingProgress.size,
            artistSubscriptions = data.artistSubscriptions.orEmpty().size,
            browsingHistory = data.browsingHistory.orEmpty().size,
            savedSearches = data.savedSearches.size,
            accounts = if (snapshot.accounts?.containsKey(site) == true) 1 else 0,
        )
    }
    val all = counts.values
    return BackupPreviewSummary(
        schemaVersion = payload.schemaVersion,
        exportedAt = payload.exportedAt,
        encrypted = payload.encrypted,
        includesSettings = snapshot.settings != null,
        includesBrowsingHistory = snapshot.sites.values.any { it.browsingHistory != null },
        includesAccounts = snapshot.accounts != null,
        perSite = counts,
        totals = BackupItemCounts(
            postBookmarks = all.sumOf { it.postBookmarks },
            bookmarkFolders = all.sumOf { it.bookmarkFolders },
            poolBookmarks = all.sumOf { it.poolBookmarks },
            readingProgress = all.sumOf { it.readingProgress },
            artistSubscriptions = all.sumOf { it.artistSubscriptions },
            browsingHistory = all.sumOf { it.browsingHistory },
            savedSearches = all.sumOf { it.savedSearches },
            accounts = all.sumOf { it.accounts },
        ),
        omittedSites = Site.entries.toSet() - snapshot.sites.keys,
        skippedSiteIds = payload.skippedSiteIds,
    )
}
