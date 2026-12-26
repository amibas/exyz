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

    override suspend fun readAllSavedSearches(site: Site): List<String> = settingsRepository.allBackupSavedSearches(site)
    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> = settingsRepository.savedSearches(site, scope)
    override suspend fun readSettings(): BackupSettings = settingsRepository.readBackupSettings()
    override suspend fun readCredentials(site: Site): Credentials? = CredentialStore(context, site).load()

    override suspend fun replaceLibrary(before: BackupSiteSnapshot, after: BackupSiteSnapshot) {
        val repositories = siteLibraries(after.site)
        if (before.bookmarks != after.bookmarks) repositories.bookmarks.replaceSnapshot(after.bookmarks)
        if (before.poolBookmarks != after.poolBookmarks) repositories.poolBookmarks.replaceSnapshot(after.poolBookmarks)
        if (before.readingProgress != after.readingProgress) repositories.readingProgress.replaceSnapshot(after.readingProgress)
        if (before.artistSubscriptions != after.artistSubscriptions) {
            repositories.artistSubscriptions.replaceSnapshot(after.artistSubscriptions)
        }
        val history = after.browsingHistory
        if (history != null && history != before.browsingHistory) repositories.browsingHistory.replaceSnapshot(history)
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
    ) {
        settingsRepository.restoreBackupPreferences(settings, savedSearches, includedSites)
        if (settings != null) {
            downloadCoordinator.updateSettings(settingsRepository.currentSettings().downloadPreferences)
        }
    }

    override suspend fun saveCredentials(site: Site, credentials: Credentials) =
        CredentialStore(context, site).save(credentials)
}
