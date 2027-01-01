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
    /** Only the requested category is populated. A partial or unreadable category must throw. */
    suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot
    suspend fun readAllSavedSearches(site: Site): List<String>
    suspend fun readSavedSearches(site: Site, scope: String?): List<String>
    suspend fun readSettings(): BackupSettings
    suspend fun readSafeOnly(site: Site): Boolean =
        readSettings().let { it.siteContent[site]?.safeOnly ?: SiteContentSettings().safeOnly }
    suspend fun readSessionSettings(): BackupSettings = readSettings()
    suspend fun readCredentials(site: Site): Credentials?
    /** Replace one atomic group. Acknowledge the commit before any subsequent work that may fail. */
    suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        mode: RestoreMode = RestoreMode.REPLACE,
        onCommitted: () -> Unit,
    )
    suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        expected: BackupRestoreBasis,
        onCommitted: () -> Unit,
    )
    suspend fun reloadDownloadSettings(): DownloadSettingsReload
    suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit)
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
        refresh: suspend (BackupRestoreResult) -> Unit,
    ): RestoreRun = restoreLock.withLock {
        // Finish persistence and publication even if the initiating screen closes.
        withContext(NonCancellable) {
            val backup = approved.backup
            val attempt = RestoreAttempt(backup.payload.snapshot, approved.options, previous)
            suspend fun currentPlan() = plan(backup, approved.options, attempt, approved).also {
                if (previous != null) attempt.classifyRetry(it)
            }
            var latest = approved
            var review = false
            val result = withContext(Dispatchers.IO) persistence@{
                val sites = approved.sites.keys
                val readSettings = approved.options.applySettings && backup.summary.includesSettings
                if (!attempt.hasPendingPersistence) {
                    val actual = recover(sites, attempt, readSettings)
                    if (attempt.pending(RestoreCategory.DOWNLOAD_SETTINGS)) {
                        syncDownloadSettings(attempt, actual.settings?.download?.normalized())
                    }
                    return@persistence actual
                }
                latest = currentPlan()
                review = latest.differsFrom(approved, attempt)
                while (!review) {
                    try {
                        persist(latest, attempt)
                        break
                    } catch (_: RestoreConflict) {
                        // No commit occurred. Merge may continue only with a new basis and the same impact.
                        latest = currentPlan()
                        review = approved.options.mode == RestoreMode.REPLACE || latest.differsFrom(approved, attempt)
                    }
                }
                recover(sites, attempt, readSettings)
            }
            try {
                refresh(result)
            } catch (_: Exception) {
                attempt.stop(RestoreTarget(RestoreCategory.SESSION), RestoreOutcome(RestoreStatus.FAILED))
            }
            RestoreRun(attempt.report(backup.summary), latest, review)
        }
    }

    private suspend fun persist(plan: BackupRestorePlan, attempt: RestoreAttempt) {
        val payload = plan.backup.payload
        val options = plan.options
        val includedSites = payload.snapshot.sites.keys
        val basis = plan.basis
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        for ((site, local) in basis.sites) {
            if (local.unreadableLibrary.any { attempt.pending(it, site) }) {
                for (category in local.unreadableLibrary) {
                    if (attempt.pending(category, site)) attempt.stop(RestoreTarget(category, site))
                }
                return
            }
            if (!local.credentialsReadable && attempt.pending(RestoreCategory.ACCOUNT, site)) {
                attempt.stop(RestoreTarget(RestoreCategory.ACCOUNT, site))
                return
            }
            if (attempt.pending(RestoreCategory.SAVED_SEARCHES, site) && (!local.credentialsReadable || local.desiredSavedSearches == null)) {
                attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site))
                return
            }
        }
        if (attempt.pending(RestoreCategory.SETTINGS) && !basis.settingsReadable) {
            attempt.stop(settingsTarget)
            return
        }
        for (local in basis.sites.values) {
            val before = local.library ?: continue
            if (!attempt.restoreLibrary(store, before, checkNotNull(local.desiredLibrary))) return
        }
        for (site in includedSites) {
            if (!attempt.pending(RestoreCategory.ACCOUNT, site)) continue
            val account = payload.snapshot.accounts?.get(site) ?: continue
            val target = RestoreTarget(RestoreCategory.ACCOUNT, site)
            val local = basis.sites.getValue(site).localAccount
            when {
                local == account -> attempt.record(target, RestoreOutcome(RestoreStatus.MATCHING, 1))
                local != null && options.mode == RestoreMode.MERGE -> attempt.record(target, RestoreOutcome(RestoreStatus.UNSELECTED))
                else -> if (!restoreAccount(site, local, account, attempt)) return
            }
        }
        val settings = payload.snapshot.settings.takeIf { attempt.pending(RestoreCategory.SETTINGS) }
        restorePreferencesAndDownloads(plan, attempt, settings)
    }

    private suspend fun restorePreferencesAndDownloads(
        plan: BackupRestorePlan,
        attempt: RestoreAttempt,
        settings: BackupSettings?,
    ) {
        val basis = plan.basis
        val includedSites = basis.sites.keys
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        val changedSettings = settings.takeUnless { plan.settings.overall == BackupImpactStatus.UNCHANGED }
        val changedSearches = mutableMapOf<Site, BackupSavedSearches>()
        for ((site, local) in basis.sites) {
            if (!attempt.pending(RestoreCategory.SAVED_SEARCHES, site)) continue
            val queries = checkNotNull(local.desiredSavedSearches)
            if (queries != local.targetSavedSearches) changedSearches[site] = BackupSavedSearches(local.targetScope, queries)
        }
        var committed = false
        val completed = if (changedSettings != null || changedSearches.isNotEmpty()) {
            val guard = basis.copy(
                verifySettings = settings,
                verifySearchSites = basis.sites.keys.filterTo(mutableSetOf()) {
                    attempt.pending(RestoreCategory.SAVED_SEARCHES, it)
                },
            )
            try {
                store.restorePreferences(changedSettings, changedSearches, includedSites, guard) { committed = true }
                committed
            } catch (conflict: RestoreConflict) {
                throw conflict
            } catch (_: Exception) {
                false
            }
        } else true

        if (!completed) {
            var verifiedCommittedSettings: BackupSettings? = null
            if (settings != null && changedSettings == null) {
                val actual = try {
                    store.readSettings().normalized()
                } catch (_: Exception) {
                    null
                }
                if (actual != null && settings.sameBasis(actual, basis.settings, includedSites)) {
                    attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.MATCHING))
                } else {
                    attempt.stop(settingsTarget, RestoreOutcome(RestoreStatus.UNKNOWN))
                }
            }
            if (changedSettings != null) {
                val actual = try {
                    store.readSettings().normalized()
                } catch (_: Exception) {
                    null
                }
                val outcome = when {
                    actual == null -> RestoreOutcome(RestoreStatus.UNKNOWN)
                    committed && changedSettings.sameBasis(changedSettings.normalized(), actual, includedSites) -> {
                        verifiedCommittedSettings = actual
                        RestoreOutcome(RestoreStatus.RESTORED)
                    }
                    !committed && basis.settings == actual -> RestoreOutcome(RestoreStatus.FAILED)
                    else -> RestoreOutcome(RestoreStatus.UNKNOWN)
                }
                attempt.stop(settingsTarget, outcome)
            }
            for ((site, local) in basis.sites) {
                if (site !in changedSearches && attempt.pending(RestoreCategory.SAVED_SEARCHES, site)) {
                    val actual = try {
                        store.readSavedSearches(site, local.targetScope)
                    } catch (_: Exception) {
                        null
                    }
                    val target = RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)
                    if (actual != null && actual == local.targetSavedSearches) {
                        attempt.record(target, RestoreOutcome(RestoreStatus.MATCHING, actual.size))
                    } else {
                        attempt.stop(target, RestoreOutcome(RestoreStatus.UNKNOWN))
                    }
                }
            }
            for ((site, saved) in changedSearches) {
                val actual = try {
                    store.readSavedSearches(site, saved.scope)
                } catch (_: Exception) {
                    null
                }
                val before = basis.sites.getValue(site).targetSavedSearches
                val outcome = when {
                    actual == null -> RestoreOutcome(RestoreStatus.UNKNOWN)
                    committed && actual == saved.queries -> RestoreOutcome(RestoreStatus.RESTORED, actual.size)
                    !committed && actual == before -> RestoreOutcome(RestoreStatus.FAILED, actual.size)
                    else -> RestoreOutcome(RestoreStatus.UNKNOWN)
                }
                attempt.stop(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), outcome)
            }
            if (verifiedCommittedSettings != null) syncDownloadSettings(attempt, verifiedCommittedSettings.download)
            return
        }
        // A conflict invalidates the basis even for entries that appeared to match.
        if (settings != null && changedSettings == null) {
            attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.MATCHING))
        }
        for ((site, local) in basis.sites) {
            if (site !in changedSearches && attempt.pending(RestoreCategory.SAVED_SEARCHES, site)) {
                val count = checkNotNull(local.desiredSavedSearches).size
                attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.MATCHING, count))
            }
        }
        if (changedSettings != null) attempt.record(settingsTarget, RestoreOutcome(RestoreStatus.RESTORED))
        for ((site, saved) in changedSearches) {
            attempt.record(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site), RestoreOutcome(RestoreStatus.RESTORED, saved.queries.size))
        }
        if (attempt.settingsConfirmed && attempt.pending(RestoreCategory.DOWNLOAD_SETTINGS)) {
            syncDownloadSettings(attempt, settings?.download?.normalized() ?: basis.settings?.download)
        }
    }

    private suspend fun syncDownloadSettings(
        attempt: RestoreAttempt,
        expected: net.exyz.app.model.DownloadPreferences?,
    ) {
        val target = RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)
        if (expected == null) {
            attempt.stop(target)
            return
        }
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
            store.saveCredentials(site, after.toCredentials(), before) { committed = true }
            true
        } catch (conflict: RestoreConflict) {
            throw conflict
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
        val settings = if (readSettings) sessionSettings() else null
        if (readSettings && settings == null) attempt.stop(RestoreTarget(RestoreCategory.SESSION))
        val actualSites = sites.associateWith { site ->
            val current = readSession(site, settings)
            if (!current.credentialsReadable || current.savedSearches == null || current.safeOnly == null) {
                attempt.stop(RestoreTarget(RestoreCategory.SESSION, site))
            }
            current
        }
        return BackupRestoreResult(actualSites, settings)
    }

    /** Recheck only device storage. The session may outlive the restore result and decrypted Backup. */
    suspend fun recheckSession(site: Site): RestoredBackupSite = withContext(Dispatchers.IO) {
        readSession(site, settings = null)
    }

    private suspend fun sessionSettings(): BackupSettings? = try {
        store.readSessionSettings()
    } catch (_: Exception) {
        null
    }

    private suspend fun readSafeOnly(site: Site): Boolean? = try {
        store.readSafeOnly(site)
    } catch (_: Exception) {
        null
    }

    private suspend fun readSession(site: Site, settings: BackupSettings?): RestoredBackupSite {
        val safeOnly = settings?.let { it.siteContent[site]?.safeOnly ?: SiteContentSettings().safeOnly }
            ?: readSafeOnly(site)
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
