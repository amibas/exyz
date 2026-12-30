package net.exyz.app.data

import net.exyz.app.model.AppSettings
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupReconciliationTest {
    @Test
    fun mergeUnionsCoverageAcrossDifferentBaselinesAndKeepsLocalOnlyArtists() {
        val site = Site.E621
        val local = BackupSiteSnapshot(site, artistSubscriptions = listOf(
            ArtistSubscription(site, "artist", 20, 105, setOf(107L)),
            ArtistSubscription(site, "local", 10, 20, setOf(21L)),
        ))
        val incoming = BackupSiteSnapshot(site, artistSubscriptions = listOf(
            ArtistSubscription(site, "artist", 30, 100, setOf(101L, 103L, 106L)),
            ArtistSubscription(site, "incoming", 40, 10, setOf(11L)),
        ))
        val merged = checkNotNull(reconcileSite(local, incoming, false).artistSubscriptions).associateBy { it.artistTag }
        assertEquals(ArtistSubscription(site, "artist", 20, 105, setOf(106L, 107L)), merged.getValue("artist"))
        assertEquals(setOf("artist", "local", "incoming"), merged.keys)
        val replaced = checkNotNull(reconcileSite(local, incoming, true).artistSubscriptions).associateBy { it.artistTag }
        assertEquals(setOf("artist", "incoming"), replaced.keys)
        assertEquals(ArtistSubscription(site, "artist", 30, 100, setOf(101L, 103L, 106L)), replaced.getValue("artist"))
    }

    @Test
    fun mergeResolvesLibraryConflictsWithinEachSiteAndReplaceUsesIncomingLibraries() {
        val localSites = Site.entries.associateWith { site ->
            BackupSiteSnapshot(
                site = site,
                savedSearches = listOf("local", "shared"),
                bookmarks = BookmarkLibrarySnapshot(
                    site,
                    folders = listOf(BookmarkFolder(site, "a", "Art", 1), BookmarkFolder(site, "b", "Other", 2)),
                    bookmarks = listOf(
                        PostBookmark(backupTestPost(site, 1, "local post")),
                        PostBookmark(backupTestPost(site, 2), "b"),
                        PostBookmark(backupTestPost(site, 3)),
                    ),
                ),
                poolBookmarks = listOf(pool(site, 1, "local", 20, 50), pool(site, 2, "local newer", 30, 80)),
                readingProgress = listOf(progress(site, 1, 2, 99), progress(site, 2, 9, 120)),
                artistSubscriptions = listOf(
                    ArtistSubscription(site, "artist_a", 20, if (site == Site.E621) 40 else null),
                    ArtistSubscription(site, "artist_b", 30, 202),
                ),
                browsingHistory = listOf(history(site, 1, 80), history(site, 2, 120)),
            )
        }
        val incomingSites = Site.entries.associateWith { site ->
            BackupSiteSnapshot(
                site = site,
                savedSearches = listOf("shared", "incoming", "incoming"),
                bookmarks = BookmarkLibrarySnapshot(
                    site,
                    folders = listOf(BookmarkFolder(site, "c", " aRT ", 5), BookmarkFolder(site, "d", "New", 6)),
                    bookmarks = listOf(
                        PostBookmark(backupTestPost(site, 1, "incoming post"), "c"),
                        PostBookmark(backupTestPost(site, 2), "d"),
                        PostBookmark(backupTestPost(site, 4), "d"),
                    ),
                ),
                poolBookmarks = listOf(pool(site, 1, "incoming newer", 40, 60), pool(site, 2, "old", 5, 70), pool(site, 3, "new", 5, 70)),
                readingProgress = listOf(progress(site, 1, 7, 99), progress(site, 2, 1, 130), progress(site, 3, 3, 130)),
                artistSubscriptions = listOf(
                    ArtistSubscription(site, " Artist A ", 10, if (site == Site.E621) 90 else 55),
                    ArtistSubscription(site, "ARTIST_B", 40, null),
                    ArtistSubscription(site, "artist_c", 70, 1),
                ),
                browsingHistory = listOf(history(site, 1, 200), history(site, 2, 100), history(site, 3, 120)),
            )
        }
        val local = LocalBackupState(BackupSnapshot(sites = localSites))
        val incoming = BackupPayload(1, BackupSnapshot(sites = incomingSites))
        val merged = reconcileBackup(local, incoming).snapshot.sites
        val replaced = reconcileBackup(local, incoming, RestoreOptions(RestoreMode.REPLACE)).snapshot.sites

        for (site in Site.entries) {
            val union = merged.getValue(site)
            assertEquals(listOf("a", "b", "d"), union.bookmarks.folders.map { it.folderId })
            assertEquals(mapOf(1L to "a", 2L to "b", 3L to null, 4L to "d"),
                union.bookmarks.bookmarks.associate { it.post.id to it.folderId })
            assertEquals("local post", union.bookmarks.bookmarks.first().post.description)
            assertEquals(listOf(
                pool(site, 1, "incoming newer", 20, 60), pool(site, 2, "local newer", 5, 80), pool(site, 3, "new", 5, 70),
            ), union.poolBookmarks)
            assertEquals(listOf(progress(site, 1, 2, 99), progress(site, 2, 1, 130), progress(site, 3, 3, 130)), union.readingProgress)
            assertEquals(listOf(
                ArtistSubscription(site, "artist_c", 70, 1), ArtistSubscription(site, "artist_b", 30, 202),
                ArtistSubscription(site, "artist_a", 10, if (site == Site.E621) 90 else 55),
            ), union.artistSubscriptions)
            assertEquals(listOf(history(site, 1, 200), history(site, 3, 120), history(site, 2, 120)), union.browsingHistory)
            assertEquals(listOf("local", "shared", "incoming"), union.savedSearches)

            val replacement = replaced.getValue(site)
            val source = incomingSites.getValue(site)
            assertEquals(source.bookmarks, replacement.bookmarks)
            assertEquals(source.poolBookmarks, replacement.poolBookmarks)
            assertEquals(source.readingProgress, replacement.readingProgress)
            assertEquals(listOf(
                ArtistSubscription(site, "artist_c", 70, 1), ArtistSubscription(site, "artist_b", 40),
                ArtistSubscription(site, "artist_a", 10, if (site == Site.E621) 90 else 55),
            ), replacement.artistSubscriptions)
            assertEquals(listOf(history(site, 1, 200), history(site, 3, 120), history(site, 2, 100)), replacement.browsingHistory)
            assertEquals(listOf("shared", "incoming"), replacement.savedSearches)
        }
    }

    @Test
    fun omittedHistoryPreservesEachSiteAndIncludedHistoryIsBoundedOrCleared() {
        val localSites = Site.entries.associateWith { site ->
            BackupSiteSnapshot(site, browsingHistory = (1L..500L).reversed().map { history(site, it, it) })
        }
        val local = LocalBackupState(BackupSnapshot(sites = localSites))
        val incoming = BackupPayload(1, BackupSnapshot(sites = mapOf(
            Site.E621 to BackupSiteSnapshot(Site.E621, browsingHistory = (501L..1001L).map { history(Site.E621, it, it) }),
            Site.BLEP to BackupSiteSnapshot(Site.BLEP),
        )))
        for (mode in RestoreMode.entries) {
            val sites = reconcileBackup(local, incoming, RestoreOptions(mode)).snapshot.sites
            val e621 = sites.getValue(Site.E621).browsingHistory.orEmpty()
            assertEquals((502L..1001L).reversed().toList(), e621.map { it.postId })
            assertEquals(localSites.getValue(Site.BLEP).browsingHistory, sites.getValue(Site.BLEP).browsingHistory)
        }
        val empty = BackupPayload(1, BackupSnapshot(sites = Site.entries.associateWith { BackupSiteSnapshot(it, browsingHistory = emptyList()) }))
        assertEquals(localSites, reconcileBackup(local, empty).snapshot.sites)
        val replaced = reconcileBackup(local, empty, RestoreOptions(RestoreMode.REPLACE)).snapshot.sites
        for (site in Site.entries) assertEquals(emptyList<BrowsingHistoryEntry>(), replaced.getValue(site).browsingHistory)
    }

    @Test
    fun settingsAndSiteAccountsFollowIndependentRestoreChoices() {
        val localSettings = BackupSettings.fromAppSettings(
            AppSettings(activeSite = Site.E621, showNotes = false),
            mapOf(Site.E621 to SitePreferences(blocked = "local")),
        )
        val incomingSettings = BackupSettings.fromAppSettings(
            AppSettings(activeSite = Site.BLEP, siteContent = mapOf(Site.BLEP to SiteContentSettings(safeOnly = false))),
            mapOf(Site.BLEP to SitePreferences(blocked = "incoming")),
        )
        val localE621 = BackupAccount(Site.E621, "local", "local-key")
        val localBlep = BackupAccount(Site.BLEP, "local-blep", "local-blep-key")
        val incomingE621 = BackupAccount(Site.E621, "incoming", "incoming-key")
        val incomingBlep = BackupAccount(Site.BLEP, "incoming-blep", "incoming-blep-key", "27")
        val local = LocalBackupState(BackupSnapshot(settings = localSettings, accounts = mapOf(Site.E621 to localE621)))
        val incoming = BackupPayload(1, BackupSnapshot(
            settings = incomingSettings, accounts = mapOf(Site.E621 to incomingE621, Site.BLEP to incomingBlep),
        ))

        val merged = reconcileBackup(local, incoming).snapshot
        assertEquals(localSettings, merged.settings)
        assertEquals(mapOf(Site.E621 to localE621, Site.BLEP to incomingBlep), merged.accounts)
        val replaced = reconcileBackup(local, incoming, RestoreOptions(RestoreMode.REPLACE)).snapshot
        assertEquals(incomingSettings, replaced.settings)
        assertEquals(incoming.snapshot.accounts, replaced.accounts)
        assertEquals(incomingSettings, reconcileBackup(local, incoming, RestoreOptions(RestoreMode.MERGE, true)).snapshot.settings)
        assertEquals(localSettings, reconcileBackup(local, incoming, RestoreOptions(RestoreMode.REPLACE, false)).snapshot.settings)

        val signedIn = LocalBackupState(local.snapshot.copy(accounts = mapOf(Site.E621 to localE621, Site.BLEP to localBlep)))
        val partial = BackupPayload(1, BackupSnapshot(accounts = mapOf(Site.E621 to incomingE621)))
        assertEquals(mapOf(Site.E621 to incomingE621, Site.BLEP to localBlep),
            reconcileBackup(signedIn, partial, RestoreOptions(RestoreMode.REPLACE)).snapshot.accounts)
        for (mode in RestoreMode.entries) {
            val omissions = reconcileBackup(signedIn, BackupPayload(1, BackupSnapshot()), RestoreOptions(mode)).snapshot
            assertEquals(signedIn.snapshot.accounts, omissions.accounts)
            assertEquals(localSettings, omissions.settings)
        }
    }

    @Test
    fun omittedSiteKeepsItsLibrarySearchesAndCredentialsInBothModes() {
        val site = Site.BLEP
        val kept = BackupSiteSnapshot(
            site,
            savedSearches = listOf("existing search"),
            bookmarks = BookmarkLibrarySnapshot(
                site, listOf(BookmarkFolder(site, "kept", "Kept", 1L)),
                listOf(PostBookmark(backupTestPost(site, 1L), "kept")),
            ),
            poolBookmarks = listOf(pool(site, 1L, "Kept", 1L, 2L)),
            readingProgress = listOf(progress(site, 1L, 9, 3L)),
            artistSubscriptions = listOf(ArtistSubscription(site, "artist", 4L)),
            browsingHistory = listOf(history(site, 1L, 5L)),
        )
        val localAccount = BackupAccount(site, "local", "local-key")
        val local = LocalBackupState(BackupSnapshot(
            sites = mapOf(Site.E621 to BackupSiteSnapshot(Site.E621), site to kept),
            accounts = mapOf(site to localAccount),
        ))
        val included = BackupSiteSnapshot(Site.E621, savedSearches = listOf("incoming"))
        val imported = BackupPayload(123, BackupSnapshot(
            sites = mapOf(Site.E621 to included),
            accounts = mapOf(site to BackupAccount(site, "incoming", "incoming-key")),
        ))

        for (mode in RestoreMode.entries) {
            val result = reconcileBackup(local, imported, RestoreOptions(mode)).snapshot
            assertEquals(kept, result.sites[site])
            assertEquals(localAccount, result.accounts?.get(site))
            assertEquals(included.savedSearches, result.sites[Site.E621]?.savedSearches)
        }
    }

    private fun pool(site: Site, id: Long, name: String, created: Long, updated: Long) =
        PoolBookmark(site, id, name, "", "series", 5, null, created, updated)

    private fun progress(site: Site, id: Long, page: Int, updated: Long) =
        ReadingProgress(site, id, 15, page, 20, false, updated)

    private fun history(site: Site, id: Long, viewedAt: Long) =
        BrowsingHistoryEntry(site, backupTestPost(site, id, "view at $viewedAt"), viewedAt)
}
