package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.Site

internal data class BackupExportOptions(val includeHistory: Boolean = true, val includeAccounts: Boolean = false)

internal data class BackupSavedSearches(val scope: String?, val queries: List<String>)

internal data class RestoredBackupSite(
    val savedSearches: List<String>,
    val credentials: Credentials?,
)

internal data class BackupRestoreResult(val sites: Map<Site, RestoredBackupSite>, val settings: BackupSettings?)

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
    suspend fun replaceLibrary(before: BackupSiteSnapshot, after: BackupSiteSnapshot)
    suspend fun restorePreferences(settings: BackupSettings?, savedSearches: Map<Site, BackupSavedSearches>, includedSites: Set<Site>)
    suspend fun saveCredentials(site: Site, credentials: Credentials)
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
        refresh: (BackupRestoreResult) -> Unit,
    ) = restoreLock.withLock {
        // Complete persistence and publish the result even if the initiating screen closes.
        withContext(NonCancellable) {
            val (result, failure) = withContext(Dispatchers.IO) { persist(backup.payload, options) }
            refresh(result)
            if (failure != null) throw failure
        }
    }

    private suspend fun persist(payload: BackupPayload, options: RestoreOptions): Pair<BackupRestoreResult, Exception?> {
        val includedSites = payload.snapshot.sites.keys
        val localAccounts = readAccounts(includedSites)
        val localScopes = includedSites.associateWith { localAccounts[it]?.toCredentials()?.accountScope() }
        val localSites = payload.snapshot.sites.mapValues { (site, incoming) ->
            val includesHistory = incoming.browsingHistory != null
            store.readLibrary(site, includesHistory).copy(
                savedSearches = store.readSavedSearches(site, localScopes[site]),
            )
        }
        val restored = reconcileBackup(LocalBackupState(BackupSnapshot(localSites, localAccounts)), payload, options).snapshot
        val accounts = restored.accounts.orEmpty()
        val credentials = accounts.mapValues { (_, account) -> account.toCredentials() }
        val searches = includedSites.associateWith { site ->
            val localScope = localScopes[site]
            val targetScope = credentials[site]?.accountScope()
            val restoredSearches = restored.sites.getValue(site).savedSearches
            val queries = if (options.mode == RestoreMode.MERGE && targetScope != localScope) {
                (localSites.getValue(site).savedSearches + store.readSavedSearches(site, targetScope) + restoredSearches).distinct()
            } else restoredSearches
            BackupSavedSearches(targetScope, queries)
        }
        for ((site, before) in localSites) {
            store.replaceLibrary(before, restored.sites.getValue(site))
        }
        var applyingSettings = false
        try {
            for ((site, account) in accounts) {
                if (account != localAccounts[site]) store.saveCredentials(site, credentials.getValue(site))
            }
            applyingSettings = restored.settings != null
            store.restorePreferences(restored.settings, searches, includedSites)
        } catch (failure: Exception) {
            // Repositories publish each committed library write. Reconcile the active session
            // against the credentials and preference scopes that actually reached storage.
            val actualSites = includedSites.associateWith { site ->
                val actual = recover(failure, localAccounts[site]?.toCredentials()) { store.readCredentials(site) }
                val scope = actual?.accountScope()
                val fallback = if (scope == localScopes[site]) localSites.getValue(site).savedSearches else emptyList()
                RestoredBackupSite(recover(failure, fallback) { store.readSavedSearches(site, scope) }, actual)
            }
            val actualSettings = if (applyingSettings) recover(failure, null) { store.readSettings() } else null
            return BackupRestoreResult(actualSites, actualSettings) to failure
        }
        return BackupRestoreResult(
            sites = searches.mapValues { (site, saved) ->
                RestoredBackupSite(saved.queries, credentials[site])
            },
            settings = restored.settings,
        ) to null
    }

    private suspend fun <T> recover(failure: Exception, fallback: T, read: suspend () -> T): T {
        return try {
            read()
        } catch (readFailure: Exception) {
            if (readFailure !== failure) failure.addSuppressed(readFailure)
            fallback
        }
    }

    private suspend fun readAccounts(sites: Iterable<Site> = Site.entries): Map<Site, BackupAccount> = buildMap {
        for (site in sites) {
            val credentials = store.readCredentials(site)
            if (credentials?.isSignedIn == true) put(site, BackupAccount.fromCredentials(site, credentials))
        }
    }
}
