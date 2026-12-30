package net.exyz.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
        assertEquals(RestoreStatus.NOT_ATTEMPTED, paused.report.outcomes.getValue(RestoreTarget(RestoreCategory.SAVED_SEARCHES, Site.BLEP)).status)
        assertEquals(BackupImpactStatus.CHANGE, paused.plan.settings.overall)
        assertEquals(BackupImpactStatus.CHANGE, paused.plan.sites.getValue(Site.BLEP).savedSearches.status)
        assertTrue(coordinator.restore(paused.plan, paused.report) {}.report.complete)
        assertFalse(store.settings.showNotes)
        assertEquals(listOf("search-20"), store.savedSearches[Site.BLEP to Site.BLEP.id])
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
        assertEquals(listOf("artist_99"), store.libraries.getValue(site).artistSubscriptions.map { it.artistTag })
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
    refresh: (BackupRestoreResult) -> Unit,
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
    var beforeLibraryWrite: ((RestoreCategory) -> Unit)? = null
    var onBeforeLibraryWrite: (suspend (RestoreCategory) -> Unit)? = null
    var beforePreferencesWrite: (suspend () -> Unit)? = null
    var failLibrary: RestoreTarget? = null
    var libraryFault = LibraryFault.BEFORE
    var unreadable: Site? = null
    var unreadableCredentials: Site? = null
    var unreadableSearches: Site? = null
    var unreadableSettings = false

    override suspend fun readLibrary(site: Site, includeHistory: Boolean): BackupSiteSnapshot {
        reads += "library:${site.id}:$includeHistory"
        if (site == unreadable) throw IOException("storage error")
        val library = libraries.getValue(site)
        return if (includeHistory) library else library.copy(browsingHistory = null)
    }

    override suspend fun readAllSavedSearches(site: Site): List<String> {
        reads += "search:${site.id}"
        return listOf("${site.id}-search")
    }

    override suspend fun readSavedSearches(site: Site, scope: String?): List<String> {
        reads += "search:${site.id}:$scope"
        if (site == unreadableSearches) throw IOException("search error")
        return savedSearches[site to scope].orEmpty()
    }

    override suspend fun readSettings(): BackupSettings {
        reads += "settings"
        if (unreadableSettings) throw IOException("settings error")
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
    ) {
        beforePreferencesWrite?.invoke()
        writes += "preferences"
        if (failPreferences) throw IOException("storage")
        if (settings != null) {
            val current = this.settings
            val guests = current.guestPreferences.filterKeys { it !in includedSites } + settings.guestPreferences.filterKeys { it in includedSites }
            this.settings = BackupSettings.fromAppSettings(settings.applyTo(current.applyTo(AppSettings()), includedSites), guests)
        }
        for ((site, searches) in savedSearches) this.savedSearches[site to searches.scope] = searches.queries
    }

    override suspend fun saveCredentials(site: Site, credentials: Credentials, expected: BackupAccount?) {
        writes += "account:${site.id}"
        accounts[site] = credentials
    }
}
