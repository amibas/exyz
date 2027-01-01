package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun missingArtistCategoryAndMissingSitePreserveLocalCoverageInBothModes() = runBlocking {
        val incoming = """{
            "schemaVersion":1,"exportedAt":100,"encrypted":false,
            "payload":{"sites":{"e621":{
                "bookmarkFolders":[],"postBookmarks":[],"poolBookmarks":[],"readingProgress":[],"savedSearches":[]
            }}}
        }"""
        for (mode in RestoreMode.entries) {
            val store = FakeBackupStore()
            val coordinator = BackupRestoreCoordinator(store)
            val local = Site.entries.associateWith { listOf(ArtistSubscription(it, "artist", 30, 100, setOf(102L))) }
            for ((site, artists) in local) store.libraries[site] = BackupSiteSnapshot(site, artistSubscriptions = artists)
            val backup = coordinator.preview(coordinator.inspect(incoming))
            val plan = coordinator.plan(backup, RestoreOptions(mode))
            assertEquals(BackupImpactStatus.OMITTED, plan.sites.getValue(Site.E621).artistSubscriptions.status)
            val result = coordinator.restore(plan) {}.report
            assertTrue(result.complete)
            assertEquals(setOf(Site.BLEP, Site.FLOOFGENS), result.omittedSites)
            assertEquals(RestoreOutcome(RestoreStatus.OMITTED), result.outcomes[RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, Site.E621)])
            assertEquals(local, store.libraries.mapValues { it.value.artistSubscriptions })
        }
    }

    @Test
    fun explicitEmptyArtistCategoryClearsOnlyInReplace() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore()
        val artist = ArtistSubscription(site, "artist", 30, 100, setOf(102L))
        store.libraries[site] = BackupSiteSnapshot(site, artistSubscriptions = listOf(artist))
        val coordinator = BackupRestoreCoordinator(store)
        val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(1, BackupSnapshot()))))
        val merged = coordinator.restore(coordinator.plan(backup)) {}.report
        assertTrue(merged.complete)
        assertEquals(listOf(artist), store.libraries.getValue(site).artistSubscriptions)
        val plan = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE))
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CLEAR, 1, 0, 0), plan.sites.getValue(site).artistSubscriptions)
        assertTrue(coordinator.restore(plan) {}.report.complete)
        assertEquals(emptyList<ArtistSubscription>(), store.libraries.getValue(site).artistSubscriptions)
    }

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
    fun unchangedRestoreDistinguishesMatchingFromUnselectedAndOmitted() = runBlocking {
        val store = FakeBackupStore().apply {
            for (site in Site.entries) {
                libraries[site] = library(site, 20)
                savedSearches[site to site.id] = listOf("search-20")
            }
        }
        val coordinator = BackupRestoreCoordinator(store)
        val prepared = prepare(coordinator, emptySet())
        val report = coordinator.restore(prepared, RestoreOptions()) {}
        assertTrue(report.complete)
        assertFalse(report.changed)
        assertTrue(store.writes.isEmpty())
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 1, 1), report.outcomes[RestoreTarget(RestoreCategory.POST_BOOKMARKS, Site.E621)])
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 1), report.outcomes[RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.E621)])
        assertEquals(RestoreStatus.OMITTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.BROWSING_HISTORY, Site.BLEP)).status)
        assertEquals(RestoreStatus.OMITTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, Site.E621)).status)
        assertEquals(RestoreStatus.UNSELECTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.UNSELECTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertEquals(0, store.reloadCalls)
    }

    @Test
    fun emptyIncludedBookmarksClearBothListsAndAnOmittedHistoryStaysIntact() = runBlocking {
        val store = FakeBackupStore().apply { libraries[Site.E621] = library(Site.E621, 10) }
        val coordinator = BackupRestoreCoordinator(store)
        val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot()))))
        val options = RestoreOptions(RestoreMode.REPLACE)
        val result = coordinator.restore(backup, options) {}
        assertTrue(result.complete)
        assertEquals(BookmarkLibrarySnapshot(Site.E621), store.libraries.getValue(Site.E621).bookmarks)
        assertEquals(listOf(10L), store.libraries.getValue(Site.E621).browsingHistory?.map { it.postId })
        val posts = RestoreTarget(RestoreCategory.POST_BOOKMARKS, Site.E621)
        assertEquals(RestoreOutcome(RestoreStatus.RESTORED, 0, 0), result.outcomes[posts])
        assertEquals(RestoreStatus.OMITTED, result.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        val repeat = coordinator.restore(backup, options) {}
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 0, 0), repeat.outcomes[posts])
        assertFalse(repeat.changed)
    }

    @Test
    fun unreadableInitialLibraryCannotBeReportedAsEmptyOrRestored() = runBlocking {
        val store = FakeBackupStore().apply { unreadable = Site.E621 }
        val coordinator = BackupRestoreCoordinator(store)
        val prepared = prepare(coordinator, emptySet())
        val result = coordinator.restore(prepared, RestoreOptions(RestoreMode.REPLACE)) {}
        assertFalse(result.complete)
        assertFalse(result.changed)
        assertEquals(RestoreOutcome(RestoreStatus.UNKNOWN), result.outcomes[RestoreTarget(RestoreCategory.POST_BOOKMARKS, Site.E621)])
        assertEquals(RestoreOutcome(RestoreStatus.NOT_ATTEMPTED), result.outcomes[RestoreTarget(RestoreCategory.POST_BOOKMARKS, Site.BLEP)])
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun retryRecoversProgressWhileAnotherCategoryOnTheSameSiteRemainsUnreadable() = runBlocking {
        val site = Site.E621
        val posts = RestoreTarget(RestoreCategory.POST_BOOKMARKS, site)
        val progress = RestoreTarget(RestoreCategory.READING_PROGRESS, site)
        val artists = RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, site)
        val incoming = library(site, 20)
        val sites = Site.entries.associateWith { if (it == site) incoming else BackupSiteSnapshot(it) }
        val backup = PreparedBackup.decode(encodeBackup(BackupPayload(123, BackupSnapshot(sites))), null)
        for (mode in RestoreMode.entries) {
            val store = FakeBackupStore().apply { failLibrary = progress }
            val localHistory = checkNotNull(store.libraries.getValue(site).browsingHistory)
            val coordinator = BackupRestoreCoordinator(store)
            val first = coordinator.restore(coordinator.plan(backup, RestoreOptions(mode))) {}
            assertEquals(RestoreStatus.RESTORED, first.report.outcomes.getValue(posts).status)
            assertEquals(RestoreStatus.FAILED, first.report.outcomes.getValue(progress).status)

            store.failLibrary = null
            store.unreadableTargets += setOf(posts, artists)
            val retry = coordinator.restore(first.plan, first.report) {}
            assertFalse(retry.needsConfirmation)
            assertTrue(retry.report.outcomes.getValue(posts).skipped)
            assertEquals(RestoreOutcome(RestoreStatus.UNKNOWN), retry.report.outcomes[artists])
            assertEquals(RestoreOutcome(RestoreStatus.RESTORED, 1), retry.report.outcomes[progress])
            assertEquals(incoming.readingProgress, store.libraries.getValue(site).readingProgress)
            assertEquals(emptyList<ArtistSubscription>(), store.libraries.getValue(site).artistSubscriptions)
            val expectedHistory = when (mode) {
                RestoreMode.MERGE -> checkNotNull(incoming.browsingHistory) + localHistory
                RestoreMode.REPLACE -> incoming.browsingHistory
            }
            assertEquals(expectedHistory, store.libraries.getValue(site).browsingHistory)

            store.unreadableTargets -= artists
            val review = coordinator.restore(retry.plan, retry.report) {}
            assertTrue(review.needsConfirmation)
            assertEquals(emptyList<ArtistSubscription>(), store.libraries.getValue(site).artistSubscriptions)
            val done = coordinator.restore(review.plan, review.report) {}
            assertTrue(done.report.complete)
            assertEquals(incoming.artistSubscriptions, store.libraries.getValue(site).artistSubscriptions)
        }
    }

    @Test
    fun unreadableCommitBlocksOnlyThatLibraryAndALaterMatchIsNeverAttributed() = runBlocking {
        val site = Site.E621
        val history = RestoreTarget(RestoreCategory.BROWSING_HISTORY, site)
        val store = FakeBackupStore().apply {
            libraries[site] = library(site, 10)
            failLibrary = history
            libraryFault = LibraryFault.UNREADABLE
        }
        val coordinator = BackupRestoreCoordinator(store)
        val plan = coordinator.plan(prepare(coordinator, setOf(Site.BLEP)), RestoreOptions(RestoreMode.REPLACE))
        val first = coordinator.restore(plan) {}
        assertEquals(history, first.report.stoppedAt)
        assertEquals(RestoreOutcome(RestoreStatus.UNKNOWN), first.report.outcomes[history])
        assertEquals(library(site, 20).browsingHistory, store.libraries.getValue(site).browsingHistory)
        val blocked = coordinator.restore(first.plan, first.report) {}
        assertFalse(blocked.needsConfirmation)
        assertFalse(blocked.report.complete)
        assertEquals(RestoreOutcome(RestoreStatus.UNKNOWN), blocked.report.outcomes[history])
        assertEquals(library(Site.BLEP, 20).bookmarks, store.libraries.getValue(Site.BLEP).bookmarks)
        assertEquals("import-blep", store.accounts[Site.BLEP]?.username)
        assertEquals(listOf("search-20"), store.savedSearches[Site.BLEP to "id:42"])
        assertEquals(Site.BLEP, store.settings.activeSite)
        store.unreadable = null
        store.libraries[site] = store.libraries.getValue(site).copy(bookmarks = library(site, 30).bookmarks)
        store.writes.clear()
        val done = coordinator.restore(blocked.plan, blocked.report) {}
        assertTrue(done.report.complete)
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 1), done.report.outcomes[history])
        assertEquals(library(site, 30).bookmarks, store.libraries.getValue(site).bookmarks)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun unavailableIdentityOnRetryBlocksItsSearchesButOtherSitesCanFinish() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { unreadableCredentials = site }
        val coordinator = BackupRestoreCoordinator(store)
        val plan = coordinator.plan(prepare(coordinator, Site.entries.toSet()), RestoreOptions(RestoreMode.REPLACE))
        val first = coordinator.restore(plan) {}
        assertTrue(store.writes.isEmpty())
        val retry = coordinator.restore(first.plan, first.report) {
            assertFalse(it.sites.getValue(site).credentialsReadable)
            assertNull(it.sites.getValue(site).savedSearches)
        }
        assertEquals("e621", store.accounts[site]?.username)
        assertTrue(store.savedSearches.keys.none { it.first == site })
        assertEquals(RestoreStatus.UNKNOWN, retry.report.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, site)).status)
        assertEquals(RestoreStatus.UNKNOWN, retry.report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)).status)
        assertEquals(listOf("search-20"), store.savedSearches[Site.BLEP to "id:42"])
        store.unreadableCredentials = null
        val review = coordinator.restore(retry.plan, retry.report) {}
        assertTrue(review.needsConfirmation)
        assertEquals("e621", store.accounts[site]?.username)
        val done = coordinator.restore(review.plan, review.report) {}
        assertTrue(done.report.complete)
        assertEquals("import-e621", store.accounts[site]?.username)
        assertEquals(listOf("search-20"), store.savedSearches[site to "id:42"])
    }

    @Test
    fun retryWithUnreadableRulesKeepsContentGatedWhileRecoveringIndependentSearches() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { preferencesFault = PreferenceFault.UNREADABLE_SETTINGS_BEFORE }
        val coordinator = BackupRestoreCoordinator(store)
        val first = coordinator.restore(coordinator.plan(prepare(coordinator, emptySet()), RestoreOptions(RestoreMode.REPLACE))) {}
        assertEquals(RestoreStatus.UNKNOWN, first.report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        store.preferencesFault = null
        val blocked = coordinator.restore(first.plan, first.report) {
            assertNull(it.sites.getValue(site).safeOnly)
            assertEquals(listOf("search-20"), it.sites.getValue(site).savedSearches)
        }
        assertFalse(blocked.report.complete)
        assertEquals(Site.E621, store.settings.activeSite)
        assertEquals(listOf("search-20"), store.savedSearches[site to "e621"])
        assertEquals(RestoreStatus.UNKNOWN, blocked.report.outcomes.getValue(RestoreTarget(RestoreCategory.SESSION, site)).status)
        store.savedSearches[site to "e621"] = listOf("edited")
        store.unreadableSettings = false
        val review = coordinator.restore(blocked.plan, blocked.report) {}
        assertTrue(review.needsConfirmation)
        assertFalse(review.plan.hasUnknownImpact)
        assertFalse(review.plan.sites.getValue(site).savedSearches.hasChange)
        val done = coordinator.restore(review.plan, review.report) {
            assertEquals(true, it.sites.getValue(site).safeOnly)
            assertEquals(listOf("edited"), it.sites.getValue(site).savedSearches)
        }
        assertTrue(done.report.complete)
        assertEquals(Site.BLEP, store.settings.activeSite)
        assertEquals(listOf("edited"), store.savedSearches[site to "e621"])
    }

    @Test
    fun failedRefreshDoesNotInvalidateVerifiedCommitCounts() = runBlocking {
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        val prepared = prepare(coordinator, emptySet())
        val report = coordinator.restore(prepared, RestoreOptions()) { throw IOException("private message") }
        assertFalse(report.complete)
        assertEquals(RestoreTarget(RestoreCategory.SESSION), report.stoppedAt)
        assertEquals(RestoreOutcome(RestoreStatus.FAILED), report.outcomes[RestoreTarget(RestoreCategory.SESSION)])
        assertEquals(RestoreOutcome(RestoreStatus.RESTORED, 2), report.outcomes[RestoreTarget(RestoreCategory.BROWSING_HISTORY, Site.E621)])
        assertEquals(setOf(2L, 20L), store.libraries.getValue(Site.E621).browsingHistory?.map { it.postId }?.toSet())
        assertFalse(report.toString().contains("private message"))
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
            assertEquals(setOf("artist_10", "artist_20"), checkNotNull(data.artistSubscriptions).map { it.artistTag }.toSet())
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
            val expected = library(site, 20, includeHistory = site != Site.BLEP).copy(savedSearches = listOf("search-10"))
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
    fun cancellingAnEnteredRetryStillFinishesPersistenceAndPublication() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { failPreferences = true }
        val coordinator = BackupRestoreCoordinator(store)
        val first = coordinator.restore(coordinator.plan(prepare(coordinator, setOf(site)), RestoreOptions(RestoreMode.REPLACE))) {}
        assertEquals(RestoreTarget(RestoreCategory.SETTINGS), first.report.stoppedAt)
        store.failPreferences = false
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val published = CompletableDeferred<BackupRestoreResult>()
        store.beforePreferencesWrite = {
            entered.complete(Unit)
            release.await()
        }
        val retry = async { coordinator.restore(first.plan, first.report) { published.complete(it) } }
        try {
            withTimeout(5_000) { entered.await() }
            retry.cancel()
        } finally {
            release.complete(Unit)
        }
        retry.join()
        assertEquals(Site.BLEP, store.settings.activeSite)
        assertEquals(listOf("search-20"), store.savedSearches[site to "id:42"])
        val actual = withTimeout(5_000) { published.await() }
        assertEquals(listOf("search-20"), actual.sites.getValue(site).savedSearches)
        assertEquals(Site.BLEP, actual.settings?.activeSite)
    }

    @Test
    fun libraryWriteErrorsStopAtTheAffectedCategoryAndReportOnlyVerifiedCommits() = runBlocking {
        val sites = listOf(Site.E621, Site.BLEP)
        val categories = listOf(
            RestoreCategory.POST_BOOKMARKS, RestoreCategory.POOL_BOOKMARKS, RestoreCategory.READING_PROGRESS,
            RestoreCategory.ARTIST_SUBSCRIPTIONS, RestoreCategory.BROWSING_HISTORY,
        )
        val order = sites.flatMap { site -> categories.map { RestoreTarget(it, site) } }
        val prepared = prepare(BackupRestoreCoordinator(FakeBackupStore()), setOf(Site.E621), includeAllHistory = true)
        for ((stop, failed) in order.withIndex()) for (fault in LibraryFault.entries) {
            val store = FakeBackupStore().apply {
                failLibrary = failed
                libraryFault = fault
                Site.entries.forEach { libraries[it] = library(it, 10) }
            }
            val report = BackupRestoreCoordinator(store).restore(prepared, RestoreOptions(RestoreMode.REPLACE)) {}
            val label = "$failed $fault"
            assertEquals(label, failed, report.stoppedAt)
            assertFalse(label, report.complete)
            for ((index, target) in order.withIndex()) {
                val site = checkNotNull(target.site)
                val status = when {
                    index < stop -> RestoreStatus.RESTORED
                    index > stop -> RestoreStatus.NOT_ATTEMPTED
                    fault == LibraryFault.BEFORE -> RestoreStatus.FAILED
                    fault == LibraryFault.AFTER -> RestoreStatus.RESTORED
                    else -> RestoreStatus.UNKNOWN
                }
                val result = report.outcomes.getValue(target)
                assertEquals("$label $target", status, result.status)
                val count = if (status == RestoreStatus.RESTORED || status == RestoreStatus.FAILED) 1 else null
                assertEquals(label, count, result.count)
                if (target.category == RestoreCategory.POST_BOOKMARKS) assertEquals(label, count, result.folderCount)
                val persisted = store.libraries.getValue(site)
                val id = when {
                    index < stop -> 20L
                    index > stop || fault == LibraryFault.BEFORE -> 10L
                    fault == LibraryFault.OTHER_VALUE -> 30L
                    else -> 20L
                }
                val expected = library(site, id)
                when (target.category) {
                    RestoreCategory.POST_BOOKMARKS -> assertEquals(label, expected.bookmarks, persisted.bookmarks)
                    RestoreCategory.POOL_BOOKMARKS -> assertEquals(label, expected.poolBookmarks, persisted.poolBookmarks)
                    RestoreCategory.READING_PROGRESS -> assertEquals(label, expected.readingProgress, persisted.readingProgress)
                    RestoreCategory.ARTIST_SUBSCRIPTIONS -> assertEquals(label, expected.artistSubscriptions, persisted.artistSubscriptions)
                    RestoreCategory.BROWSING_HISTORY -> assertEquals(label, expected.browsingHistory, persisted.browsingHistory)
                    else -> error("Unexpected library category")
                }
            }
            assertEquals(library(Site.FLOOFGENS, 10), store.libraries[Site.FLOOFGENS])
            assertEquals("e621", store.accounts[Site.E621]?.username)
            assertTrue(store.savedSearches.isEmpty())
            assertEquals(Site.E621, store.settings.activeSite)
            for (category in listOf(RestoreCategory.ACCOUNT, RestoreCategory.SAVED_SEARCHES)) {
                assertEquals(RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(RestoreTarget(category, Site.E621)).status)
            }
            assertEquals(RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
            for (secret in listOf("restore phrase", "import-e621", "test-e621-key", "search-20", "folder-20", "artist_20", "Post(", "payload", "storage error")) {
                assertFalse(label, report.toString().contains(secret))
            }
        }
    }

    @Test
    fun credentialFailureStopsBeforeLaterAccountsAndSearchesAndRequiresAnAttributableCommit() = runBlocking {
        val prepared = prepare(BackupRestoreCoordinator(FakeBackupStore()), Site.entries.toSet())
        for (failed in Site.entries) for (fault in LibraryFault.entries) {
            val store = FakeBackupStore()
            val failing = object : BackupRestoreStore by store {
                var unreadable = false
                override suspend fun readCredentials(site: Site): Credentials? {
                    if (site == failed && unreadable) throw IOException("private")
                    return store.readCredentials(site)
                }
                override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
                    if (site != failed) return store.saveCredentials(site, credentials, expected, onCommitted)
                    if (fault == LibraryFault.BEFORE) throw IOException("private")
                    store.accounts[site] = if (fault == LibraryFault.OTHER_VALUE) Credentials("other", "key") else credentials
                    if (fault == LibraryFault.UNACKNOWLEDGED) return
                    if (fault != LibraryFault.UNATTRIBUTED_MATCH) onCommitted()
                    unreadable = fault == LibraryFault.UNREADABLE
                    throw IOException("private")
                }
            }
            var actual: BackupRestoreResult? = null
            val report = BackupRestoreCoordinator(failing).restore(prepared, RestoreOptions(RestoreMode.REPLACE)) { actual = it }
            assertEquals(RestoreTarget(RestoreCategory.ACCOUNT, failed), report.stoppedAt)
            for (site in Site.entries) {
                val status = when {
                    site.ordinal < failed.ordinal -> RestoreStatus.RESTORED
                    site.ordinal > failed.ordinal -> RestoreStatus.NOT_ATTEMPTED
                    fault == LibraryFault.AFTER -> RestoreStatus.RESTORED
                    fault == LibraryFault.BEFORE -> RestoreStatus.FAILED
                    else -> RestoreStatus.UNKNOWN
                }
                val count = if (status == RestoreStatus.RESTORED || status == RestoreStatus.FAILED) 1 else null
                assertEquals("$failed $fault $site", RestoreOutcome(status, count), report.outcomes[RestoreTarget(RestoreCategory.ACCOUNT, site)])
                val name = when {
                    site.ordinal > failed.ordinal || site == failed && fault == LibraryFault.BEFORE -> site.id
                    site == failed && fault == LibraryFault.OTHER_VALUE -> "other"
                    else -> "import-${site.id}"
                }
                assertEquals(name, store.accounts.getValue(site).username)
                if (site == failed && fault == LibraryFault.UNREADABLE) {
                    assertEquals(RestoreStatus.UNKNOWN, report.outcomes.getValue(RestoreTarget(RestoreCategory.SESSION, site)).status)
                    assertFalse(checkNotNull(actual).sites.getValue(site).credentialsReadable)
                } else assertEquals(name, checkNotNull(actual).sites.getValue(site).credentials?.username)
                assertEquals(RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)).status)
            }
            assertEquals(RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
            assertTrue(store.savedSearches.isEmpty())
            assertEquals(Site.E621, store.settings.activeSite)
            for (secret in listOf("import-", "test-", "private", "search-20")) assertFalse(report.toString().contains(secret))
        }
    }

    @Test
    fun unreadableSearchesAndRulesAfterCommitAreDistinctFromAnEmptyScopeAndDoNotUndoRestoration() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore()
        var unavailable = true
        val failing = object : BackupRestoreStore by store {
            override suspend fun readSavedSearches(site: Site, scope: String?): List<String> {
                if (unavailable && site == Site.E621 && "preferences" in store.writes) throw IOException("private")
                return store.readSavedSearches(site, scope)
            }
            override suspend fun readSettings(): BackupSettings {
                if (unavailable && "preferences" in store.writes) throw IOException("private")
                return store.readSettings()
            }
            override suspend fun readSafeOnly(site: Site): Boolean =
                readSettings().let { it.siteContent[site]?.safeOnly ?: SiteContentSettings().safeOnly }
            override suspend fun readSessionSettings(): BackupSettings = readSettings()
        }
        val coordinator = BackupRestoreCoordinator(failing)
        val backup = prepare(coordinator, setOf(site))
        val report = coordinator.restore(backup, RestoreOptions(RestoreMode.REPLACE)) { result ->
            val actual = result.sites.getValue(site)
            assertTrue(actual.credentialsReadable)
            assertEquals("import-e621", actual.credentials?.username)
            assertNull(actual.savedSearches)
            assertNull(actual.safeOnly)
        }
        assertEquals(RestoreStatus.UNKNOWN, report.outcomes.getValue(RestoreTarget(RestoreCategory.SESSION, site)).status)
        assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)).status)
        assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, site)).status)
        val written = store.writes.toList()
        unavailable = false
        store.savedSearches[site to "id:42"] = emptyList()
        val checked = coordinator.recheckSession(site)
        assertEquals(emptyList<String>(), checked.savedSearches)
        assertEquals(true, checked.safeOnly)
        assertEquals(written, store.writes)
    }

    @Test
    fun sessionRecoveryIsolatesUnrelatedSiteGuestPreferenceFailure() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply {
            settings = BackupSettings.fromAppSettings(
                AppSettings(
                    activeSite = site,
                    siteContent = mapOf(site to SiteContentSettings(safeOnly = false)),
                ),
            )
            accounts[site] = Credentials("alice", "alice-key", "1")
            savedSearches[site to "id:1"] = listOf("kept")
        }
        var failFullSettings = false
        var failAfterReload = false
        val scoped = object : BackupRestoreStore by store {
            override suspend fun readSettings(): BackupSettings {
                if (failFullSettings) throw IOException("blep guest corrupt")
                return store.readSettings()
            }
            override suspend fun readSafeOnly(site: Site): Boolean =
                store.settings.siteContent[site]?.safeOnly ?: SiteContentSettings().safeOnly
            override suspend fun readSessionSettings(): BackupSettings = store.settings
            override suspend fun reloadDownloadSettings(): DownloadSettingsReload {
                if (failAfterReload) failFullSettings = true
                return store.reloadDownloadSettings()
            }
        }
        val coordinator = BackupRestoreCoordinator(scoped)
        val backup = prepare(coordinator, setOf(site))
        failFullSettings = true

        val checked = coordinator.recheckSession(site)
        assertTrue(checked.credentialsReadable)
        assertEquals(false, checked.safeOnly)
        assertEquals(listOf("kept"), checked.savedSearches)

        val noSettingsRun = coordinator.restore(
            coordinator.plan(backup, RestoreOptions(RestoreMode.MERGE, applySettings = false)),
        ) { result ->
            val actual = result.sites.getValue(site)
            assertTrue(actual.credentialsReadable)
            assertEquals(false, actual.safeOnly)
            assertNull(result.settings)
        }
        assertNull(noSettingsRun.report.outcomes[RestoreTarget(RestoreCategory.SESSION)])
        assertNull(noSettingsRun.report.outcomes[RestoreTarget(RestoreCategory.SESSION, site)])

        failFullSettings = false
        // Only older exports can omit the unrelated site. The current exporter always includes all sites.
        val partial = writeBackupJson(backupObject(
            "schemaVersion" to 1, "exportedAt" to 123L, "encrypted" to false,
            "payload" to backupObject(
                "sites" to backupObject(site.id to encodeSiteSnapshot(site, BackupSiteSnapshot(site))),
                "settings" to store.settings.toBackupJson(),
            ),
        ))
        val withSettingsBackup = coordinator.preview(coordinator.inspect(partial))
        val plan = coordinator.plan(withSettingsBackup, RestoreOptions(RestoreMode.MERGE, applySettings = true))
        failAfterReload = true
        val withSettingsRun = coordinator.restore(plan) { result ->
            val actual = result.sites.getValue(site)
            assertTrue(actual.credentialsReadable)
            assertEquals(false, actual.safeOnly)
            assertEquals(site, result.settings?.activeSite)
        }
        assertNull(withSettingsRun.report.outcomes[RestoreTarget(RestoreCategory.SESSION)])
        assertNull(withSettingsRun.report.outcomes[RestoreTarget(RestoreCategory.SESSION, site)])
    }

    @Test
    fun sessionRefreshFailureAfterAccountCommitReportsTheNewScopedDataSeparately() = runBlocking {
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        val site = Site.E621
        val backup = prepare(coordinator, setOf(site))
        val report = coordinator.restore(backup, RestoreOptions(RestoreMode.REPLACE)) { result ->
            val actual = result.sites.getValue(site)
            assertEquals("import-e621", actual.credentials?.username)
            assertEquals(listOf("search-20"), actual.savedSearches)
            throw IOException("private")
        }
        assertEquals(RestoreOutcome(RestoreStatus.FAILED), report.outcomes[RestoreTarget(RestoreCategory.SESSION)])
        assertEquals(RestoreOutcome(RestoreStatus.RESTORED, 1), report.outcomes[RestoreTarget(RestoreCategory.ACCOUNT, site)])
        assertEquals("import-e621", store.accounts.getValue(site).username)
        assertEquals(listOf("search-20"), store.savedSearches[site to "id:42"])
        assertFalse(report.toString().contains("private"))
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
        val report = coordinator.restore(backup, options) { failedRestore = it }
        assertFalse(report.complete)
        assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, Site.E621)).status)
        val partial = checkNotNull(failedRestore)
        val active = partial.sites.getValue(Site.E621)
        assertEquals("import-e621", active.credentials?.username)
        assertEquals(listOf("previous account searches"), active.savedSearches)
        assertEquals(Site.E621, partial.settings?.activeSite)
        val library = store.libraries.getValue(Site.E621).bookmarks
        assertEquals(listOf(20L to "folder-20"), library.bookmarks.map { it.post.id to it.folderId })

        store.failPreferences = false
        val retry = coordinator.restore(backup, options) { result ->
            val active = result.sites.getValue(Site.E621)
            assertEquals("import-e621", active.credentials?.username)
            assertEquals(listOf("search-20"), active.savedSearches)
            assertEquals(Site.BLEP, result.settings?.activeSite)
        }
        assertTrue(retry.complete)
    }

    @Test
    fun matchingStoredSettingsStillReconcileTheRunningDownloads() = runBlocking {
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        val snapshot = BackupSnapshot(settings = store.settings)
        val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, snapshot))))
        val options = RestoreOptions(applySettings = true)
        store.activeDownload = store.settings.download.copy(wifiOnly = true)

        val report = coordinator.restore(backup, options) {}
        assertTrue(report.complete)
        assertEquals(RestoreStatus.MATCHING, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertFalse(store.activeDownload.wifiOnly)
        val repeat = coordinator.restore(backup, options) {}
        assertEquals(RestoreStatus.MATCHING, repeat.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertFalse(repeat.changed)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun omittedOrDeclinedSettingsPreserveStoredAndActiveDownloads() = runBlocking {
        val initial = AppSettings(downloadPreferences = net.exyz.app.model.DownloadPreferences(wifiOnly = true))
        val incoming = BackupSettings.fromAppSettings(
            AppSettings(downloadPreferences = net.exyz.app.model.DownloadPreferences(wifiOnly = false)),
        )
        val store = FakeBackupStore().apply {
            settings = BackupSettings.fromAppSettings(initial)
            activeDownload = initial.downloadPreferences
        }
        val coordinator = BackupRestoreCoordinator(store)

        val omittedBackup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot()))))
        val omittedReport = coordinator.restore(omittedBackup, RestoreOptions(RestoreMode.REPLACE, applySettings = true)) {}
        assertTrue(omittedReport.complete)
        assertEquals(RestoreStatus.OMITTED, omittedReport.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.OMITTED, omittedReport.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertEquals(0, store.reloadCalls)
        assertTrue(store.settings.download.wifiOnly)
        assertTrue(store.activeDownload.wifiOnly)

        val includedBackup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(settings = incoming)))))
        val declinedReport = coordinator.restore(includedBackup, RestoreOptions(RestoreMode.MERGE, applySettings = false)) {}
        assertTrue(declinedReport.complete)
        assertEquals(RestoreStatus.UNSELECTED, declinedReport.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.UNSELECTED, declinedReport.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertEquals(0, store.reloadCalls)
        assertTrue(store.settings.download.wifiOnly)
        assertTrue(store.activeDownload.wifiOnly)
    }

    @Test
    fun preferencesTransactionFaultsAttributeSettingsAndSearchesViaReadback() = runBlocking {
        val changedDownload = net.exyz.app.model.DownloadPreferences(
            maxConcurrent = 1,
            location = net.exyz.app.model.DownloadLocation.PICTURES,
            wifiOnly = true,
            showNotification = false,
            saveNotes = false,
        )
        val incomingSettings = BackupSettings.fromAppSettings(AppSettings(showNotes = false, downloadPreferences = changedDownload))
        val snapshot = BackupSnapshot(
            sites = Site.entries.associateWith { site ->
                BackupSiteSnapshot(site, savedSearches = if (site == Site.E621) listOf("saved-e621") else emptyList())
            },
            settings = incomingSettings,
        )
        val coordinator0 = BackupRestoreCoordinator(FakeBackupStore())
        val backup = coordinator0.preview(coordinator0.inspect(encodeBackup(BackupPayload(123L, snapshot))))
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        val searchesTarget = RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.E621)
        val downloadsTarget = RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)

        for (fault in PreferenceFault.entries) {
            val store = FakeBackupStore().apply { preferencesFault = fault }
            val report = BackupRestoreCoordinator(store).restore(backup, RestoreOptions(RestoreMode.REPLACE, applySettings = true)) {}
            val label = fault.name
            assertFalse(label, report.complete)
            assertEquals(label, settingsTarget, report.stoppedAt)
            when (fault) {
                PreferenceFault.BEFORE -> {
                    assertEquals(label, RestoreStatus.FAILED, report.outcomes.getValue(settingsTarget).status)
                    assertEquals(label, RestoreOutcome(RestoreStatus.FAILED, 0), report.outcomes.getValue(searchesTarget))
                    assertEquals(label, RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(downloadsTarget).status)
                    assertEquals(label, 0, store.reloadCalls)
                    assertEquals(label, AppSettings().downloadPreferences, store.activeDownload)
                }
                PreferenceFault.AFTER -> {
                    assertEquals(label, RestoreStatus.RESTORED, report.outcomes.getValue(settingsTarget).status)
                    assertEquals(label, RestoreOutcome(RestoreStatus.RESTORED, 1), report.outcomes.getValue(searchesTarget))
                    assertEquals(label, RestoreStatus.RESTORED, report.outcomes.getValue(downloadsTarget).status)
                    assertEquals(label, 1, store.reloadCalls)
                    assertEquals(label, changedDownload, store.activeDownload)
                }
                PreferenceFault.UNACKNOWLEDGED, PreferenceFault.OTHER_VALUE -> {
                    assertEquals(label, RestoreStatus.UNKNOWN, report.outcomes.getValue(settingsTarget).status)
                    assertEquals(label, RestoreOutcome(RestoreStatus.UNKNOWN), report.outcomes.getValue(searchesTarget))
                    assertEquals(label, RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(downloadsTarget).status)
                    assertEquals(label, 0, store.reloadCalls)
                    assertEquals(label, AppSettings().downloadPreferences, store.activeDownload)
                }
                PreferenceFault.UNREADABLE_SETTINGS_BEFORE -> {
                    assertEquals(label, RestoreStatus.UNKNOWN, report.outcomes.getValue(settingsTarget).status)
                    assertEquals(label, RestoreOutcome(RestoreStatus.FAILED, 0), report.outcomes.getValue(searchesTarget))
                    assertEquals(label, RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(downloadsTarget).status)
                    assertEquals(label, 0, store.reloadCalls)
                    assertEquals(label, AppSettings().downloadPreferences, store.activeDownload)
                }
                PreferenceFault.UNREADABLE_SEARCHES_AFTER -> {
                    assertEquals(label, RestoreStatus.RESTORED, report.outcomes.getValue(settingsTarget).status)
                    assertEquals(label, RestoreOutcome(RestoreStatus.UNKNOWN), report.outcomes.getValue(searchesTarget))
                    assertEquals(label, RestoreStatus.RESTORED, report.outcomes.getValue(downloadsTarget).status)
                    assertEquals(label, 1, store.reloadCalls)
                    assertEquals(label, changedDownload, store.activeDownload)
                }
            }
            assertFalse(label, report.toString().contains("storage error"))
            assertFalse(label, report.toString().contains("saved-e621"))
        }
    }

    @Test
    fun retryAfterPreferenceCommitPreservesNewSettingsAndSearchesEvenWhenOneReadbackFailed() = runBlocking {
        val site = Site.E621
        val snapshot = BackupSnapshot(
            sites = Site.entries.associateWith { BackupSiteSnapshot(it, savedSearches = if (it == site) listOf("incoming") else emptyList()) },
            settings = BackupSettings.fromAppSettings(AppSettings(showNotes = false)),
        )
        val backup = PreparedBackup.decode(encodeBackup(BackupPayload(123, snapshot)), null)
        for (fault in listOf(PreferenceFault.AFTER, PreferenceFault.UNREADABLE_SEARCHES_AFTER)) {
            val store = FakeBackupStore().apply { preferencesFault = fault }
            val coordinator = BackupRestoreCoordinator(store)
            val first = coordinator.restore(coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE))) {}
            assertFalse(first.report.complete)
            store.preferencesFault = null
            store.settings = store.settings.copy(showNotes = true)
            store.savedSearches[Site.BLEP to "blep"] = listOf("keep")
            if (fault == PreferenceFault.AFTER) store.savedSearches[site to "e621"] = listOf("edited")
            store.writes.clear()
            var next = coordinator.restore(first.plan, first.report) {}
            if (fault == PreferenceFault.UNREADABLE_SEARCHES_AFTER) {
                assertFalse(next.report.complete)
                store.unreadableSearches = null
                next = coordinator.restore(next.plan, next.report) {}
                assertEquals(RestoreStatus.MATCHING, next.report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)).status)
                assertEquals(listOf("incoming"), store.savedSearches[site to "e621"])
            } else assertEquals(listOf("edited"), store.savedSearches[site to "e621"])
            assertTrue(next.report.complete)
            assertTrue(store.settings.showNotes)
            assertEquals(listOf("keep"), store.savedSearches[Site.BLEP to "blep"])
            assertTrue(store.writes.isEmpty())
        }
    }

    @Test
    fun failedOrMismatchedDownloadReloadRetainsConfirmedSettingsOutcome() = runBlocking {
        val changedDownload = net.exyz.app.model.DownloadPreferences(wifiOnly = true)
        val settingsTarget = RestoreTarget(RestoreCategory.SETTINGS)
        val downloadsTarget = RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)
        val incomingSettings = BackupSettings.fromAppSettings(AppSettings(downloadPreferences = changedDownload))
        val backup = BackupRestoreCoordinator(FakeBackupStore())
            .let { it.preview(it.inspect(encodeBackup(BackupPayload(123L, BackupSnapshot(settings = incomingSettings))))) }

        for (fault in ReloadFault.entries) {
            val store = FakeBackupStore().apply { reloadFault = fault }
            val report = BackupRestoreCoordinator(store).restore(backup, RestoreOptions(applySettings = true)) {}
            assertFalse(report.complete)
            assertTrue(report.changed)
            assertEquals(downloadsTarget, report.stoppedAt)
            assertEquals(RestoreStatus.RESTORED, report.outcomes.getValue(settingsTarget).status)
            assertEquals(RestoreStatus.UNKNOWN, report.outcomes.getValue(downloadsTarget).status)
            assertEquals(changedDownload, store.settings.download)
            assertFalse(report.toString().contains("reload error"))
        }

        // If settings are unreadable during recovery after reload fails, keep the confirmed SETTINGS outcome.
        val unreadableRecoverStore = FakeBackupStore().apply {
            reloadFault = ReloadFault.ERROR
            failSettingsReadAfterReload = true
        }
        val unreadableRecover = BackupRestoreCoordinator(unreadableRecoverStore).restore(backup, RestoreOptions(applySettings = true)) {}
        assertEquals(RestoreStatus.RESTORED, unreadableRecover.outcomes.getValue(settingsTarget).status)
        assertEquals(RestoreStatus.UNKNOWN, unreadableRecover.outcomes.getValue(downloadsTarget).status)
        assertEquals(RestoreStatus.UNKNOWN, unreadableRecover.outcomes.getValue(RestoreTarget(RestoreCategory.SESSION)).status)

        // Matching stored settings still report MATCHING while surfacing reload uncertainty distinctly.
        val matchingStore = FakeBackupStore().apply {
            settings = incomingSettings
            activeDownload = changedDownload
            reloadFault = ReloadFault.ERROR
        }
        val matchingReport = BackupRestoreCoordinator(matchingStore).restore(backup, RestoreOptions(applySettings = true)) {}
        assertFalse(matchingReport.complete)
        assertFalse(matchingReport.changed)
        assertEquals(downloadsTarget, matchingReport.stoppedAt)
        assertEquals(RestoreStatus.MATCHING, matchingReport.outcomes.getValue(settingsTarget).status)
        assertEquals(RestoreStatus.UNKNOWN, matchingReport.outcomes.getValue(downloadsTarget).status)
    }

    @Test
    fun retryDownloadsAndSessionUseCurrentVerifiedStorageWithoutReplayingPersistence() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { reloadFault = ReloadFault.ERROR }
        val coordinator = BackupRestoreCoordinator(store)
        val plan = coordinator.plan(prepare(coordinator, setOf(site)), RestoreOptions(RestoreMode.REPLACE))
        val first = coordinator.restore(plan) {}
        val downloads = RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)
        assertEquals(downloads, first.report.stoppedAt)
        store.writes.clear()
        store.settings = store.settings.copy(activeSite = Site.FLOOFGENS, download = store.settings.download.copy(wifiOnly = true))
        store.accounts[site] = Credentials("new", "private", "55")
        store.savedSearches[site to "id:55"] = listOf("new-search")
        store.libraries[site] = library(site, 30)
        store.reloadFault = null
        store.unreadableSettings = true
        val blocked = coordinator.restore(first.plan, first.report) { assertNull(it.sites.getValue(site).safeOnly) }
        assertEquals(RestoreStatus.UNKNOWN, blocked.report.outcomes.getValue(downloads).status)
        assertFalse(store.activeDownload.wifiOnly)
        store.unreadableSettings = false
        val applied = coordinator.restore(blocked.plan, blocked.report) { throw IOException("session unavailable") }
        assertEquals(RestoreTarget(RestoreCategory.SESSION), applied.report.stoppedAt)
        assertEquals(RestoreStatus.RESTORED, applied.report.outcomes.getValue(downloads).status)
        assertTrue(store.activeDownload.wifiOnly)
        store.reloadFault = ReloadFault.ERROR
        store.unreadableCredentials = site
        val gated = coordinator.restore(applied.plan, applied.report) {
            assertFalse(it.sites.getValue(site).credentialsReadable)
            assertNull(it.sites.getValue(site).savedSearches)
        }
        assertFalse(gated.report.complete)
        store.unreadableCredentials = null
        val done = coordinator.restore(gated.plan, gated.report) {
            assertEquals(Site.FLOOFGENS, it.settings?.activeSite)
            assertEquals("new", it.sites.getValue(site).credentials?.username)
            assertEquals(listOf("new-search"), it.sites.getValue(site).savedSearches)
        }
        assertTrue(done.report.complete)
        assertEquals(library(site, 30), store.libraries[site])
        assertTrue(store.writes.isEmpty())
        assertFalse(done.report.toString().contains("private"))
    }

    @Test
    fun unattributedPreferencesThatNowMatchRequireOnlyRuntimeApplication() = runBlocking {
        val store = FakeBackupStore().apply {
            preferencesFault = PreferenceFault.UNACKNOWLEDGED
            activeDownload = settings.download.copy(wifiOnly = true)
        }
        val coordinator = BackupRestoreCoordinator(store)
        val first = coordinator.restore(coordinator.plan(prepare(coordinator, emptySet()), RestoreOptions(RestoreMode.REPLACE))) {}
        val settings = RestoreTarget(RestoreCategory.SETTINGS)
        assertEquals(RestoreStatus.UNKNOWN, first.report.outcomes.getValue(settings).status)
        store.writes.clear()
        val done = coordinator.restore(first.plan, first.report) {}
        assertTrue(done.report.complete)
        assertEquals(RestoreStatus.MATCHING, done.report.outcomes.getValue(settings).status)
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 1), done.report.outcomes[RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.BLEP)])
        assertFalse(store.activeDownload.wifiOnly)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun savedSearchesOnlyFailureLeavesMatchingSettingsAndDownloadsUnattempted() = runBlocking {
        val store = FakeBackupStore().apply { preferencesFault = PreferenceFault.BEFORE }
        val snapshot = BackupSnapshot(
            sites = Site.entries.associateWith { site ->
                BackupSiteSnapshot(site, savedSearches = if (site == Site.E621) listOf("saved-e621") else emptyList())
            },
            settings = store.settings,
        )
        val backup = BackupRestoreCoordinator(store)
            .let { it.preview(it.inspect(encodeBackup(BackupPayload(123L, snapshot)))) }

        val report = BackupRestoreCoordinator(store).restore(backup, RestoreOptions(RestoreMode.REPLACE, applySettings = true)) {}
        assertFalse(report.complete)
        assertEquals(RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.E621), report.stoppedAt)
        assertEquals(RestoreStatus.MATCHING, report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreOutcome(RestoreStatus.FAILED, 0), report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.E621)))
        assertEquals(RestoreOutcome(RestoreStatus.MATCHING, 0), report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.BLEP)))
        assertEquals(RestoreStatus.NOT_ATTEMPTED, report.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertEquals(0, store.reloadCalls)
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

                val report = coordinator.restore(prepared, RestoreOptions(mode, applySettings = true)) { result ->
                    assertEquals(listOf("search-20"), result.sites.getValue(archived).savedSearches)
                }
                assertEquals(setOf(omitted), report.omittedSites)

                assertEquals(keptLibrary, store.libraries[omitted])
                assertEquals(listOf("keep searches"), store.savedSearches[omitted to "floofgens"])
                assertEquals("test-floofgens-key", store.accounts[omitted]?.key)
                assertEquals(keptContent, store.settings.siteContent[omitted])
                assertEquals(keptGuest, store.settings.guestPreferences[omitted])
                assertEquals(restoredContent, store.settings.siteContent[archived])
                assertEquals(restoredGuest, store.settings.guestPreferences[archived])
                assertFalse(store.settings.showNotes)
                assertFalse(store.writes.contains("library:floofgens"))
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun retryKeepsRestoredAndMatchingEditsThroughAnotherFailureAndAConcurrentPendingEdit() = runBlocking {
        val site = Site.E621
        val progress = RestoreTarget(RestoreCategory.READING_PROGRESS, site)
        val posts = RestoreTarget(RestoreCategory.POST_BOOKMARKS, site)
        val pools = RestoreTarget(RestoreCategory.POOL_BOOKMARKS, site)
        val backup = prepare(BackupRestoreCoordinator(FakeBackupStore()), emptySet())
        for (mode in RestoreMode.entries) {
            val store = FakeBackupStore().apply {
                libraries[site] = library(site, 10).copy(poolBookmarks = library(site, 20).poolBookmarks)
                failLibrary = progress
            }
            val coordinator = BackupRestoreCoordinator(store)
            val options = RestoreOptions(mode, applySettings = false)
            val first = coordinator.restore(coordinator.plan(backup, options)) {}
            assertEquals(RestoreStatus.RESTORED, first.report.outcomes.getValue(posts).status)
            assertEquals(RestoreStatus.MATCHING, first.report.outcomes.getValue(pools).status)
            assertEquals(progress, first.report.stoppedAt)
            val edit = library(site, 30)
            store.libraries[site] = store.libraries.getValue(site).copy(bookmarks = edit.bookmarks, poolBookmarks = edit.poolBookmarks)
            val failedAgain = coordinator.restore(first.plan, first.report) {}
            assertEquals(progress, failedAgain.report.stoppedAt)
            assertTrue(failedAgain.report.outcomes.getValue(posts).skipped)
            assertTrue(failedAgain.report.outcomes.getValue(pools).skipped)
            assertEquals(library(site, 10).artistSubscriptions, store.libraries.getValue(site).artistSubscriptions)
            store.failLibrary = null
            val reached = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            store.onBeforeLibraryWrite = { category ->
                if (category == RestoreCategory.READING_PROGRESS) {
                    reached.complete(Unit)
                    resume.await()
                }
            }
            val local = store.libraries.getValue(site)
            val concurrent = if (mode == RestoreMode.MERGE) local.readingProgress + edit.readingProgress else edit.readingProgress
            val retry = async { coordinator.restore(failedAgain.plan, failedAgain.report) {} }
            try {
                withTimeout(5_000) { reached.await() }
                store.libraries[site] = local.copy(readingProgress = concurrent)
            } finally {
                resume.complete(Unit)
            }
            val paused = retry.await()
            assertTrue(paused.needsConfirmation)
            assertEquals(concurrent, store.libraries.getValue(site).readingProgress)
            assertEquals(concurrent.size, paused.plan.sites.getValue(site).readingProgress.localCount)
            val done = coordinator.restore(paused.plan, paused.report) {}
            assertTrue(done.report.complete)
            assertEquals(options, done.plan.options)
            val actual = store.libraries.getValue(site)
            assertEquals(edit.bookmarks, actual.bookmarks)
            assertEquals(edit.poolBookmarks, actual.poolBookmarks)
            val expected = if (mode == RestoreMode.MERGE) setOf(10L, 20L, 30L) else setOf(20L)
            assertEquals(expected, actual.readingProgress.map { it.poolId }.toSet())
            assertEquals(expected.size, done.report.outcomes.getValue(progress).count)
            assertEquals(Site.E621, store.settings.activeSite)
            assertFalse(done.report.toString().contains("folder-30"))
        }
    }

    @Test
    fun sameCountReplaceEditsRequireFreshApprovalAndConfirmedBookmarksStaySkipped() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { libraries[site] = library(site, 10) }
        val coordinator = BackupRestoreCoordinator(store)
        val backup = prepare(coordinator, emptySet())
        val approval = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE))
        store.beforeLibraryWrite = { category ->
            if (category == RestoreCategory.READING_PROGRESS) {
                store.libraries[site] = store.libraries.getValue(site).copy(readingProgress = library(site, 30).readingProgress)
            }
        }
        val paused = coordinator.restore(approval) {}
        assertTrue(paused.needsConfirmation)
        val posts = RestoreTarget(RestoreCategory.POST_BOOKMARKS, site)
        assertEquals(RestoreStatus.RESTORED, paused.report.outcomes.getValue(posts).status)
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.READING_PROGRESS, site)).status)
        assertEquals(library(site, 30).readingProgress, store.libraries.getValue(site).readingProgress)
        assertEquals(library(site, 10).artistSubscriptions, store.libraries.getValue(site).artistSubscriptions)
        store.beforeLibraryWrite = null
        store.libraries[site] = store.libraries.getValue(site).copy(
            bookmarks = library(site, 40).bookmarks, readingProgress = library(site, 40).readingProgress,
        )
        val again = coordinator.restore(paused.plan, paused.report) {}
        assertTrue(again.needsConfirmation)
        assertEquals(library(site, 40).readingProgress, store.libraries.getValue(site).readingProgress)
        store.libraries[site] = store.libraries.getValue(site).copy(bookmarks = library(site, 50).bookmarks)
        val resumed = coordinator.restore(again.plan, again.report) {}
        assertTrue(resumed.report.complete)
        assertEquals(RestoreStatus.RESTORED, resumed.report.outcomes.getValue(posts).status)
        assertEquals(library(site, 50).bookmarks, store.libraries.getValue(site).bookmarks)
        assertEquals(library(site, 20).readingProgress, store.libraries.getValue(site).readingProgress)
    }

    @Test
    fun mergeRecomputesSameImpactAgainstLatestRowsAndPausesWhenCountsChange() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply { libraries[site] = library(site, 10) }
        val coordinator = BackupRestoreCoordinator(store)
        val approval = coordinator.plan(prepare(coordinator, emptySet()))
        store.beforeLibraryWrite = { category ->
            val current = store.libraries.getValue(site)
            when (category) {
                RestoreCategory.POOL_BOOKMARKS -> store.libraries[site] = current.copy(poolBookmarks = library(site, 30).poolBookmarks)
                RestoreCategory.READING_PROGRESS -> {
                    store.libraries[site] = current.copy(readingProgress = current.readingProgress + library(site, 40).readingProgress)
                    store.beforeLibraryWrite = null
                }
                else -> Unit
            }
        }
        val paused = coordinator.restore(approval) {}
        assertTrue(paused.needsConfirmation)
        assertEquals(setOf(20L, 30L), store.libraries.getValue(site).poolBookmarks.map { it.poolId }.toSet())
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 2, 1, 3), paused.plan.sites.getValue(site).readingProgress)
        assertEquals(listOf(10L, 40L), store.libraries.getValue(site).readingProgress.map { it.poolId })
        assertTrue(coordinator.restore(paused.plan, paused.report) {}.report.complete)
        assertEquals(setOf(10L, 20L, 40L), store.libraries.getValue(site).readingProgress.map { it.poolId }.toSet())
    }

    @Test
    fun unreadableCredentialsSearchesOrSettingsBlockAllWritesAndReportUnknown() = runBlocking {
        val site = Site.E621
        val backup = prepare(BackupRestoreCoordinator(FakeBackupStore()), importedAccounts = setOf(site))

        val badCreds = FakeBackupStore().apply { unreadableCredentials = site }
        val credReport = BackupRestoreCoordinator(badCreds).restore(backup, RestoreOptions(RestoreMode.REPLACE)) {}
        assertFalse(credReport.complete)
        assertEquals(RestoreStatus.UNKNOWN, credReport.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, site)).status)
        assertTrue(badCreds.writes.isEmpty())

        val badSearches = FakeBackupStore().apply { unreadableSearches = site }
        val searchReport = BackupRestoreCoordinator(badSearches).restore(backup, RestoreOptions(RestoreMode.REPLACE)) {}
        assertFalse(searchReport.complete)
        assertEquals(RestoreStatus.UNKNOWN, searchReport.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)).status)
        assertTrue(badSearches.writes.isEmpty())

        val badSettings = FakeBackupStore().apply { unreadableSettings = true }
        val settingsReport = BackupRestoreCoordinator(badSettings).restore(backup, RestoreOptions(RestoreMode.REPLACE, applySettings = true)) {}
        assertFalse(settingsReport.complete)
        assertEquals(RestoreStatus.UNKNOWN, settingsReport.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertTrue(badSettings.writes.isEmpty())
    }

    @Test
    fun preferencesConflictReevaluatesSettingsAndUnchangedSearchesWithoutPrematureMatching() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply {
            for (s in Site.entries) {
                libraries[s] = library(s, 20, includeHistory = s != Site.BLEP)
                savedSearches[s to s.id] = listOf("search-20")
            }
            settings = BackupSettings.fromAppSettings(
                AppSettings(activeSite = Site.BLEP, showNotes = false),
                mapOf(Site.BLEP to SitePreferences(blocked = "blocked")),
            )
            savedSearches[site to site.id] = listOf("local-old")
        }
        val coordinator = BackupRestoreCoordinator(store)
        val backup = prepare(coordinator, emptySet())
        val approval = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE, applySettings = true))
        assertEquals(BackupImpactStatus.UNCHANGED, approval.settings.overall)
        assertEquals(BackupImpactStatus.UNCHANGED, approval.sites.getValue(Site.BLEP).savedSearches.status)
        store.beforePreferencesWrite = {
            store.beforePreferencesWrite = null
            store.settings = store.settings.copy(showNotes = true)
            store.savedSearches[Site.BLEP to Site.BLEP.id] = listOf("concurrent-blep")
            throw RestoreConflict()
        }
        val paused = coordinator.restore(approval) {}
        assertTrue(paused.needsConfirmation)
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).status)
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)).status)
        assertEquals(0, store.reloadCalls)
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.BLEP)).status)
        assertEquals(BackupImpactStatus.CHANGE, paused.plan.settings.overall)
        assertEquals(BackupImpactStatus.CHANGE, paused.plan.sites.getValue(Site.BLEP).savedSearches.status)
        assertTrue(coordinator.restore(paused.plan, paused.report) {}.report.complete)
        assertFalse(store.settings.showNotes)
        assertEquals(listOf("search-20"), store.savedSearches[Site.BLEP to Site.BLEP.id])
    }

    @Test
    fun mergeRemembersGuestSearchesAcrossAnUnreadableRetryAfterSignIn() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply {
            accounts.remove(site)
            savedSearches[site to null] = listOf("guest")
            savedSearches[site to "id:42"] = listOf("signed-in")
            failPreferences = true
        }
        val coordinator = BackupRestoreCoordinator(store)
        val plan = coordinator.plan(prepare(coordinator, setOf(site)))
        val first = coordinator.restore(plan) {}
        assertEquals("import-e621", store.accounts[site]?.username)
        store.failPreferences = false
        store.unreadableCredentials = site
        val blocked = coordinator.restore(first.plan, first.report) {}
        assertFalse(blocked.report.complete)
        assertEquals(listOf("signed-in"), store.savedSearches[site to "id:42"])
        store.unreadableCredentials = null
        store.savedSearches[site to null] = listOf("guest", "new-guest")
        val review = coordinator.restore(blocked.plan, blocked.report) {}
        assertTrue(review.needsConfirmation)
        assertEquals(4, review.plan.sites.getValue(site).savedSearches.desiredCount)
        val done = coordinator.restore(review.plan, review.report) {}
        assertTrue(done.report.complete)
        assertEquals(listOf("guest", "new-guest", "signed-in", "search-20"), store.savedSearches[site to "id:42"])
    }

    @Test
    fun retryAfterCredentialErrorPreservesANewerSignInAndReviewsItsOwnSearchScope() = runBlocking {
        val site = Site.E621
        val backup = prepare(BackupRestoreCoordinator(FakeBackupStore()), setOf(site))
        for (mode in RestoreMode.entries) for (afterCommit in listOf(false, true)) {
            val store = FakeBackupStore().apply {
                accounts.remove(site)
                savedSearches[site to null] = listOf("guest")
                savedSearches[site to "id:42"] = listOf("previous-account")
                savedSearches[site to "id:56"] = listOf("current-account")
            }
            val failing = object : BackupRestoreStore by store {
                var fail = true
                override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
                    if (!fail || afterCommit) store.saveCredentials(site, credentials, expected, onCommitted)
                    if (fail) throw IOException("private")
                }
            }
            val coordinator = BackupRestoreCoordinator(failing)
            val first = coordinator.restore(coordinator.plan(backup, RestoreOptions(mode))) {}
            assertEquals(RestoreTarget(RestoreCategory.ACCOUNT, site), first.report.stoppedAt)
            failing.fail = false
            if (afterCommit) store.accounts[site] = Credentials("other", "key", "56")
            val next = coordinator.restore(first.plan, first.report) {}
            if (afterCommit) {
                assertTrue(next.needsConfirmation)
                assertTrue(next.plan.sites.getValue(site).accountScopeChanges)
                assertEquals(listOf("current-account"), store.savedSearches[site to "id:56"])
                val done = coordinator.restore(next.plan, next.report) {
                    assertEquals("other", it.sites.getValue(site).credentials?.username)
                }
                assertTrue(done.report.complete)
                assertEquals("other", store.accounts[site]?.username)
                assertEquals(listOf("previous-account"), store.savedSearches[site to "id:42"])
                val expected = if (mode == RestoreMode.MERGE) listOf("current-account", "search-20") else listOf("search-20")
                assertEquals(expected, store.savedSearches[site to "id:56"])
            } else {
                assertTrue(next.report.complete)
                assertEquals("import-e621", store.accounts[site]?.username)
                val expected = if (mode == RestoreMode.MERGE) listOf("guest", "previous-account", "search-20") else listOf("search-20")
                assertEquals(expected, store.savedSearches[site to "id:42"])
            }
        }
    }

    @Test
    fun mergeGuestToAccountScopeTransitionPreservesConcurrentLocalSearchesAndPausesOnChange() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore().apply {
            accounts.remove(site)
            savedSearches[site to null] = listOf("guest-1")
            savedSearches[site to "id:42"] = listOf("acct-1")
            for (s in Site.entries) libraries[s] = library(s, 20, includeHistory = s != Site.BLEP)
        }
        val coordinator = BackupRestoreCoordinator(store)
        val backup = prepare(coordinator, importedAccounts = setOf(site))
        val approval = coordinator.plan(backup, RestoreOptions(RestoreMode.MERGE))
        store.beforePreferencesWrite = {
            store.beforePreferencesWrite = null
            store.savedSearches[site to null] = listOf("guest-1", "guest-concurrent")
            throw RestoreConflict()
        }
        val paused = coordinator.restore(approval) {}
        assertTrue(paused.needsConfirmation)
        assertEquals(RestoreStatus.RESTORED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.ACCOUNT, site)).status)
        assertEquals(BackupCategoryImpact(BackupImpactStatus.CHANGE, 1, 1, 4), paused.plan.sites.getValue(site).savedSearches)
        val resumed = coordinator.restore(paused.plan, paused.report) {}
        assertTrue(resumed.report.complete)
        assertEquals(
            listOf("guest-1", "guest-concurrent", "acct-1", "search-20"),
            store.savedSearches[site to "id:42"],
        )
    }

    @Test
    fun readCoverageSurvivesPartialRestoreRetryAndLocalEdits() = runBlocking {
        val site = Site.E621
        for (mode in RestoreMode.entries) {
            val store = FakeBackupStore()
            val local = ArtistSubscription(site, "artist", 10, 100, setOf(102L))
            store.libraries[site] = BackupSiteSnapshot(site, artistSubscriptions = listOf(local), browsingHistory = emptyList())
            val sites = Site.entries.associateWith { s ->
                if (s != site) BackupSiteSnapshot(s) else BackupSiteSnapshot(
                    site, artistSubscriptions = listOf(ArtistSubscription(site, "artist", 30, 100, setOf(101L, 103L))),
                    browsingHistory = listOf(BrowsingHistoryEntry(site, backupPost(site, 9), 9)),
                )
            }
            val coordinator = BackupRestoreCoordinator(store)
            val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(1, BackupSnapshot(sites)))))
            store.failLibrary = RestoreTarget(RestoreCategory.BROWSING_HISTORY, site)
            val first = coordinator.restore(coordinator.plan(backup, RestoreOptions(mode, applySettings = false))) {}
            assertEquals(RestoreStatus.RESTORED, first.report.outcomes.getValue(RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, site)).status)
            assertEquals(RestoreStatus.FAILED, first.report.outcomes.getValue(RestoreTarget(RestoreCategory.BROWSING_HISTORY, site)).status)
            val after = checkNotNull(store.libraries.getValue(site).artistSubscriptions).single()
            assertEquals(if (mode == RestoreMode.MERGE) setOf(101L, 102L, 103L) else setOf(101L, 103L), after.readPostIds)
            store.libraries[site] = store.libraries.getValue(site).copy(artistSubscriptions = listOf(after.copy(readPostIds = after.readPostIds + 104L)))
            store.failLibrary = null
            val retried = coordinator.restore(first.plan, first.report) {}
            assertTrue(retried.report.complete)
            assertTrue(retried.report.outcomes.getValue(RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, site)).skipped)
            assertEquals(after.readPostIds + 104L, checkNotNull(store.libraries.getValue(site).artistSubscriptions).single().readPostIds)
        }
    }

    @Test
    fun replaceApprovalDoesNotFollowAnIdenticalResubscription() = runBlocking {
        val site = Site.E621
        val store = FakeBackupStore()
        val coordinator = BackupRestoreCoordinator(store)
        fun subscribe(generation: String) {
            val artist = ArtistSubscription(site, "artist", 30, 100, setOf(102L)).apply { this.generation = generation }
            store.libraries[site] = BackupSiteSnapshot(site, artistSubscriptions = listOf(artist))
        }
        subscribe("original")
        val backup = coordinator.preview(coordinator.inspect(encodeBackup(BackupPayload(1, BackupSnapshot()))))
        val approval = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE))
        subscribe("resubscribed")
        val paused = coordinator.restore(approval) {}
        assertTrue(paused.needsConfirmation)
        assertEquals(setOf(102L), checkNotNull(store.libraries.getValue(site).artistSubscriptions).single().readPostIds)
        val confirmed = coordinator.restore(paused.plan, paused.report) {}
        assertTrue(confirmed.report.complete)
        assertEquals(emptyList<ArtistSubscription>(), store.libraries.getValue(site).artistSubscriptions)
    }

    @Test
    fun replaceBarrierWaitsForConcurrentWriteAtBoundaryBeforeCommitting() = runBlocking {
        val site = Site.E621
        val reached = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val store = FakeBackupStore().apply {
            libraries[site] = library(site, 10)
            onBeforeLibraryWrite = { category ->
                if (category == RestoreCategory.ARTIST_SUBSCRIPTIONS) {
                    reached.complete(Unit)
                    proceed.await()
                }
            }
        }
        val coordinator = BackupRestoreCoordinator(store)
        val approval = coordinator.plan(prepare(coordinator, emptySet()), RestoreOptions(RestoreMode.REPLACE))
        val job = async { coordinator.restore(approval) {} }
        reached.await()
        store.libraries[site] = store.libraries.getValue(site).copy(
            artistSubscriptions = listOf(ArtistSubscription(site, "artist_99", 99, 99)),
        )
        proceed.complete(Unit)
        val paused = job.await()
        assertTrue(paused.needsConfirmation)
        assertEquals(RestoreStatus.RESTORED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.READING_PROGRESS, site)).status)
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, site)).status)
        assertEquals(listOf("artist_99"), checkNotNull(store.libraries.getValue(site).artistSubscriptions).map { it.artistTag })
    }

    private suspend fun prepare(
        coordinator: BackupRestoreCoordinator,
        importedAccounts: Set<Site>,
        includeAllHistory: Boolean = false,
    ): PreparedBackup {
        val passphrase = "restore phrase".toCharArray()
        try {
            val snapshot = BackupSnapshot(
                sites = Site.entries.associateWith { library(it, 20, includeHistory = includeAllHistory || it != Site.BLEP) },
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

internal suspend fun BackupRestoreCoordinator.restore(
    backup: PreparedBackup,
    options: RestoreOptions,
    refresh: suspend (BackupRestoreResult) -> Unit,
): RestoreReport = restore(plan(backup, options), refresh = refresh).report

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

private enum class LibraryFault { BEFORE, AFTER, UNATTRIBUTED_MATCH, UNACKNOWLEDGED, OTHER_VALUE, UNREADABLE }
private enum class PreferenceFault {
    BEFORE,
    AFTER,
    UNACKNOWLEDGED,
    OTHER_VALUE,
    UNREADABLE_SETTINGS_BEFORE,
    UNREADABLE_SEARCHES_AFTER,
}
private enum class ReloadFault { ERROR, MISMATCH }

private class FakeBackupStore : BackupRestoreStore {
    val reads = mutableListOf<String>()
    val writes = mutableListOf<String>()
    val libraries = Site.entries.associateWith { site ->
        BackupSiteSnapshot(site, browsingHistory = listOf(BrowsingHistoryEntry(site, backupPost(site, 2), 10)))
    }.toMutableMap()
    val accounts = Site.entries.associateWith { Credentials(it.id, "test-${it.id}-key") }.toMutableMap()
    val savedSearches = mutableMapOf<Pair<Site, String?>, List<String>>()
    var settings = BackupSettings.fromAppSettings(AppSettings())
    var activeDownload = settings.download
    var failPreferences = false
    var preferencesFault: PreferenceFault? = null
    var reloadFault: ReloadFault? = null
    var reloadCalls = 0
    var failSettingsReadAfterReload = false
    var beforeLibraryWrite: ((RestoreCategory) -> Unit)? = null
    var onBeforeLibraryWrite: (suspend (RestoreCategory) -> Unit)? = null
    var beforePreferencesWrite: (suspend () -> Unit)? = null
    var failLibrary: RestoreTarget? = null
    var libraryFault = LibraryFault.BEFORE
    var unreadable: Site? = null
    val unreadableTargets = mutableSetOf<RestoreTarget>()
    var unreadableCredentials: Site? = null
    var unreadableSearches: Site? = null
    var unreadableSettings = false

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        reads += "library:${site.id}:$includeHistory"
        if (site == unreadable) throw IOException("storage error")
        val library = libraries.getValue(site)
        return if (includeHistory) library else library.copy(browsingHistory = null)
    }

    override suspend fun readLibraryForRestore(site: Site, category: RestoreCategory): BackupSiteSnapshot {
        if (RestoreTarget(category, site) in unreadableTargets) throw IOException("storage error")
        return readLibrary(site, category == RestoreCategory.BROWSING_HISTORY)
    }

    override suspend fun readAllSavedSearches(site: Site): List<String> {
        reads += "search:${site.id}"
        return listOf("${site.id}-search")
    }

    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> {
        reads += "search:${site.id}:$scope"
        if (site == unreadableSearches) throw IOException("storage error")
        return savedSearches[site to scope].orEmpty()
    }

    override suspend fun readSettings(): BackupSettings {
        reads += "settings"
        if (unreadableSettings) throw IOException("storage error")
        return settings
    }

    override suspend fun readCredentials(site: Site): Credentials? {
        reads += "account:${site.id}"
        if (site == unreadableCredentials) throw IOException("account error")
        return accounts[site]
    }

    override suspend fun replaceLibrary(
        category: RestoreCategory,
        before: BackupSiteSnapshot,
        after: BackupSiteSnapshot,
        mode: RestoreMode,
        onCommitted: () -> Unit,
    ) {
        val site = after.site
        beforeLibraryWrite?.invoke(category)
        onBeforeLibraryWrite?.invoke(category)
        if (!libraries.getValue(site).matches(category, before)) throw RestoreConflict()
        val fault = libraryFault.takeIf { failLibrary == RestoreTarget(category, site) }
        writes += "library:${site.id}"
        if (fault == LibraryFault.BEFORE) throw IOException("storage error")
        val current = libraries.getValue(site)
        val value = if (fault == LibraryFault.OTHER_VALUE) library(site, 30) else after
        libraries[site] = when (category) {
            RestoreCategory.POST_BOOKMARKS -> current.copy(bookmarks = value.bookmarks)
            RestoreCategory.POOL_BOOKMARKS -> current.copy(poolBookmarks = value.poolBookmarks)
            RestoreCategory.READING_PROGRESS -> current.copy(readingProgress = value.readingProgress)
            RestoreCategory.ARTIST_SUBSCRIPTIONS -> current.copy(artistSubscriptions = value.artistSubscriptions)
            RestoreCategory.BROWSING_HISTORY -> current.copy(browsingHistory = value.browsingHistory)
            else -> error("Unexpected library category")
        }
        if (fault == LibraryFault.UNACKNOWLEDGED) return
        if (fault != LibraryFault.UNATTRIBUTED_MATCH) onCommitted()
        if (fault == LibraryFault.UNREADABLE) unreadable = site
        if (fault != null) throw IOException("storage error")
    }

    override suspend fun restorePreferences(
        settings: BackupSettings?,
        savedSearches: Map<Site, BackupSavedSearches>,
        includedSites: Set<Site>,
        expected: BackupRestoreBasis,
        onCommitted: () -> Unit,
    ) {
        beforePreferencesWrite?.invoke()
        writes += "preferences"
        val fault = preferencesFault ?: if (failPreferences) PreferenceFault.BEFORE else null
        if (fault == PreferenceFault.BEFORE) throw IOException("storage error")
        if (fault == PreferenceFault.UNREADABLE_SETTINGS_BEFORE) {
            unreadableSettings = true
            throw IOException("storage error")
        }
        if (settings != null) {
            val current = this.settings
            val guests = current.guestPreferences.filterKeys { it !in includedSites } + settings.guestPreferences.filterKeys { it in includedSites }
            this.settings = if (fault == PreferenceFault.OTHER_VALUE) {
                BackupSettings.fromAppSettings(AppSettings(cornerRadiusScale = 1.25f))
            } else {
                BackupSettings.fromAppSettings(settings.applyTo(current.applyTo(AppSettings()), includedSites), guests)
            }
        }
        for ((site, searches) in savedSearches) {
            this.savedSearches[site to searches.scope] = if (fault == PreferenceFault.OTHER_VALUE) listOf("other") else searches.queries
        }
        if (fault == PreferenceFault.UNACKNOWLEDGED) return
        if (fault != null && fault != PreferenceFault.AFTER && fault != PreferenceFault.UNREADABLE_SEARCHES_AFTER) {
            throw IOException("storage error")
        }
        onCommitted()
        if (fault == PreferenceFault.UNREADABLE_SEARCHES_AFTER) {
            unreadableSearches = savedSearches.keys.single()
            throw IOException("storage error")
        }
        if (fault == PreferenceFault.AFTER) throw IOException("storage error")
    }

    override suspend fun reloadDownloadSettings(): DownloadSettingsReload {
        reloadCalls++
        if (failSettingsReadAfterReload) unreadableSettings = true
        val previous = activeDownload
        return when (reloadFault) {
            ReloadFault.ERROR -> throw IOException("reload error")
            ReloadFault.MISMATCH -> DownloadSettingsReload(previous, previous)
            null -> {
                activeDownload = settings.download
                DownloadSettingsReload(previous, activeDownload)
            }
        }
    }

    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?, onCommitted: () -> Unit) {
        writes += "account:${site.id}"
        accounts[site] = credentials
        onCommitted()
    }
}
