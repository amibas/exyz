package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Site

internal data class BackupExportOptions(val includeHistory: Boolean = true, val includeAccounts: Boolean = false)

internal data class BackupSavedSearches(val scope: String?, val queries: List<String>) {
    override fun toString() = "BackupSavedSearches(count=${queries.size})"
}

internal class RestoredBackupSite(
    val savedSearches: List<String>,
    val credentials: Credentials?,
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
        expected: BackupRestoreBasis,
    )
    suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?)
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
        approved: BackupRestorePlan,
        previous: RestoreReport? = null,
        refresh: (BackupRestoreResult) -> Unit,
    ): RestoreRun = restoreLock.withLock {
        // Finish persistence and publication even if the initiating screen closes.
        withContext(NonCancellable) {
            val backup = approved.backup
            val attempt = RestoreAttempt(backup.payload.snapshot, approved.options, previous)
            var latest = plan(backup, approved.options, attempt, approved)
            var review = latest.differsFrom(approved, attempt)
            val result = withContext(Dispatchers.IO) persistence@{
                while (!review) {
                    try {
                        return@persistence persist(latest, attempt) ?: recover(latest.sites.keys, attempt)
                    } catch (_: RestoreConflict) {
                        // No commit occurred. Merge may continue only with a new basis and the same impact.
                        latest = plan(backup, approved.options, attempt, approved)
                        review = approved.options.mode == RestoreMode.REPLACE || latest.differsFrom(approved, attempt)
                    }
                }
                recover(latest.sites.keys, attempt)
            }
            try {
                refresh(result)
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.SESSION), RestoreOutcome(RestoreStatus.FAILED))
            }
            RestoreRun(attempt.report(backup.summary), latest, review)
        }
    }

    private suspend fun persist(plan: BackupRestorePlan, attempt: RestoreAttempt): BackupRestoreResult? {
        val payload = plan.backup.payload
        val options = plan.options
        val includedSites = payload.snapshot.sites.keys
        val basis = plan.basis
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        for ((site, local) in basis.sites) {
            if (!local.libraryReadable && libraryCategories.any { attempt.pending(it, site) }) {
                for (category in libraryCategories) {
                    if (attempt.pending(category, site)) attempt.stop(RestoreTarget(category, site))
                }
                return null
            }
            if (!local.credentialsReadable && attempt.pending(RestoreCategory.ACCOUNT, site)) {
                attempt.stop(RestoreTarget(RestoreCategory.ACCOUNT, site))
                return null
            }
            if (attempt.pending(RestoreCategory.SAVED_SEARCHES, site) && (!local.credentialsReadable || local.desiredSavedSearches == null)) {
                attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site))
                return null
            }
        }
        if (attempt.pending(RestoreCategory.SETTINGS) && !basis.settingsReadable) {
            attempt.stop(settingsTarget)
            return null
        }
        val credentials = basis.sites.mapValues { it.value.targetAccount?.toCredentials() }
        val searches = mutableMapOf<Site, List<String>>()
        val changedSearches = mutableMapOf<Site, BackupSavedSearches>()
        for ((site, local) in basis.sites) {
            if (!attempt.pending(RestoreCategory.SAVED_SEARCHES, site)) continue
            val queries = checkNotNull(local.desiredSavedSearches)
            searches[site] = queries
            if (queries != local.targetSavedSearches) changedSearches[site] = BackupSavedSearches(local.targetScope, queries)
        }
        val settings = payload.snapshot.settings.takeIf { attempt.pending(RestoreCategory.SETTINGS) }
        val changedSettings = settings.takeUnless { plan.settings.overall == BackupImpactStatus.UNCHANGED }
        for ((_, local) in basis.sites) {
            val before = local.library ?: continue
            if (!attempt.restoreLibrary(store, before, checkNotNull(local.desiredLibrary))) return null
        }
        for (site in includedSites) {
            if (!attempt.pending(RestoreCategory.ACCOUNT, site)) continue
            val account = payload.snapshot.accounts?.get(site) ?: continue
            val target = RestoreTarget(RestoreCategory.ACCOUNT, site)
            val local = basis.sites.getValue(site).localAccount
            when {
                local == account -> attempt.record(target, RestoreOutcome(RestoreStatus.MATCHING, 1))
                local != null && options.mode == RestoreMode.MERGE -> attempt.record(target, RestoreOutcome(RestoreStatus.UNSELECTED))
                else -> {
                    try {
                        store.saveCredentials(site, account.toCredentials(), local)
                    } catch (conflict: RestoreConflict) {
                        throw conflict
                    } catch (_: Exception) {
                        attempt.stop(target)
                        return null
                    }
                    attempt.record(target, RestoreOutcome(RestoreStatus.RESTORED, 1))
                }
            }
        }
        if (changedSettings != null || changedSearches.isNotEmpty()) {
            try {
                store.restorePreferences(changedSettings, changedSearches, includedSites, basis)
            } catch (conflict: RestoreConflict) {
                throw conflict
            } catch (_: Exception) {
                if (changedSettings != null) attempt.stop(settingsTarget)
                for (site in changedSearches.keys) attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site))
                if (settings != null && changedSettings == null) {
                    attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.MATCHING))
                }
                for ((site, queries) in searches) {
                    if (site !in changedSearches) {
                        attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.MATCHING, queries.size))
                    }
                }
                return recover(includedSites, attempt, readSettings = changedSettings != null)
            }
            if (changedSettings != null) attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.RESTORED))
            for ((site, saved) in changedSearches) {
                attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.RESTORED, saved.queries.size))
            }
        }
        if (settings != null && changedSettings == null) {
            attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.MATCHING))
        }
        for ((site, queries) in searches) {
            if (site !in changedSearches) {
                attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.MATCHING, queries.size))
            }
        }
        if (searches.size != includedSites.size) return recover(includedSites, attempt, readSettings = settings != null)
        return BackupRestoreResult(
            sites = searches.mapValues { (site, queries) -> RestoredBackupSite(queries, credentials[site]) },
            settings = settings,
        )
    }

    private suspend fun recover(sites: Set<Site>, attempt: RestoreAttempt, readSettings: Boolean = false): BackupRestoreResult {
        val actualSites = buildMap {
            for (site in sites) {
                try {
                    val account = store.readCredentials(site)
                    put(site, RestoredBackupSite(store.readSavedSearches(site, account?.accountScope()), account))
                } catch (_: Exception) {
                    attempt.stop(RestoreTarget(RestoreCategory.SESSION, site))
                }
            }
        }
        val settings = if (!readSettings) null else try {
            store.readSettings()
        } catch (_: Exception) {
            attempt.stop(RestoreTarget(RestoreCategory.SETTINGS))
            null
        }
        return BackupRestoreResult(actualSites, settings)
    }

    private suspend fun readAccounts(): Map<Site, BackupAccount> = buildMap {
        for (site in Site.entries) {
            val credentials = store.readCredentials(site)
            if (credentials?.isSignedIn == true) put(site, BackupAccount.fromCredentials(site, credentials))
        }
    }
}

