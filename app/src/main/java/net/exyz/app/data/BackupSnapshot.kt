package net.exyz.app.data

import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site

internal const val BACKUP_SCHEMA_VERSION = 1

internal data class BackupPayload(
    val exportedAt: Long,
    val snapshot: BackupSnapshot,
    val schemaVersion: Int = BACKUP_SCHEMA_VERSION,
    val encrypted: Boolean = false,
    val skippedSiteIds: Set<String> = emptySet(),
)

internal data class BackupSnapshot(
    val sites: Map<Site, BackupSiteSnapshot> = Site.entries.associateWith(::BackupSiteSnapshot),
    /** Null omits accounts. An empty map includes the category with no signed-in accounts. */
    val accounts: Map<Site, BackupAccount>? = null,
    val settings: BackupSettings? = null,
)

internal data class BackupSiteSnapshot(
    val site: Site,
    val savedSearches: List<String> = emptyList(),
    val bookmarks: BookmarkLibrarySnapshot = BookmarkLibrarySnapshot(site),
    val poolBookmarks: List<PoolBookmark> = emptyList(),
    val readingProgress: List<ReadingProgress> = emptyList(),
    /** Null omits subscriptions. An included empty list can clear them in Replace. */
    val artistSubscriptions: List<ArtistSubscription>? = emptyList(),
    /** Null omits this Site's history. An empty list includes history with zero entries. */
    val browsingHistory: List<BrowsingHistoryEntry>? = null,
)

internal data class BackupAccount(
    val site: Site,
    val username: String,
    val key: String,
    val accountId: String? = null,
) {
    fun toCredentials() = Credentials(username, key, accountId?.takeIf { it.isNotBlank() })

    override fun toString(): String = "BackupAccount(site=$site)"

    companion object {
        fun fromCredentials(site: Site, credentials: Credentials): BackupAccount {
            require(credentials.isSignedIn)
            return BackupAccount(site, credentials.username, credentials.key, credentials.accountId)
        }
    }
}

internal data class BackupFileInfo(val schemaVersion: Int, val exportedAt: Long, val encrypted: Boolean)

internal sealed class BackupException(message: String) : Exception(message) {
    class UnsupportedSchemaVersion(val schemaVersion: Int) : BackupException("Unsupported Backup schema version")
    class MalformedBackup : BackupException("Malformed Backup")
    class PassphraseRequiredForAccounts : BackupException("A passphrase is required for Backup accounts")
    class PassphraseRequired : BackupException("A passphrase is required to open this Backup")
    class WrongPassphraseOrTampered : BackupException("Backup authentication failed")
    class CryptographyUnavailable : BackupException("Backup cryptography is unavailable")
}

internal fun malformedBackup(): Nothing = throw BackupException.MalformedBackup()
