package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.AppSettings
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BackupRestorePlanTest {
    @Test
    fun mergeAndReplaceDistinguishChangesSameCountUpdatesAndMatchingData() = runBlocking {
        val site = Site.E621
        val matching = planLibrary(site, 10L)
        val sameCountDifferent = matching.copy(
            bookmarks = BookmarkLibrarySnapshot(
                site,
                folders = matching.bookmarks.folders,
                bookmarks = listOf(PostBookmark(planPost(site, 10L, description = "updated"))),
            ),
            savedSearches = listOf("search-10", "search-extra"),
        )
        val store = FakePlanStore().apply {
            libraries[site] = matching
            savedSearches[site to null] = listOf("search-10")
            accounts.clear()
        }
        val coordinator = BackupRestoreCoordinator(store)

        val identical = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(
            sites = planSites(matching),
        )))))
        for (mode in RestoreMode.entries) {
            val plan = coordinator.plan(identical, RestoreOptions(mode))
            val sitePlan = plan.sites.getValue(site)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.postBookmarks)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.bookmarkFolders)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.poolBookmarks)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.readingProgress)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.artistSubscriptions)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.browsingHistory)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), sitePlan.savedSearches)
            assertFalse(plan.hasChanges)
            assertFalse(plan.hasUnknownImpact)
        }
        assertTrue(store.writes.isEmpty())

        val changed = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(
            sites = planSites(sameCountDifferent),
        )))))
        val replacePlan = coordinator.plan(changed, RestoreOptions(RestoreMode.REPLACE)).sites.getValue(site)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 1), replacePlan.postBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), replacePlan.poolBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 2, 2), replacePlan.savedSearches)

        val mergeWithNew = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(
            sites = planSites(planLibrary(site, 20L)),
        )))))
        val mergePlan = coordinator.plan(mergeWithNew, RestoreOptions(RestoreMode.MERGE)).sites.getValue(site)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 2), mergePlan.postBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 2), mergePlan.savedSearches)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun poolAndProgressPreviewDetectsOneChangedRowButIgnoresOrder() = runBlocking {
        val site = Site.E621
        val rows = (1L..100L).map { planLibrary(site, it) }
        val local = BackupSiteSnapshot(
            site = site,
            poolBookmarks = rows.map { it.poolBookmarks.single() },
            readingProgress = rows.map { it.readingProgress.single() },
        )
        val store = FakePlanStore().apply { libraries[site] = local }
        val coordinator = BackupRestoreCoordinator(store)

        suspend fun plan(incoming: BackupSiteSnapshot, mode: RestoreMode): BackupSiteRestorePlan {
            val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(
                sites = planSites(incoming),
            )))))
            return coordinator.plan(backup, RestoreOptions(mode)).sites.getValue(site)
        }

        val reordered = local.copy(
            poolBookmarks = local.poolBookmarks.reversed(),
            readingProgress = local.readingProgress.reversed(),
        )
        for (mode in RestoreMode.entries) {
            val impact = plan(reordered, mode)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 100, 100, 100), impact.poolBookmarks)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 100, 100, 100), impact.readingProgress)
        }

        val changed = reordered.copy(
            poolBookmarks = reordered.poolBookmarks.map { if (it.poolId == 50L) it.copy(name = "Changed", updatedAt = 200L) else it },
            readingProgress = reordered.readingProgress.map { if (it.poolId == 50L) it.copy(lastPostId = 500L, updatedAt = 200L) else it },
        )
        for (mode in RestoreMode.entries) {
            val impact = plan(changed, mode)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 100, 100, 100), impact.poolBookmarks)
            assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 100, 100, 100), impact.readingProgress)
        }
    }

    @Test
    fun emptyIncludedCategoriesClearInReplacePreserveInMergeAndOmissionsPreserveInBoth() = runBlocking {
        val local = planLibrary(Site.E621, 10L)
        val store = FakePlanStore().apply {
            libraries[Site.E621] = local
            savedSearches[Site.E621 to null] = listOf("local-search")
            accounts.clear()
        }
        val coordinator = BackupRestoreCoordinator(store)
        val raw = writeBackupJson(backupObject(
            "schemaVersion" to 1,
            "exportedAt" to 123L,
            "encrypted" to false,
            "payload" to backupObject(
                "sites" to backupObject(
                    Site.E621.id to encodeSiteSnapshot(Site.E621, BackupSiteSnapshot(Site.E621, browsingHistory = emptyList())),
                    Site.BLEP.id to encodeSiteSnapshot(Site.BLEP, BackupSiteSnapshot(Site.BLEP, browsingHistory = null)),
                    "future-site" to backupObject(),
                ),
            ),
        ))
        val prepared = coordinator.preview(coordinator.inspect(raw))

        val merge = coordinator.plan(prepared, RestoreOptions(RestoreMode.MERGE))
        assertEquals(setOf(Site.FLOOFGENS), merge.omittedSites)
        assertEquals(setOf("future-site"), merge.skippedSiteIds)
        val e621Merge = merge.sites.getValue(Site.E621)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 0, 1), e621Merge.postBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 0, 1), e621Merge.browsingHistory)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 0, 1), e621Merge.savedSearches)
        assertEquals(BackupImpactStatus.OMITTED, merge.sites.getValue(Site.BLEP).browsingHistory.status)

        val replace = coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE))
        val e621Replace = replace.sites.getValue(Site.E621)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.postBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.bookmarkFolders)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.poolBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.readingProgress)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.artistSubscriptions)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.browsingHistory)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), e621Replace.savedSearches)
        assertEquals(BackupImpactStatus.OMITTED, replace.sites.getValue(Site.BLEP).browsingHistory.status)
        assertEquals(BackupImpactStatus.UNCHANGED, replace.sites.getValue(Site.BLEP).postBookmarks.status)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun settingsTrackNotSelectedOmittedDownloadChangesAndClearedGuestPreferences() = runBlocking {
        val localSettings = BackupSettings.fromAppSettings(
            AppSettings(
                siteContent = mapOf(
                    Site.E621 to SiteContentSettings(safeOnly = true),
                    Site.FLOOFGENS to SiteContentSettings(safeOnly = false),
                ),
                downloadPreferences = DownloadPreferences(location = DownloadLocation.PRIVATE),
            ),
            mapOf(
                Site.E621 to SitePreferences(blocked = "keep-or-clear"),
                Site.FLOOFGENS to SitePreferences(blocked = "omitted-site-filter"),
            ),
        )
        val store = FakePlanStore().apply { settings = localSettings }
        val coordinator = BackupRestoreCoordinator(store)

        suspend fun previewSettings(settings: BackupSettings): PreparedBackup {
            val raw = writeBackupJson(backupObject(
                "schemaVersion" to 1, "exportedAt" to 123L, "encrypted" to false,
                "payload" to backupObject(
                    "sites" to backupObject(Site.E621.id to encodeSiteSnapshot(Site.E621, BackupSiteSnapshot(Site.E621))),
                    "settings" to settings.toBackupJson(),
                ),
            ))
            return coordinator.preview(coordinator.inspect(raw))
        }
        val omitted = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot()))))
        val omittedPlan = coordinator.plan(omitted, RestoreOptions(RestoreMode.REPLACE, applySettings = false))
        assertEquals(BackupImpactStatus.OMITTED, omittedPlan.settings.overall)
        assertEquals(BackupImpactStatus.OMITTED, omittedPlan.settings.downloadSettings)
        assertFalse(store.reads.contains("settings"))

        val incomingDownloadOnly = localSettings.copy(
            siteContent = mapOf(Site.E621 to SiteContentSettings(safeOnly = true)),
            guestPreferences = mapOf(Site.E621 to SitePreferences(blocked = "keep-or-clear")),
            download = DownloadPreferences(location = DownloadLocation.PICTURES),
        )
        val withDownload = previewSettings(incomingDownloadOnly)
        val unselected = coordinator.plan(withDownload, RestoreOptions(RestoreMode.MERGE, applySettings = false))
        assertEquals(BackupImpactStatus.NOT_SELECTED, unselected.settings.overall)
        assertEquals(BackupImpactStatus.NOT_SELECTED, unselected.sites.getValue(Site.E621).guestPreferencesImpact)
        assertFalse(store.reads.contains("settings"))

        val selectedDownload = coordinator.plan(withDownload, RestoreOptions(RestoreMode.REPLACE, applySettings = true))
        assertEquals(BackupImpactStatus.CHANGE, selectedDownload.settings.overall)
        assertEquals(BackupImpactStatus.CHANGE, selectedDownload.settings.downloadSettings)
        assertEquals(BackupImpactStatus.UNCHANGED, selectedDownload.sites.getValue(Site.E621).guestPreferencesImpact)
        assertEquals(BackupImpactStatus.UNCHANGED, selectedDownload.sites.getValue(Site.E621).siteContentImpact)

        val animationOnly = previewSettings(localSettings.copy(predictiveBackAnimation = false))
        val animationPlan = coordinator.plan(animationOnly, RestoreOptions(RestoreMode.MERGE, applySettings = true))
        assertEquals(BackupImpactStatus.CHANGE, animationPlan.settings.overall)
        assertEquals(BackupImpactStatus.UNCHANGED, animationPlan.settings.downloadSettings)

        val clearsGuest = localSettings.copy(siteContent = emptyMap(), guestPreferences = emptyMap())
        val guestClearBackup = previewSettings(clearsGuest)
        val guestClearPlan = coordinator.plan(guestClearBackup, RestoreOptions(RestoreMode.REPLACE, applySettings = true))
        assertEquals(BackupImpactStatus.CLEAR, guestClearPlan.settings.overall)
        assertEquals(BackupImpactStatus.CLEAR, guestClearPlan.sites.getValue(Site.E621).guestPreferencesImpact)
        assertEquals(BackupImpactStatus.OMITTED, guestClearPlan.sites.getValue(Site.E621).siteContentImpact)
        assertFalse(guestClearPlan.toString().contains("keep-or-clear"))
        assertFalse(guestClearPlan.basis.toString().contains("omitted-site-filter"))
    }

    @Test
    fun accountScopeAndTargetSavedSearchesAreCapturedAndSecretsStayRedacted() = runBlocking {
        val site = Site.E621
        val localAccount = Credentials("alice", "secret-local-key", "1")
        val incomingAccount = BackupAccount(site, "bob", "secret-incoming-key", "2")
        val store = FakePlanStore().apply {
            accounts[site] = localAccount
            savedSearches[site to "id:1"] = listOf("alice-only-query")
            savedSearches[site to "id:2"] = listOf("bob-existing-query")
            libraries[site] = planLibrary(site, 10L)
        }
        val coordinator = BackupRestoreCoordinator(store)
        val passphrase = "secret passphrase".toCharArray()
        val prepared = try {
            val payload = BackupPayload(123L, BackupSnapshot(
                sites = planSites(BackupSiteSnapshot(site, savedSearches = listOf("incoming-query"))),
                accounts = mapOf(site to incomingAccount),
            ))
            coordinator.preview(coordinator.inspect(encodeBackup(payload, passphrase)), passphrase)
        } finally {
            passphrase.fill('\u0000')
        }

        val mergePlan = coordinator.plan(prepared, RestoreOptions(RestoreMode.MERGE))
        val mergeSite = mergePlan.sites.getValue(site)
        assertEquals(BackupImpactStatus.UNCHANGED, mergeSite.account.status)
        assertTrue(mergeSite.preservesLocalAccount)
        assertFalse(mergeSite.accountScopeChanges)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 2), mergeSite.savedSearches)
        assertEquals("id:1", mergePlan.basis.sites.getValue(site).targetScope)

        val replacePlan = coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE))
        val replaceSite = replacePlan.sites.getValue(site)
        assertEquals(BackupImpactStatus.CHANGE, replaceSite.account.status)
        assertFalse(replaceSite.preservesLocalAccount)
        assertTrue(replaceSite.accountScopeChanges)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 1), replaceSite.savedSearches)
        val replaceBasis = replacePlan.basis.sites.getValue(site)
        assertEquals("id:1", replaceBasis.localScope)
        assertEquals(listOf("alice-only-query"), replaceBasis.localSavedSearches)
        assertEquals("id:2", replaceBasis.targetScope)
        assertEquals(listOf("bob-existing-query"), replaceBasis.targetSavedSearches)

        val rotatedKeyPayload = BackupPayload(123L, BackupSnapshot(
            sites = planSites(BackupSiteSnapshot(site, savedSearches = listOf("alice-only-query"))),
            accounts = mapOf(site to BackupAccount(site, "alice", "rotated-secret-key", "1")),
        ))
        val rotatedPassphrase = "secret".toCharArray()
        val rotated = try {
            coordinator.preview(coordinator.inspect(encodeBackup(rotatedKeyPayload, rotatedPassphrase)), rotatedPassphrase)
        } finally {
            rotatedPassphrase.fill('\u0000')
        }
        val rotatedPlan = coordinator.plan(rotated, RestoreOptions(RestoreMode.REPLACE)).sites.getValue(site)
        assertEquals(BackupImpactStatus.CHANGE, rotatedPlan.account.status)
        assertFalse(rotatedPlan.accountScopeChanges)
        assertEquals(BackupImpactStatus.UNCHANGED, rotatedPlan.savedSearches.status)

        val emptyAccounts = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(
            accounts = emptyMap(),
        )))))
        assertEquals(BackupImpactStatus.OMITTED, coordinator.plan(emptyAccounts, RestoreOptions(RestoreMode.REPLACE)).sites.getValue(site).account.status)

        val rendered = replacePlan.toString() + replacePlan.basis.toString()
        assertFalse(rendered.contains("secret-local-key"))
        assertFalse(rendered.contains("secret-incoming-key"))
        assertFalse(rendered.contains("alice-only-query"))
        assertFalse(rendered.contains("bob-existing-query"))
        assertFalse(rendered.contains("incoming-query"))
        assertFalse(rendered.contains("private-history-note"))
    }

    @Test
    fun unreadableStoresReportUnknownImpactWithoutFabricatedCountsAndRethrowCancellation() = runBlocking<Unit> {
        val site = Site.E621
        val store = FakePlanStore().apply {
            failLibrary += site
            failCredentials += site
            failSettings = true
        }
        val coordinator = BackupRestoreCoordinator(store)
        val incoming = BackupPayload(123L, BackupSnapshot(
            sites = planSites(planLibrary(site, 10L)),
            accounts = mapOf(site to BackupAccount(site, "bob", "key", "2")),
            settings = BackupSettings.fromAppSettings(AppSettings()),
        ))
        val passphrase = "pw".toCharArray()
        val prepared = try {
            coordinator.preview(coordinator.inspect(encodeBackup(incoming, passphrase)), passphrase)
        } finally {
            passphrase.fill('\u0000')
        }

        val mergePlan = coordinator.plan(prepared, RestoreOptions(RestoreMode.MERGE, applySettings = true))
        val mergeSite = mergePlan.sites.getValue(site)
        assertTrue(mergePlan.hasUnknownImpact)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNKNOWN, null, 1, null), mergeSite.postBookmarks)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNKNOWN, null, 1, null), mergeSite.browsingHistory)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNKNOWN, null, 1, null), mergeSite.account)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNKNOWN, null, 1, null), mergeSite.savedSearches)
        assertEquals(BackupImpactStatus.UNKNOWN, mergePlan.settings.overall)
        assertEquals(BackupImpactStatus.UNKNOWN, mergePlan.settings.downloadSettings)

        store.savedSearches[site to "id:2"] = listOf("search-10")
        val replacePlan = coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true)).sites.getValue(site)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNKNOWN, null, 1, null), replacePlan.account)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.UNCHANGED, 1, 1, 1), replacePlan.savedSearches)

        store.failLibrary.clear()
        store.cancelLibrary = site
        assertThrows(CancellationException::class.java) {
            runBlocking { coordinator.plan(prepared, RestoreOptions(RestoreMode.MERGE)) }
        }
    }

    @Test
    fun differsFromDetectsInterveningEditsAcrossLibraryTargetSearchesAccountAndSettings() = runBlocking {
        val site = Site.E621
        val store = FakePlanStore().apply {
            libraries[site] = planLibrary(site, 10L)
            accounts[site] = Credentials("alice", "k1", "1")
            savedSearches[site to "id:1"] = listOf("a")
            savedSearches[site to "id:2"] = listOf("b")
        }
        val coordinator = BackupRestoreCoordinator(store)
        val passphrase = "pw".toCharArray()
        val prepared = try {
            val payload = BackupPayload(123L, BackupSnapshot(
                sites = planSites(planLibrary(site, 20L)),
                accounts = mapOf(site to BackupAccount(site, "bob", "k2", "2")),
                settings = BackupSettings.fromAppSettings(AppSettings(showNotes = false)),
            ))
            coordinator.preview(coordinator.inspect(encodeBackup(payload, passphrase)), passphrase)
        } finally {
            passphrase.fill('\u0000')
        }

        val baseline = coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true))
        assertFalse(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true)).differsFrom(baseline))
        assertTrue(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = false)).differsFrom(baseline))

        store.savedSearches[site to "id:2"] = listOf("b", "concurrent")
        assertTrue(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true)).differsFrom(baseline))
        store.savedSearches[site to "id:2"] = listOf("b")

        store.libraries[site] = planLibrary(site, 10L).copy(
            bookmarks = BookmarkLibrarySnapshot(
                site,
                folders = listOf(BookmarkFolder(site, "folder-10", "Folder 10", 10L)),
                bookmarks = listOf(PostBookmark(planPost(site, 10L, description = "same-count-edit"), "folder-10")),
            ),
        )
        assertTrue(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true)).differsFrom(baseline))
        store.libraries[site] = planLibrary(site, 10L)

        store.settings = BackupSettings.fromAppSettings(AppSettings(showNotes = true, recordBrowsingHistory = false))
        assertTrue(coordinator.plan(prepared, RestoreOptions(RestoreMode.REPLACE, applySettings = true)).differsFrom(baseline))
    }
}

private fun planPost(site: Site, id: Long, description: String = "private-history-note") = Post(
    id = id, preview = "", sample = "", original = "", video = "", ext = "jpg",
    width = 20, height = 20, score = 0, favorites = 0, rating = "s", artists = emptyList(),
    tags = emptyList(), description = description, favorited = false, site = site,
)

private fun planSites(snapshot: BackupSiteSnapshot) = Site.entries.associateWith {
    if (it == snapshot.site) snapshot else BackupSiteSnapshot(it)
}

private fun planLibrary(site: Site, id: Long): BackupSiteSnapshot {
    val post = planPost(site, id)
    val folder = BookmarkFolder(site, "folder-$id", "Folder $id", id)
    return BackupSiteSnapshot(
        site = site,
        savedSearches = listOf("search-$id"),
        bookmarks = BookmarkLibrarySnapshot(site, listOf(folder), listOf(PostBookmark(post, folder.folderId))),
        poolBookmarks = listOf(PoolBookmark(site, id, "Pool $id", "", "series", 10, null, id, id)),
        readingProgress = listOf(ReadingProgress(site, id, id, 2, 10, false, id)),
        artistSubscriptions = listOf(ArtistSubscription(site, "artist_$id", id, id)),
        browsingHistory = listOf(BrowsingHistoryEntry(site, post, id)),
    )
}

private class FakePlanStore : BackupRestoreStore {
    val reads = mutableListOf<String>()
    val writes = mutableListOf<String>()
    val libraries = Site.entries.associateWith { BackupSiteSnapshot(it, browsingHistory = emptyList()) }.toMutableMap()
    val accounts = mutableMapOf<Site, Credentials>()
    val savedSearches = mutableMapOf<Pair<Site, String?>, List<String>>()
    var settings = BackupSettings.fromAppSettings(AppSettings())
    val failLibrary = mutableSetOf<Site>()
    val failCredentials = mutableSetOf<Site>()
    val failSavedSearches = mutableSetOf<Pair<Site, String?>>()
    var failSettings = false
    var cancelLibrary: Site? = null

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        reads += "library:${site.id}:$includeHistory"
        if (site == cancelLibrary) throw CancellationException("cancelled")
        if (site in failLibrary) throw IOException("library unreadable")
        val library = libraries.getValue(site)
        return if (includeHistory) library else library.copy(browsingHistory = null)
    }

    override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot =
        readLibrary(site, category == RestoreCategory.BROWSING_HISTORY)

    override suspend fun readAllSavedSearches(site: Site): List<String> = emptyList()

    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> {
        reads += "search:${site.id}:$scope"
        if ((site to scope) in failSavedSearches) throw IOException("searches unreadable")
        return savedSearches[site to scope].orEmpty()
    }

    override suspend fun readSettings(): BackupSettings {
        reads += "settings"
        if (failSettings) throw IOException("settings unreadable")
        return settings
    }

    override suspend fun readCredentials(site: Site): Credentials? {
        reads += "account:${site.id}"
        if (site in failCredentials) throw IOException("credentials unreadable")
        return accounts[site]
    }

    override suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        mode: RestoreMode,
        onCommitted: () -> Unit,
    ) {
        writes += "library:${after.site.id}:$category"
        onCommitted()
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        expected: BackupRestoreBasis,
        onCommitted: () -> Unit,
    ) {
        writes += "preferences"
        onCommitted()
    }

    override suspend fun reloadDownloadSettings(): DownloadSettingsReload =
        DownloadSettingsReload(this.settings.download, this.settings.download)

    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
        writes += "account:${site.id}"
        onCommitted()
    }
}
