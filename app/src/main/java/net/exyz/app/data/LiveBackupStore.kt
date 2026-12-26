package net.exyz.app.data

import android.content.Context
import net.exyz.app.model.Site

internal class LiveBackupStore(context: Context) : BackupRestoreStore {
    private val application = context.applicationContext
    private val settings get() = SettingsRepository.get(application)

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        val repositories = SiteLibraryRepositories.get(application, site)
        return BackupSiteSnapshot(
            site = site,
            bookmarks = repositories.bookmarks.readSnapshot(),
            poolBookmarks = repositories.poolBookmarks.readSnapshot(),
            readingProgress = repositories.readingProgress.readSnapshot(),
            artistSubscriptions = repositories.artistSubscriptions.readSnapshot(),
            browsingHistory = if (includeHistory) repositories.browsingHistory.readSnapshot() else null,
        )
    }

    override suspend fun readAllSavedSearches(site: Site): List<String> = settings.allBackupSavedSearches(site)
    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> = settings.savedSearches(site, scope)
    override suspend fun readSettings(): BackupSettings = settings.readBackupSettings()
    override suspend fun readCredentials(site: Site): Credentials? = CredentialStore(application, site).load()

    override suspend fun replaceLibrary(before: BackupSiteSnapshot, after: BackupSiteSnapshot) {
        val repositories = SiteLibraryRepositories.get(application, after.site)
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
        val repository = this.settings
        repository.restoreBackupPreferences(settings, savedSearches, includedSites)
        if (settings != null) Downloads.updateSettings(application, repository.currentSettings().downloadPreferences)
    }

    override suspend fun saveCredentials(site: Site, credentials: Credentials) =
        CredentialStore(application, site).save(credentials)
}
