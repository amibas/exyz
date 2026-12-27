package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import net.exyz.app.model.AppSettings
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.ui.account.readBackupDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.charset.CharacterCodingException

class BackupRestoreCoordinatorTest {
    @Test
    fun documentReadEnforcesTheByteLimitAndStrictUtf8() {
        val utf8 = "\"书签\"".encodeToByteArray()
        assertEquals("\"书签\"", readBackupDocument(utf8.inputStream(), maxBytes = 8))
        assertThrows(BackupException.MalformedBackup::class.java) {
            readBackupDocument(utf8.inputStream(), maxBytes = 7)
        }
        assertThrows(CharacterCodingException::class.java) {
            readBackupDocument(byteArrayOf(0xC2.toByte()).inputStream(), maxBytes = 1)
        }
    }

    @Test
    fun exportReadsAllSitesAndOnlyReadsOptedInHistoryAndAccounts() = runBlocking {
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store, now = { 123L })
        assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) {
            runBlocking { coordinator.export(BackupExportOptions(includeAccounts = true)) }
        }
        assertTrue(store.reads.isEmpty())

        val plain = coordinator.export(BackupExportOptions(includeHistory = false))
        val omitted = decodeBackup(plain)
        assertEquals(123L, omitted.exportedAt)
        assertEquals(Site.entries.toSet(), omitted.snapshot.sites.keys)
        assertFalse(omitted.encrypted)
        assertNull(omitted.snapshot.accounts)
        assertTrue(omitted.snapshot.sites.values.all { it.browsingHistory == null })
        assertEquals(listOf("e621-search"), omitted.snapshot.sites.getValue(Site.E621).savedSearches)
        assertEquals(listOf("blep-search"), omitted.snapshot.sites.getValue(Site.BLEP).savedSearches)
        assertEquals(listOf("floofgens-search"), omitted.snapshot.sites.getValue(Site.FLOOFGENS).savedSearches)
        assertEquals(listOf("library:e621:false", "search:e621", "library:blep:false", "search:blep",
            "library:floofgens:false", "search:floofgens", "settings"), store.reads)

        val passphrase = "test phrase".toCharArray()
        try {
            val optional = coordinator.export(BackupExportOptions(), passphrase)
            assertTrue(inspectBackup(optional).encrypted)
            assertNull(decodeBackup(optional, passphrase).snapshot.accounts)

            store.reads.clear()
            val encrypted = coordinator.export(BackupExportOptions(includeAccounts = true), passphrase)
            val included = decodeBackup(encrypted, passphrase)
            assertTrue(included.encrypted)
            assertEquals("test-blep-key", included.snapshot.accounts?.get(Site.BLEP)?.key)
            assertEquals("test-floofgens-key", included.snapshot.accounts?.get(Site.FLOOFGENS)?.key)
            assertEquals("test-e621-key", included.snapshot.accounts?.get(Site.E621)?.key)
            assertEquals(
                setOf("library:e621:true", "library:blep:true", "library:floofgens:true", "search:e621", "search:blep",
                    "search:floofgens", "account:e621", "account:blep", "account:floofgens", "settings"),
                store.reads.toSet(),
            )
            assertEquals(listOf(2L), included.snapshot.sites.getValue(Site.BLEP).browsingHistory?.map { it.post.id })
        } finally {
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun invalidFilesAndWrongPassphraseLeaveEveryLocalStoreUntouched() = runBlocking {
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        val passphrase = "correct".toCharArray()
        val wrong = "wrong".toCharArray()
        try {
            val payload = BackupPayload(123L, BackupSnapshot())
            val plain = encodeBackup(payload)
            val encrypted = encodeBackup(payload, passphrase)
            assertThrows(BackupException.MalformedBackup::class.java) {
                runBlocking { coordinator.inspect("{malformed}") }
            }
            assertThrows(BackupException.UnsupportedSchemaVersion::class.java) {
                runBlocking { coordinator.inspect(plain.replace("\"schemaVersion\":1", "\"schemaVersion\":2")) }
            }
            assertThrows(BackupException.MalformedBackup::class.java) {
                runBlocking {
                    coordinator.preview(coordinator.inspect(plain.replace("\"poolBookmarks\"", "\"unknown\"")))
                }
            }
            val file = coordinator.inspect(encrypted)
            assertTrue(file.info.encrypted)
            assertThrows(BackupException.WrongPassphraseOrTampered::class.java) {
                runBlocking { coordinator.preview(file, wrong) }
            }
            assertEquals(123L, coordinator.preview(file, passphrase).summary.exportedAt)
            assertTrue(store.reads.isEmpty())
            assertTrue(store.writes.isEmpty())
        } finally {
            passphrase.fill('\u0000')
            wrong.fill('\u0000')
        }
    }

    @Test
    fun mergeRestoresAllSitesAndResealsOnlyAccountsThatWereSignedOut() = runBlocking {
        val store = FakeBackupStore().apply {
            accounts.remove(Site.BLEP)
            Site.entries.forEach { libraries[it] = library(it, 10) }
            savedSearches[Site.E621 to "e621"] = listOf("local-e621")
            savedSearches[Site.BLEP to null] = listOf("local-blep")
            savedSearches[Site.BLEP to "id:42"] = listOf("earlier-blep")
        }
        val coordinator = BackupRestoreCoordinator(store)
        val prepared = prepare(coordinator, importedAccounts = Site.entries.toSet())
        var result: BackupRestoreResult? = null
        coordinator.restore(prepared, RestoreOptions()) { restored ->
            assertEquals("import-blep", store.accounts[Site.BLEP]?.username)
            assertEquals(setOf("account:blep"), store.writes.filter { it.startsWith("account:") }.toSet())
            result = restored
        }

        for (site in Site.entries) {
            val data = store.libraries.getValue(site)
            assertEquals(setOf(10L, 20L), data.bookmarks.bookmarks.map { it.post.id }.toSet())
            assertEquals(setOf("folder-10", "folder-20"), data.bookmarks.folders.map { it.folderId }.toSet())
            assertEquals(setOf(10L, 20L), data.poolBookmarks.map { it.poolId }.toSet())
            assertEquals(setOf(10L, 20L), data.readingProgress.map { it.poolId }.toSet())
            assertEquals(setOf("artist_10", "artist_20"), data.artistSubscriptions.map { it.artistTag }.toSet())
            val historyIds = if (site == Site.BLEP) setOf(10L) else setOf(10L, 20L)
            assertEquals(historyIds, data.browsingHistory?.map { it.postId }?.toSet())
        }
        assertEquals(listOf("local-e621", "search-20"), store.savedSearches[Site.E621 to "e621"])
        assertEquals(listOf("local-blep", "earlier-blep", "search-20"), store.savedSearches[Site.BLEP to "id:42"])
        assertEquals("e621", store.accounts[Site.E621]?.username)
        assertEquals("import-blep-key", result?.sites?.get(Site.BLEP)?.credentials?.key)
        assertEquals("e621", result?.sites?.get(Site.E621)?.credentials?.username)
        assertEquals(listOf("local-blep", "earlier-blep", "search-20"), result?.sites?.get(Site.BLEP)?.savedSearches)
        assertEquals(Site.E621, store.settings.activeSite)
        assertNull(result?.settings)
    }

    @Test
    fun replaceRestoresSettingsAndKeepsCredentialsAndHistoryOmittedFromBackup() = runBlocking {
        val store = FakeBackupStore().apply {
            Site.entries.forEach { libraries[it] = library(it, 10) }
            savedSearches[Site.BLEP to "blep"] = listOf("discarded-search")
        }
        val coordinator = BackupRestoreCoordinator(store)
        val prepared = prepare(coordinator, importedAccounts = setOf(Site.E621))
        coordinator.restore(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = false)) {
            assertNull(it.settings)
            assertEquals(Site.E621, store.settings.activeSite)
        }
        coordinator.restore(prepared, RestoreOptions(RestoreMode.REPLACE)) {
            assertEquals(Site.BLEP, it.settings?.activeSite)
            assertEquals("blocked", store.settings.guestPreferences[Site.BLEP]?.blocked)
            assertEquals(listOf("search-20"), it.sites.getValue(Site.BLEP).savedSearches)
        }

        for (site in Site.entries) {
            val expected = library(site, 20, includeHistory = site != Site.BLEP)
            val actual = store.libraries.getValue(site)
            if (site == Site.BLEP) {
                assertEquals(listOf(10L), actual.browsingHistory?.map { it.postId })
                assertEquals(expected.copy(browsingHistory = actual.browsingHistory), actual)
            } else {
                assertEquals(expected, actual)
            }
        }
        assertEquals("import-e621", store.accounts[Site.E621]?.username)
        assertEquals("blep", store.accounts[Site.BLEP]?.username)
        assertEquals(listOf("search-20"), store.savedSearches[Site.BLEP to "blep"])
        assertEquals(Site.BLEP, store.settings.activeSite)
        assertEquals(1, store.writes.count { it == "account:e621" })
        assertFalse(store.writes.contains("account:blep"))
    }

    @Test
    fun interruptedRestoreRefreshesTheCommittedAccountAndItsActualSavedSearchesBeforeRetry() = runBlocking {
        val store = FakeBackupStore().apply {
            failPreferences = true
            savedSearches[Site.E621 to "id:42"] = listOf("previous account searches")
        }
        val coordinator = BackupRestoreCoordinator(store)
        val backup = prepare(coordinator, importedAccounts = setOf(Site.E621))
        val options = RestoreOptions(RestoreMode.REPLACE)
        var failedRestore: BackupRestoreResult? = null
        assertThrows(IOException::class.java) {
            runBlocking { coordinator.restore(backup, options) { failedRestore = it } }
        }
        val partial = checkNotNull(failedRestore)
        val active = partial.sites.getValue(Site.E621)
        assertEquals("import-e621", active.credentials?.username)
        assertEquals(listOf("previous account searches"), active.savedSearches)
        assertEquals(Site.E621, partial.settings?.activeSite)
        val library = store.libraries.getValue(Site.E621).bookmarks
        assertEquals(listOf(20L to "folder-20"), library.bookmarks.map { it.post.id to it.folderId })

        store.failPreferences = false
        coordinator.restore(backup, options) { result ->
            val active = result.sites.getValue(Site.E621)
            assertEquals("import-e621", active.credentials?.username)
            assertEquals(listOf("search-20"), active.savedSearches)
            assertEquals(Site.BLEP, result.settings?.activeSite)
        }
    }

    @Test
    fun partialEncryptedBackupLeavesOmittedSiteUntouchedEvenWhenApplyingSettings() = runBlocking {
        val archived = Site.E621
        val omitted = Site.FLOOFGENS
        val keptContent = SiteContentSettings(safeOnly = false)
        val keptGuest = SitePreferences(blocked = "keep filters")
        val restoredGuest = SitePreferences(blocked = "restore filters")
        val restoredContent = SiteContentSettings(safeOnly = false)
        val archivedSettings = BackupSettings.fromAppSettings(
            AppSettings(showNotes = false, siteContent = mapOf(archived to restoredContent, Site.BLEP to SiteContentSettings())),
            mapOf(archived to restoredGuest),
        )
        val body = backupObject(
            "sites" to backupObject(
                archived.id to encodeSiteSnapshot(archived, library(archived, 20L)),
                Site.BLEP.id to encodeSiteSnapshot(Site.BLEP, library(Site.BLEP, 20L)),
            ),
            "accounts" to backupObject(),
            "settings" to archivedSettings.toBackupJson(),
        )
        val passphrase = "restore phrase".toCharArray()
        try {
            val raw = writeBackupJson(encryptBackup(BackupFileInfo(1, 123, true), body, passphrase))
            for (mode in RestoreMode.entries) {
                val keptLibrary = library(omitted, 10L)
                val store = FakeBackupStore().apply {
                    libraries[omitted] = keptLibrary
                    savedSearches[omitted to "floofgens"] = listOf("keep searches")
                    settings = BackupSettings.fromAppSettings(
                        AppSettings(siteContent = mapOf(omitted to keptContent)), mapOf(omitted to keptGuest),
                    )
                }
                val coordinator = BackupRestoreCoordinator(store)
                val prepared = coordinator.preview(coordinator.inspect(raw), passphrase)
                assertEquals(setOf(omitted), prepared.summary.omittedSites)
                assertEquals(setOf(archived, Site.BLEP), prepared.summary.perSite.keys)
                assertEquals(0, prepared.summary.totals.accounts)

                coordinator.restore(prepared, RestoreOptions(mode, applySettings = true)) { result ->
                    assertEquals(listOf("search-20"), result.sites.getValue(archived).savedSearches)
                }

                assertEquals(keptLibrary, store.libraries[omitted])
                assertEquals(listOf("keep searches"), store.savedSearches[omitted to "floofgens"])
                assertEquals("test-floofgens-key", store.accounts[omitted]?.key)
                assertEquals(keptContent, store.settings.siteContent[omitted])
                assertEquals(keptGuest, store.settings.guestPreferences[omitted])
                assertEquals(restoredContent, store.settings.siteContent[archived])
                assertEquals(restoredGuest, store.settings.guestPreferences[archived])
                assertFalse(store.settings.showNotes)
                assertEquals(listOf("library:e621", "library:blep", "preferences"), store.writes)
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private suspend fun prepare(coordinator: BackupRestoreCoordinator, importedAccounts: Set<Site>): PreparedBackup {
        val passphrase = "restore phrase".toCharArray()
        try {
            val snapshot = BackupSnapshot(
                sites = Site.entries.associateWith { library(it, 20, includeHistory = it != Site.BLEP) },
                accounts = importedAccounts.associateWith { BackupAccount(it, "import-${it.id}", "import-${it.id}-key", "42") },
                settings = BackupSettings.fromAppSettings(
                    AppSettings(activeSite = Site.BLEP, showNotes = false),
                    mapOf(Site.BLEP to SitePreferences(blocked = "blocked")),
                ),
            )
            return coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, snapshot), passphrase)), passphrase)
        } finally {
            passphrase.fill('\u0000')
        }
    }
}

private fun backupPost(site: Site, id: Long) = Post(
    id = id, preview = "", sample = "", original = "", video = "", ext = "jpg",
    width = 20, height = 20, score = 0, favorites = 0, rating = "s", artists = emptyList(),
    tags = emptyList(), description = "", favorited = false, site = site,
)

private fun library(site: Site, id: Long, includeHistory: Boolean = true): BackupSiteSnapshot {
    val post = backupPost(site, id)
    val folder = BookmarkFolder(site, "folder-$id", "Folder $id", id)
    return BackupSiteSnapshot(
        site = site,
        savedSearches = listOf("search-$id"),
        bookmarks = BookmarkLibrarySnapshot(site, listOf(folder), listOf(PostBookmark(post, folder.folderId))),
        poolBookmarks = listOf(PoolBookmark(site, id, "Pool $id", "", "series", 10, null, id, id)),
        readingProgress = listOf(ReadingProgress(site, id, id, 2, 10, false, id)),
        artistSubscriptions = listOf(ArtistSubscription(site, "artist_$id", id, id)),
        browsingHistory = if (includeHistory) listOf(BrowsingHistoryEntry(site, post, id)) else null,
    )
}

private class FakeBackupStore : BackupRestoreStore {
    val reads = mutableListOf<String>()
    val writes = mutableListOf<String>()
    val libraries = Site.entries.associateWith { site ->
        BackupSiteSnapshot(site, browsingHistory = listOf(BrowsingHistoryEntry(site, backupPost(site, 2), 10)))
    }.toMutableMap()
    val accounts = Site.entries.associateWith { Credentials(it.id, "test-${it.id}-key") }.toMutableMap()
    val savedSearches = mutableMapOf<Pair<Site, String?>, List<String>>()
    var settings = BackupSettings.fromAppSettings(AppSettings())
    var failPreferences = false

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        reads += "library:${site.id}:$includeHistory"
        val library = libraries.getValue(site)
        return if (includeHistory) library else library.copy(browsingHistory = null)
    }

    override suspend fun readAllSavedSearches(site: Site): List<String> {
        reads += "search:${site.id}"
        return listOf("${site.id}-search")
    }

    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> {
        reads += "search:${site.id}:$scope"
        return savedSearches[site to scope].orEmpty()
    }

    override suspend fun readSettings(): BackupSettings {
        reads += "settings"
        return settings
    }

    override suspend fun readCredentials(site: Site): Credentials? {
        reads += "account:${site.id}"
        return accounts[site]
    }

    override suspend fun replaceLibrary(before: BackupSiteSnapshot, after: BackupSiteSnapshot) {
        writes += "library:${after.site.id}"
        val current = libraries.getValue(after.site)
        libraries[after.site] = after.copy(browsingHistory = after.browsingHistory ?: current.browsingHistory)
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
    ) {
        writes += "preferences"
        if (failPreferences) throw IOException("storage")
        if (settings != null) {
            val current = this.settings
            val guests = current.guestPreferences.filterKeys { it !in includedSites } + settings.guestPreferences.filterKeys { it in includedSites }
            this.settings = BackupSettings.fromAppSettings(settings.applyTo(current.applyTo(AppSettings()), includedSites), guests)
        }
        for ((site, searches) in savedSearches) this.savedSearches[site to searches.scope] = searches.queries
    }

    override suspend fun saveCredentials(site: Site, credentials: Credentials) {
        writes += "account:${site.id}"
        accounts[site] = credentials
    }
}
