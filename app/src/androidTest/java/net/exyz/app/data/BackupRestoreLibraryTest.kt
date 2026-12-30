package net.exyz.app.data

import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.ExyzApp
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.Site
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRestoreLibraryTest {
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
                        onCommitted: () -> Unit,
                    ) {
                        when (damaged) {
                            RestoreCategory.POST_BOOKMARKS -> db.bookmarkDao().insert(bookmark)
                            RestoreCategory.ARTIST_SUBSCRIPTIONS -> db.artistSubscriptionDao().insert(artist)
                            RestoreCategory.BROWSING_HISTORY -> db.browsingHistoryDao().upsert(history)
                            else -> error("Unexpected category")
                        }
                        live.replaceLibrary(category, before, after, onCommitted)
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
