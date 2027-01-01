package net.exyz.app.data

import android.content.Context
import net.exyz.app.model.Site

internal class LiveBackupStore(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val siteLibraries: (Site) -> SiteLibraryRepositories,
    private val downloadCoordinator: DownloadCoordinator,
) : BackupRestoreStore {
    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        val repositories = siteLibraries(site)
        return BackupSiteSnapshot(
            site = site,
            bookmarks = repositories.bookmarks.readSnapshot(),
            poolBookmarks = repositories.poolBookmarks.readSnapshot(),
            readingProgress = repositories.readingProgress.readSnapshot(),
            artistSubscriptions = repositories.artistSubscriptions.readSnapshot(),
            browsingHistory = if (includeHistory) repositories.browsingHistory.readSnapshot() else null,
        )
    }

    override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot {
        val repositories = siteLibraries(site)
        return when (category) {
            RestoreCategory.POST_BOOKMARKS -> BackupSiteSnapshot(site, bookmarks = repositories.bookmarks.readSnapshot(forRestore = true))
            RestoreCategory.POOL_BOOKMARKS -> BackupSiteSnapshot(site, poolBookmarks = repositories.poolBookmarks.readSnapshot())
            RestoreCategory.READING_PROGRESS -> BackupSiteSnapshot(site, readingProgress = repositories.readingProgress.readSnapshot())
            RestoreCategory.ARTIST_SUBSCRIPTIONS -> BackupSiteSnapshot(site, artistSubscriptions = repositories.artistSubscriptions.readSnapshot(forRestore = true))
            RestoreCategory.BROWSING_HISTORY -> BackupSiteSnapshot(site, browsingHistory = repositories.browsingHistory.readSnapshot(forRestore = true))
            else -> error("Expected library category")
        }
    }

    override suspend fun readAllSavedSearches(site: Site): List<String> = settingsRepository.allBackupSavedSearches(site)
    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> = settingsRepository.savedSearches(site, scope)
    override suspend fun readSettings(): BackupSettings = settingsRepository.readBackupSettings()
    override suspend fun readSafeOnly(site: Site): Boolean = settingsRepository.readSafeOnly(site)
    override suspend fun readSessionSettings(): BackupSettings = settingsRepository.readSessionSettings()
    override suspend fun readCredentials(site: Site): Credentials? = CredentialStore(context, site).loadForBackup()

    override suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        mode: RestoreMode,
        onCommitted: () -> Unit,
    ) {
        val repositories = siteLibraries(after.site)
        when (category) {
            RestoreCategory.POST_BOOKMARKS -> repositories.bookmarks.replaceSnapshot(after.bookmarks, before.bookmarks)
            RestoreCategory.POOL_BOOKMARKS -> repositories.poolBookmarks.replaceSnapshot(after.poolBookmarks, before.poolBookmarks)
            RestoreCategory.READING_PROGRESS -> repositories.readingProgress.replaceSnapshot(after.readingProgress, before.readingProgress)
            RestoreCategory.ARTIST_SUBSCRIPTIONS -> repositories.artistSubscriptions.replaceSnapshot(
                checkNotNull(after.artistSubscriptions), checkNotNull(before.artistSubscriptions), mode,
            )
            RestoreCategory.BROWSING_HISTORY -> repositories.browsingHistory.replaceSnapshot(
                checkNotNull(after.browsingHistory), checkNotNull(before.browsingHistory),
            )
            else -> error("Expected library category")
        }
        onCommitted()
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        expected: BackupRestoreBasis,
        onCommitted: () -> Unit,
    ) {
        // Keep each destination account stable until DataStore has committed the scoped searches.
        CredentialStore.Writer.withLock {
            for (site in savedSearches.keys + expected.verifySearchSites) {
                val basis = expected.sites.getValue(site)
                val scope = savedSearches[site]?.scope ?: basis.targetScope
                val current = readCredentials(site)?.let { BackupAccount.fromCredentials(site, it) }
                if (!basis.credentialsReadable || current != basis.targetAccount || scope != basis.targetScope) {
                    throw RestoreConflict()
                }
            }
            settingsRepository.restoreBackupPreferences(settings, savedSearches, includedSites, expected)
            onCommitted()
        }
    }

    override suspend fun reloadDownloadSettings(): DownloadSettingsReload =
        downloadCoordinator.reloadSettings()

    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
        CredentialStore(context, site).restore(credentials, expected)
        onCommitted()
    }
}
