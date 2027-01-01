package net.exyz.app.data

import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.exyz.app.ExyzApp
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.Site
import net.exyz.app.model.computeSubscriptionUnread
import net.exyz.app.ui.about.TestPreferencesDataStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BackupRestoreLibraryTest {
    private fun withSettings(test: suspend (SettingsRepository) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            test(SettingsRepository(TestPreferencesDataStore(), scope))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun exportedCoverageRestoresAndSurvivesRoomReopen() = withSettings { settings ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = (context.applicationContext as ExyzApp).appContainer
        val site = Site.E621
        val other = Site.BLEP
        val incoming = ArtistSubscription(site, "artist", 30, 100, setOf(101L, 103L))
        val sourceDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val sourceLibraries = Site.entries.associateWith { SiteLibraryRepositories(context, sourceDb, it) }
        val sourceStore = LiveBackupStore(context, settings, sourceLibraries::getValue, app.downloadCoordinator)
        val json = try {
            sourceLibraries.getValue(site).artistSubscriptions.replaceSnapshot(listOf(incoming))
            sourceLibraries.getValue(other).artistSubscriptions.replaceSnapshot(listOf(ArtistSubscription(other, "artist", 15, 98, setOf(101L))))
            val file = context.cacheDir.resolve("backup-export-${System.nanoTime()}.json")
            try {
                file.writeText(BackupRestoreCoordinator(sourceStore) { 123L }.export(BackupExportOptions(includeHistory = false)))
                file.readText()
            } finally {
                file.delete()
            }
        } finally {
            sourceDb.close()
        }
        for (mode in RestoreMode.entries) for (local102 in listOf(false, true)) {
            val name = "backup-subscriptions-${System.nanoTime()}.db"
            var db = AppDatabase.create(context, name)
            try {
                val libraries = Site.entries.associateWith { SiteLibraryRepositories(context, db, it) }
                val local = libraries.getValue(site).artistSubscriptions
                val old = ArtistSubscription(site, "artist", 20, 100, if (local102) setOf(102L) else emptySet())
                local.replaceSnapshot(listOf(old, ArtistSubscription(site, "local_artist", 10, 80, setOf(81L))))
                libraries.getValue(other).artistSubscriptions.replaceSnapshot(listOf(ArtistSubscription(other, "artist", 1, 99, setOf(100L, 104L))))
                val historyPost = PostJson.fromJson(JSONObject().put("id", 500), site)
                libraries.getValue(site).browsingHistory.record(historyPost)
                val live = LiveBackupStore(context, settings, libraries::getValue, app.downloadCoordinator)
                val coordinator = BackupRestoreCoordinator(live)
                val backup = coordinator.preview(coordinator.inspect(json))
                val pending = local.captureReadSubscriptions()
                val result = coordinator.restore(coordinator.plan(backup, RestoreOptions(mode, applySettings = false))) {}
                assertTrue(result.report.complete)
                assertEquals(RestoreStatus.OMITTED, result.report.outcomes.getValue(RestoreTarget(RestoreCategory.BROWSING_HISTORY, site)).status)
                local.recordReads(pending, mapOf("artist" to setOf(105L), "local_artist" to setOf(103L)))
                db.close()
                db = AppDatabase.create(context, name)
                val reopened = SiteLibraryRepositories(context, db, site)
                val records = reopened.artistSubscriptions.readSnapshot().associateBy { it.artistTag }
                val expectedReads = if (mode == RestoreMode.MERGE && local102) setOf(101L, 102L, 103L) else setOf(101L, 103L)
                assertEquals(if (mode == RestoreMode.MERGE) expectedReads + 105L else expectedReads, records.getValue("artist").readPostIds)
                if (mode == RestoreMode.MERGE) assertEquals(setOf(81L, 103L), records.getValue("local_artist").readPostIds)
                assertEquals(mode == RestoreMode.MERGE, "local_artist" in records)
                val posts = (99L..103L).map { id ->
                    PostJson.fromJson(JSONObject().put("id", id).put("artists", JSONArray().put("artist")), site)
                }
                val unread = computeSubscriptionUnread(records.values.toList(), posts)
                assertEquals(if (mode == RestoreMode.MERGE && local102) emptySet<Long>() else setOf(102L), unread.newPostIds)
                assertEquals(listOf(500L), reopened.browsingHistory.readSnapshot().map { it.postId })
                val otherArtist = SiteLibraryRepositories(context, db, other).artistSubscriptions.readSnapshot().single()
                val otherExpected = if (mode == RestoreMode.MERGE) ArtistSubscription(other, "artist", 1, 99, setOf(100L, 101L, 104L))
                    else ArtistSubscription(other, "artist", 15, 98, setOf(101L))
                assertEquals(otherExpected, otherArtist)
            } finally {
                db.close()
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun omittedArtistsAndSitesKeepRoomReadsInEitherMode() = withSettings { settings ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = (context.applicationContext as ExyzApp).appContainer
        val raw = instrumentation.context.assets.open("v53-legacy/new-v1.json").bufferedReader().use { it.readText() }
        val partial = JSONObject(raw)
        val sites = partial.getJSONObject("payload").getJSONObject("sites")
        sites.remove(Site.BLEP.id)
        sites.getJSONObject(Site.E621.id).remove("artistSubscriptions")
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val libraries = Site.entries.associateWith { SiteLibraryRepositories(context, db, it) }
            val store = LiveBackupStore(context, settings, libraries::getValue, app.downloadCoordinator)
            val coordinator = BackupRestoreCoordinator(store)
            val file = coordinator.preview(coordinator.inspect(partial.toString()))
            val records = listOf(Site.E621, Site.BLEP).associateWith { listOf(ArtistSubscription(it, "artist", 30, 100, setOf(102L))) }
            for ((site, artists) in records) libraries.getValue(site).artistSubscriptions.replaceSnapshot(artists)
            for (mode in RestoreMode.entries) {
                val plan = coordinator.plan(file, RestoreOptions(mode, applySettings = false))
                val result = coordinator.restore(plan) {}.report
                assertTrue(result.complete)
                assertEquals(setOf(Site.BLEP), result.omittedSites)
                assertEquals(RestoreOutcome(RestoreStatus.OMITTED), result.outcomes[RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, Site.E621)])
                for ((site, artists) in records) assertEquals(artists, libraries.getValue(site).artistSubscriptions.readSnapshot())
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun realRepositoryRejectsLateReadsAndRestoreApprovalAfterMembershipChanges() = withSettings { settings ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = (context.applicationContext as ExyzApp).appContainer
        val name = "backup-guard-${System.nanoTime()}.db"
        var db = AppDatabase.create(context, name)
        try {
            val libraries = Site.entries.associateWith { SiteLibraryRepositories(context, db, it) }
            val repo = libraries.getValue(Site.E621).artistSubscriptions
            repo.replaceSnapshot(listOf(ArtistSubscription(Site.E621, "artist", 30, 100)))
            val stale = repo.readSnapshot()
            val live = LiveBackupStore(context, settings, libraries::getValue, app.downloadCoordinator)
            val target = RestoreTarget(RestoreCategory.ARTIST_SUBSCRIPTIONS, Site.E621)
            val store = object : BackupRestoreStore by live {
                var intervene = true
                override suspend fun replaceLibrary(
                    category: RestoreCategory, before: BackupSiteSnapshot, after: BackupSiteSnapshot, mode: RestoreMode, onCommitted: () -> Unit,
                ) {
                    if (RestoreTarget(category, before.site) == target && intervene) {
                        intervene = false
                        repo.recordReads(stale, mapOf("artist" to setOf(102L)))
                    }
                    live.replaceLibrary(category, before, after, mode, onCommitted)
                    if (RestoreTarget(category, before.site) == target) throw IOException("after commit")
                }
            }
            val coordinator = BackupRestoreCoordinator(store)
            val raw = InstrumentationRegistry.getInstrumentation().context.assets.open("v53-legacy/new-v1.json").bufferedReader().use { it.readText() }
            val file = coordinator.preview(coordinator.inspect(raw))
            val plan = coordinator.plan(file, RestoreOptions(RestoreMode.REPLACE, applySettings = false))
            val failingStore = object : ArtistSubscriptionStore by RoomArtistSubscriptionStore(db.artistSubscriptionDao()) {
                override suspend fun updateCoverage(site: String, change: SubscriptionReadChange): List<ArtistSubscriptionEntity> =
                    throw IOException("ordinary read failed")
            }
            val failingWriter = ArtistSubscriptionRepository(failingStore, Site.E621)
            val failed = runCatching { failingWriter.recordReads(stale, mapOf("artist" to setOf(104L))) }
            assertTrue(failed.exceptionOrNull() is IOException)
            assertEquals(stale, repo.readSnapshot())
            val paused = coordinator.restore(plan) {}
            assertTrue(paused.needsConfirmation)
            assertEquals(setOf(102L), repo.readSnapshot().single().readPostIds)
            val partial = coordinator.restore(paused.plan, paused.report) {}
            assertEquals(target, partial.report.stoppedAt)
            assertEquals(RestoreOutcome(RestoreStatus.RESTORED, 1), partial.report.outcomes[target])
            assertEquals(setOf(101L, 103L), repo.subscriptions.value.single().readPostIds)
            repo.recordReads(stale, mapOf("artist" to setOf(104L)))
            assertEquals(setOf(101L, 103L), repo.readSnapshot().single().readPostIds)
            val next = repo.captureReadSubscriptions()
            repo.recordReads(next, mapOf("artist" to setOf(106L)))
            val done = coordinator.restore(partial.plan, partial.report) {}
            assertTrue(done.report.complete)
            assertTrue(done.report.outcomes.getValue(target).skipped)
            assertEquals(setOf(101L, 103L, 106L), repo.readSnapshot().single().readPostIds)
            repo.unsubscribe("artist")
            repo.subscribe("artist")
            repo.recordReads(next, mapOf("artist" to setOf(105L)))
            db.close()
            db = AppDatabase.create(context, name)
            val reopened = SiteLibraryRepositories(context, db, Site.E621).artistSubscriptions.readSnapshot().single()
            assertEquals(null, reopened.lastSeenPostId)
            assertEquals(emptySet<Long>(), reopened.readPostIds)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun damagedRowsAppearingAtCommitSurviveMergeAndBlockOnlyTheirOwnImpact() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = (context.applicationContext as ExyzApp).appContainer
        val site = Site.BLEP
        val post = PostJson.fromJson(JSONObject().put("id", 42), site)
        val bookmark = BookmarkEntity(site.id, 1, 0, "{broken")
        val history = BrowsingHistoryEntity(site.id, 2, 10, PostJson.toJson(post).toString())
        val artist = ArtistSubscriptionEntity(site.id, "rating:s", 10)
        val cases = mapOf(
            RestoreCategory.POST_BOOKMARKS to BackupSiteSnapshot(
                site, bookmarks = BookmarkLibrarySnapshot(site, bookmarks = listOf(PostBookmark(post))),
            ),
            RestoreCategory.ARTIST_SUBSCRIPTIONS to BackupSiteSnapshot(
                site, artistSubscriptions = listOf(ArtistSubscription(site, "artist_one", 20)),
            ),
            RestoreCategory.BROWSING_HISTORY to BackupSiteSnapshot(
                site, browsingHistory = listOf(BrowsingHistoryEntry(site, post, 20)),
            ),
        )
        for ((damaged, incoming) in cases) {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                val libraries = SiteLibraryRepositories(context, db, site)
                val live = LiveBackupStore(context, app.settingsRepository, { libraries }, app.downloadCoordinator)
                val store = object : BackupRestoreStore by live {
                    override suspend fun replaceLibrary(
                        category: RestoreCategory,
                        before: BackupSiteSnapshot,
                        after: BackupSiteSnapshot,
                        mode: RestoreMode,
                        onCommitted: () -> Unit,
                    ) {
                        when (damaged) {
                            RestoreCategory.POST_BOOKMARKS -> db.bookmarkDao().insert(bookmark)
                            RestoreCategory.ARTIST_SUBSCRIPTIONS -> db.artistSubscriptionDao().insert(artist)
                            RestoreCategory.BROWSING_HISTORY -> db.browsingHistoryDao().upsert(history)
                            else -> error("Unexpected category")
                        }
                        live.replaceLibrary(category, before, after, mode, onCommitted)
                    }
                }
                val coordinator = BackupRestoreCoordinator(store)
                val envelope = backupObject(
                    "schemaVersion" to 1, "exportedAt" to 123L, "encrypted" to false,
                    "payload" to backupObject("sites" to backupObject(site.id to encodeSiteSnapshot(site, incoming))),
                )
                val backup = PreparedBackup.decode(writeBackupJson(envelope), null)
                val result = coordinator.restore(coordinator.plan(backup)) {}
                val target = RestoreTarget(damaged, site)
                assertEquals(target, result.report.stoppedAt)
                assertEquals(RestoreOutcome(RestoreStatus.UNKNOWN), result.report.outcomes[target])
                val impact = coordinator.plan(backup, RestoreOptions(RestoreMode.REPLACE)).sites.getValue(site)
                assertEquals(BackupImpactStatus.UNCHANGED, impact.readingProgress.status)
                val unknown = BackupCategoryImpact(BackupImpactStatus.UNKNOWN, incomingCount = 1)
                when (damaged) {
                    RestoreCategory.POST_BOOKMARKS -> {
                        assertEquals(unknown, impact.postBookmarks)
                        assertTrue(impact.bookmarkFolders.hasUnknownImpact)
                        assertEquals(listOf(bookmark), db.bookmarkDao().loadAll(site.id))
                    }
                    RestoreCategory.ARTIST_SUBSCRIPTIONS -> {
                        assertEquals(unknown, impact.artistSubscriptions)
                        assertEquals(listOf(artist), db.artistSubscriptionDao().loadAll(site.id))
                    }
                    RestoreCategory.BROWSING_HISTORY -> {
                        assertEquals(unknown, impact.browsingHistory)
                        assertEquals(listOf(history), db.browsingHistoryDao().loadAll(site.id))
                    }
                    else -> error("Unexpected category")
                }
            } finally {
                db.close()
            }
        }
    }
}
