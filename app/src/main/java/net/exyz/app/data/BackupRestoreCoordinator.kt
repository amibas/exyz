package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings

internal data class BackupExportOptions(val includeHistory: Boolean = true, val includeAccounts: Boolean = false)

internal data class BackupSavedSearches(val scope: String?, val queries: List<String>) {
    override fun toString() = "BackupSavedSearches(count=${queries.size})"
}

internal class RestoredBackupSite(
    val savedSearches: List<String>?,
    val credentials: Credentials?,
    val safeOnly: Boolean?,
    val credentialsReadable: Boolean = true,
)

/** Transient values for refreshing the open session. Only RestoreReport reaches the result screen. */
internal class BackupRestoreResult(val sites: Map<Site, RestoredBackupSite>, val settings: BackupSettings?)

internal class BackupImportFile private constructor(private val rawJson: String, val info: BackupFileInfo) {
    fun decode(passphrase: CharArray?): PreparedBackup = PreparedBackup.decode(rawJson, passphrase)

    companion object {
        fun inspect(rawJson: String) = BackupImportFile(rawJson, inspectBackup(rawJson))
    }
}

internal class PreparedBackup private constructor(internal val payload: BackupPayload) {
    val summary = summarizeBackup(payload)

    companion object {
        fun decode(rawJson: String, passphrase: CharArray?) = PreparedBackup(decodeBackup(rawJson, passphrase))
    }
}

internal interface BackupRestoreStore {
    suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot
    suspend fun readAllSavedSearches(site: Site): List<String>
    suspend fun readSavedSearches(site: Site, scope: String?): List<String>
    suspend fun readSettings(): BackupSettings
    suspend fun readCredentials(site: Site): Credentials?
    /** Replace one atomic group. Acknowledge the commit before any subsequent work that may fail. */
    suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        onCommitted: () -> Unit,
    )
    suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        onCommitted: () -> Unit = {},
    )
    suspend fun reloadDownloadSettings(): DownloadSettingsReload
    suspend fun saveCredentials(site: Site, credentials: Credentials, onCommitted: () -> Unit = {})
}

internal class BackupRestoreCoordinator(
    internal val store: BackupRestoreStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val restoreLock = Mutex()

    /** The caller owns the passphrase array and clears it after use. */
    suspend fun export(options: BackupExportOptions, passphrase: CharArray? = null): String {
        if (options.includeAccounts && (passphrase == null || passphrase.isEmpty())) {
            throw BackupException.PassphraseRequiredForAccounts()
        }
        val payload = withContext(Dispatchers.IO) {
            val sites = Site.entries.associateWith { site ->
                store.readLibrary(site, options.includeHistory).copy(savedSearches = store.readAllSavedSearches(site))
            }
            val accounts = if (options.includeAccounts) readAccounts() else null
            BackupPayload(now(), BackupSnapshot(sites, accounts, store.readSettings()))
        }
        return withContext(Dispatchers.Default) { encodeBackup(payload, passphrase) }
    }

    suspend fun inspect(rawJson: String): BackupImportFile =
        withContext(Dispatchers.Default) { BackupImportFile.inspect(rawJson) }

    /** The caller owns the passphrase array and clears it after use. */
    suspend fun preview(file: BackupImportFile, passphrase: CharArray? = null): PreparedBackup =
        withContext(Dispatchers.Default) { file.decode(passphrase) }

    suspend fun restore(
        backup: PreparedBackup,
        options: RestoreOptions,
        refresh: suspend (BackupRestoreResult) -> Unit,
    ): RestoreReport = restoreLock.withLock {
        // Finish persistence and publication even if the initiating screen closes.
        withContext(NonCancellable) {
            val attempt = RestoreAttempt(backup.payload.snapshot, options)
            val result = withContext(Dispatchers.IO) {
                persist(backup.payload, options, attempt) ?: recover(backup.payload.snapshot.sites.keys, attempt)
            }
            try {
                refresh(result)
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.SESSION), RestoreOutcome(RestoreStatus.FAILED))
            }
            attempt.report(backup.summary)
        }
    }

    private suspend fun persist(payload: BackupPayload, options: RestoreOptions, attempt: RestoreAttempt): BackupRestoreResult? {
        val includedSites = payload.snapshot.sites.keys
        val localAccounts = mutableMapOf<Site, BackupAccount>()
        val localSites = payload.snapshot.sites.mapValues { (site, incoming) ->
            val library = try {
                store.readLibrary(site, incoming.browsingHistory != null)
            } catch (_: Exception) {
                for (category in libraryCategories) {
                    if (category != RestoreCategory.BROWSING_HISTORY || incoming.browsingHistory != null) {
                        attempt.stop(RestoreTarget(category, site))
                    }
                }
                return null
            }
            val account = try {
                store.readCredentials(site)?.takeIf { it.isSignedIn }
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.ACCOUNT, site))
                return null
            }
            if (account != null) localAccounts[site] = BackupAccount.fromCredentials(site, account)
            val searches = try {
                store.readSavedSearches(site, account?.accountScope())
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site))
                return null
            }
            library.copy(savedSearches = searches)
        }
        val restored = reconcileBackup(LocalBackupState(BackupSnapshot(localSites, localAccounts)), payload, options).snapshot
        val credentials = restored.accounts.orEmpty().mapValues { (_, account) -> account.toCredentials() }
        val targetSearches = mutableMapOf<Site, List<String>>()
        val changedSearches = mutableMapOf<Site, BackupSavedSearches>()
        val searches = includedSites.associateWith { site ->
            val localScope = localAccounts[site]?.toCredentials()?.accountScope()
            val targetScope = credentials[site]?.accountScope()
            val local = localSites.getValue(site).savedSearches
            val target = if (targetScope == localScope) local else try {
                store.readSavedSearches(site, targetScope)
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site))
                return null
            }
            targetSearches[site] = target
            val incoming = restored.sites.getValue(site).savedSearches
            val queries = if (options.mode == RestoreMode.MERGE && targetScope != localScope) {
                (local + target + incoming).distinct()
            } else incoming
            if (queries != target) changedSearches[site] = BackupSavedSearches(targetScope, queries)
            queries
        }
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        val localSettings = if (restored.settings != null) {
            try {
                store.readSettings()
            } catch (_: Exception) {
                attempt.stop(settingsTarget)
                return null
            }
        } else null
        val changedSettings = restored.settings?.takeUnless { settings ->
            settings.matches(checkNotNull(localSettings), includedSites)
        }
        for ((site, before) in localSites) {
            if (!attempt.restoreLibrary(store, before, restored.sites.getValue(site))) return null
        }
        for (site in includedSites) {
            val account = payload.snapshot.accounts?.get(site) ?: continue
            val target = RestoreTarget(RestoreCategory.ACCOUNT, site)
            val local = localAccounts[site]
            when {
                local == account -> attempt.record(target, RestoreOutcome(RestoreStatus.MATCHING, 1))
                local != null && options.mode == RestoreMode.MERGE -> attempt.record(target, RestoreOutcome(RestoreStatus.UNSELECTED))
                else -> {
                    if (!restoreAccount(site, local, account, attempt)) return null
                }
            }
        }
        restorePreferencesAndDownloads(
            attempt = attempt,
            includedSites = includedSites,
            restoredSettings = restored.settings,
            localSettings = localSettings,
            changedSettings = changedSettings,
            targetSearches = targetSearches,
            searches = searches,
            changedSearches = changedSearches,
        )
        return recover(includedSites, attempt, readSettings = restored.settings != null)
    }

    private suspend fun restorePreferencesAndDownloads(
        attempt: RestoreAttempt,
        includedSites: Set<Site>,
        restoredSettings: BackupSettings?,
        localSettings: BackupSettings?,
        changedSettings: BackupSettings?,
        targetSearches: Map<Site, List<String>>,
        searches: Map<Site, List<String>>,
        changedSearches: Map<Site, BackupSavedSearches>,
    ) {
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        if (restoredSettings != null && changedSettings == null) {
            attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.MATCHING))
        }
        for ((site, queries) in searches) {
            if (site !in changedSearches) {
                attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.MATCHING, queries.size))
            }
        }
        if (changedSettings != null || changedSearches.isNotEmpty()) {
            var committed = false
            val returned = try {
                store.restorePreferences(changedSettings, changedSearches, includedSites) { committed = true }
                true
            } catch (_: Exception) {
                false
            }
            if (!returned || !committed) {
                var verifiedCommittedSettings: BackupSettings? = null
                if (changedSettings != null) {
                    val actualSettings = try {
                        store.readSettings()
                    } catch (_: Exception) {
                        null
                    }
                    val before = checkNotNull(localSettings)
                    val outcome = when {
                        actualSettings == null -> RestoreOutcome(RestoreStatus.UNKNOWN)
                        committed && changedSettings.matches(actualSettings, includedSites) -> {
                            verifiedCommittedSettings = actualSettings
                            RestoreOutcome(RestoreStatus.RESTORED)
                        }
                        !committed && before.normalized() == actualSettings.normalized() -> RestoreOutcome(RestoreStatus.FAILED)
                        else -> RestoreOutcome(RestoreStatus.UNKNOWN)
                    }
                    attempt.stop(settingsTarget, outcome)
                }
                for ((site, saved) in changedSearches) {
                    val actualQueries = try {
                        store.readSavedSearches(site, saved.scope)
                    } catch (_: Exception) {
                        null
                    }
                    val beforeQueries = targetSearches.getValue(site)
                    val outcome = when {
                        actualQueries == null -> RestoreOutcome(RestoreStatus.UNKNOWN)
                        committed && actualQueries == saved.queries -> RestoreOutcome(RestoreStatus.RESTORED, actualQueries.size)
                        !committed && actualQueries == beforeQueries -> RestoreOutcome(RestoreStatus.FAILED, actualQueries.size)
                        else -> RestoreOutcome(RestoreStatus.UNKNOWN)
                    }
                    attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), outcome)
                }
                // Reconcile the active download engine only against a verified committed settings readback.
                if (verifiedCommittedSettings != null) {
                    syncDownloadSettings(attempt, verifiedCommittedSettings.normalized().download)
                }
                return
            }
            if (changedSettings != null) attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.RESTORED))
            for ((site, saved) in changedSearches) {
                attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.RESTORED, saved.queries.size))
            }
        }
        if (restoredSettings != null) syncDownloadSettings(attempt, restoredSettings.normalized().download)
    }

    private suspend fun syncDownloadSettings(
        attempt: RestoreAttempt,
        expected: net.exyz.app.model.DownloadPreferences,
    ) {
        val target = RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)
        val reload = try {
            store.reloadDownloadSettings()
        } catch (_: Exception) {
            attempt.stop(target, RestoreOutcome(RestoreStatus.UNKNOWN))
            return
        }
        if (reload.current != expected) {
            attempt.stop(target, RestoreOutcome(RestoreStatus.UNKNOWN))
            return
        }
        val status = if (reload.previous == reload.current) RestoreStatus.MATCHING else RestoreStatus.RESTORED
        attempt.record(target, RestoreOutcome(status))
    }

    private suspend fun restoreAccount(site: Site, before: BackupAccount?, after: BackupAccount, attempt: RestoreAttempt): Boolean {
        val target = RestoreTarget(RestoreCategory.ACCOUNT, site)
        var committed = false
        val returned = try {
            store.saveCredentials(site, after.toCredentials()) { committed = true }
            true
        } catch (_: Exception) {
            false
        }
        if (returned && committed) {
            attempt.record(target, RestoreOutcome(RestoreStatus.RESTORED, 1))
            return true
        }
        // A matching value without an acknowledgement might have been written by another caller.
        val outcome = try {
            val actual = store.readCredentials(site)?.let { BackupAccount.fromCredentials(site, it) }
            when {
                committed && actual == after -> RestoreOutcome(RestoreStatus.RESTORED, 1)
                !committed && actual == before -> RestoreOutcome(RestoreStatus.FAILED, if (actual == null) 0 else 1)
                else -> RestoreOutcome(RestoreStatus.UNKNOWN)
            }
        } catch (_: Exception) {
            RestoreOutcome(RestoreStatus.UNKNOWN)
        }
        attempt.stop(target, outcome)
        return false
    }

    private suspend fun recover(sites: Set<Site>, attempt: RestoreAttempt, readSettings: Boolean = false): BackupRestoreResult {
        val settings = sessionSettings()
        if (readSettings && settings == null) attempt.stop(RestoreTarget(RestoreCategory.SESSION))
        val actualSites = sites.associateWith { site ->
            val current = readSession(site, settings)
            if (!current.credentialsReadable || current.savedSearches == null || current.safeOnly == null) {
                attempt.stop(RestoreTarget(RestoreCategory.SESSION, site))
            }
            current
        }
        return BackupRestoreResult(actualSites, settings.takeIf { readSettings })
    }

    /** Recheck only device storage. The session may outlive the restore result and decrypted Backup. */
    suspend fun recheckSession(site: Site): RestoredBackupSite = withContext(Dispatchers.IO) {
        readSession(site, sessionSettings())
    }

    private suspend fun sessionSettings(): BackupSettings? = try {
        store.readSettings()
    } catch (_: Exception) {
        null
    }

    private suspend fun readSession(site: Site, settings: BackupSettings?): RestoredBackupSite {
        val safeOnly = settings?.let { it.siteContent[site]?.safeOnly ?: SiteContentSettings().safeOnly }
        val account = try {
            store.readCredentials(site)
        } catch (_: Exception) {
            return RestoredBackupSite(null, null, safeOnly, credentialsReadable = false)
        }
        val searches = try {
            store.readSavedSearches(site, account?.accountScope())
        } catch (_: Exception) {
            null
        }
        return RestoredBackupSite(searches, account, safeOnly)
    }

    private suspend fun readAccounts(): Map<Site, BackupAccount> = buildMap {
        for (site in Site.entries) {
            val credentials = store.readCredentials(site)
            if (credentials?.isSignedIn == true) put(site, BackupAccount.fromCredentials(site, credentials))
        }
    }
}

private fun BackupSettings.matches(local: BackupSettings, sites: Set<Site>): Boolean = normalized().copy(
    activeSite = activeSite ?: local.activeSite,
    siteContent = local.siteContent + siteContent.filterKeys { it in sites },
    guestPreferences = local.guestPreferences.filterKeys { it !in sites } + guestPreferences.filterKeys { it in sites },
) == local.normalized()
