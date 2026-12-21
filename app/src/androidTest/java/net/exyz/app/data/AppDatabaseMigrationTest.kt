package net.exyz.app.data

import android.database.sqlite.SQLiteDatabase
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDatabaseMigrationTest {
    @Test
    fun v4DatabaseMigratesPreservingBookmarksAndDownloads() = verifyMigration(4)

    @Test
    fun v6DatabaseMigratesPreservingLibraryAndSupportingPoolDaos() = verifyMigration(6)

    @Test
    fun v7DatabaseMigratesPreservingDownloadsAndSupportingOfflineNotes() = verifyMigration(7)

    @Test
    fun v8PreservesLibraryAndSupportsBookmarkFoldersAndBrowsingHistory() = verifyMigration(8)

    private fun verifyMigration(version: Int) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-$version-9-${System.nanoTime()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        context.deleteDatabase(name)

        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `bookmarks` (`site` TEXT NOT NULL, `postId` INTEGER NOT NULL, " +
                    "`position` INTEGER NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`site`, `postId`))",
            )
            val poolCountColumn = if (version >= 7) ", `poolPostCount` INTEGER" else ""
            val metadataColumns = if (version >= 8) ", `width` INTEGER, `height` INTEGER, `hasNotes` INTEGER" else ""
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `downloads` (`site` TEXT NOT NULL, `postId` INTEGER NOT NULL, " +
                    "`filename` TEXT NOT NULL, `mime` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `artists` TEXT NOT NULL, " +
                    "`ext` TEXT NOT NULL, `location` TEXT NOT NULL, `state` TEXT NOT NULL, `progress` REAL, " +
                    "`bytesDownloaded` INTEGER NOT NULL, `totalBytes` INTEGER NOT NULL, `downloadId` INTEGER, " +
                    "`localUri` TEXT, `relativePath` TEXT, `permissionDenied` INTEGER NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `poolId` INTEGER, `poolName` TEXT, " +
                    "`poolPosition` INTEGER, `rating` TEXT, `tags` TEXT$poolCountColumn$metadataColumns, " +
                    "PRIMARY KEY(`site`, `postId`))",
            )
            database.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            database.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'v4-identity')")
            database.execSQL(
                "INSERT INTO bookmarks (site, postId, position, payload) VALUES ('e621', 42, 0, 'bookmark payload')",
            )
            database.execSQL(
                "INSERT INTO downloads (site, postId, filename, mime, sourceUrl, artists, ext, location, state, " +
                    "progress, bytesDownloaded, totalBytes, downloadId, localUri, relativePath, permissionDenied, " +
                    "createdAt, updatedAt, poolId, poolName, poolPosition, rating, tags) VALUES " +
                    "('e621', 7, 'saved.png', 'image/png', 'https://e621.net/posts/7', 'artist_one', 'png', " +
                    "'downloads', 'DONE', 1.0, 10, 10, NULL, 'content://local/7', 'downloads/saved.png', 0, " +
                    "1000, 2000, NULL, NULL, NULL, 's', 'artist_one')",
            )
            if (version >= 6) {
                database.execSQL(
                    "CREATE TABLE artist_subscriptions (site TEXT NOT NULL, artistTag TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, lastSeenPostId INTEGER, PRIMARY KEY(site, artistTag))",
                )
                database.execSQL("INSERT INTO artist_subscriptions VALUES ('blep', 'legacy_artist', 80, 321)")
            }
            if (version >= 7) {
                database.execSQL(
                    "CREATE TABLE pool_bookmarks (site TEXT NOT NULL, poolId INTEGER NOT NULL, " +
                        "name TEXT NOT NULL, description TEXT NOT NULL, category TEXT NOT NULL, " +
                        "postCount INTEGER NOT NULL, coverUrl TEXT, coverFilterKey TEXT, " +
                        "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(site, poolId))",
                )
                database.execSQL(
                    "CREATE TABLE pool_reading_progress (site TEXT NOT NULL, poolId INTEGER NOT NULL, " +
                        "lastPostId INTEGER, lastPageIndex INTEGER NOT NULL, totalPosts INTEGER NOT NULL, " +
                        "completed INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(site, poolId))",
                )
                database.execSQL(
                    "INSERT INTO pool_bookmarks VALUES " +
                        "('e621', 80, 'Legacy Pool', 'desc', 'series', 2, NULL, NULL, 100, 200)",
                )
                database.execSQL("INSERT INTO pool_reading_progress VALUES ('e621', 80, 7, 0, 2, 0, 300)")
            }
            if (version >= 8) {
                database.execSQL(
                    "CREATE TABLE offline_notes (site TEXT NOT NULL, postId INTEGER NOT NULL, " +
                        "notesJson TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(site, postId))",
                )
                database.execSQL("INSERT INTO offline_notes VALUES ('e621', 7, '[]', 1000)")
            }
            database.version = version
        }

        val migrations = when (version) {
            4 -> arrayOf(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
            6 -> arrayOf(MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
            7 -> arrayOf(MIGRATION_7_8, MIGRATION_8_9)
            else -> arrayOf(MIGRATION_8_9)
        }
        val database = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*migrations)
            .build()
        try {
            val bookmarks = database.bookmarkDao().loadAll(Site.E621.id)
            assertEquals(1, bookmarks.size)
            assertEquals(42L, bookmarks.single().postId)
            assertEquals(0, bookmarks.single().position)
            assertEquals("bookmark payload", bookmarks.single().payload)
            assertNull(bookmarks.single().folderId)
            if (version == 8) {
                assertEquals(OfflineNoteEntity("e621", 7, "[]", 1000), database.offlineNoteDao().load("e621", 7))
                val folders = database.bookmarkFolderDao()
                val bookmarkDao = database.bookmarkDao()
                val folder = BookmarkFolderEntity("e621", "studies", "Studies", 500)
                folders.insert(folder)
                folders.insert(folder.copy(site = "blep"))
                assertEquals(listOf(folder), folders.loadAll("e621"))
                assertEquals(1, bookmarkDao.moveFolder("e621", listOf(42L), folder.folderId))
                assertEquals(folder.folderId, bookmarkDao.loadAll("e621").single().folderId)
                assertTrue(folders.deleteFolderUncategorizing("e621", folder.folderId))
                assertEquals(bookmarks, bookmarkDao.loadAll("e621"))
                assertTrue(folders.loadAll("e621").isEmpty())
                assertEquals(listOf(folder.copy(site = "blep")), folders.loadAll("blep"))
            }

            val downloads = database.downloadDao().loadAll()
            assertEquals(1, downloads.size)
            val download = downloads.single()
            assertEquals(Site.E621.id, download.site)
            assertEquals(7L, download.postId)
            assertEquals("saved.png", download.filename)
            assertEquals("downloads/saved.png", download.relativePath)
            assertEquals("artist_one", download.tags)
            assertEquals(null, download.poolPostCount)
            assertNull(download.width)
            assertNull(download.height)
            assertNull(download.hasNotes)
            if (version >= 6) {
                assertEquals(ArtistSubscriptionEntity("blep", "legacy_artist", 80L, 321L),
                    database.artistSubscriptionDao().loadAll("blep").single())
                database.artistSubscriptionDao().delete("blep", "legacy_artist")
            }
            if (version == 6) {
                verifyPoolDaos(database)
            }
            if (version >= 7) {
                assertEquals("Legacy Pool", database.poolBookmarkDao().loadAll("e621").single().name)
                assertEquals(7L, database.readingProgressDao().loadAll("e621").single().lastPostId)
            }

            database.artistSubscriptionDao().insert(ArtistSubscriptionEntity("e621", "artist_one", 100L))
            database.artistSubscriptionDao().insert(ArtistSubscriptionEntity("e621", "artist_one", 999L))
            assertEquals(1, database.artistSubscriptionDao().count("e621"))
            assertEquals(100L, database.artistSubscriptionDao().loadAll("e621").single().createdAt)
            assertEquals(null, database.artistSubscriptionDao().loadAll("e621").single().lastSeenPostId)

            database.artistSubscriptionDao().updateLastSeen("e621", "artist_one", 500L)
            database.artistSubscriptionDao().updateLastSeen("e621", "artist_one", 200L)
            assertEquals(500L, database.artistSubscriptionDao().loadAll("e621").single().lastSeenPostId)
            database.artistSubscriptionDao().updateLastSeen("e621", "artist_one", 750L)
            assertEquals(750L, database.artistSubscriptionDao().loadAll("e621").single().lastSeenPostId)

            database.artistSubscriptionDao().insert(ArtistSubscriptionEntity("blep", "artist_two", 200L))
            assertEquals(1, database.artistSubscriptionDao().count(Site.BLEP.id))
            assertEquals("artist_two", database.artistSubscriptionDao().loadAll(Site.BLEP.id).single().artistTag)

            database.artistSubscriptionDao().delete("e621", "artist_one")
            assertEquals(0, database.artistSubscriptionDao().count("e621"))

            assertEquals(1, database.bookmarkDao().count(Site.E621.id))
            assertEquals(1, database.downloadDao().loadAll().size)
            verifyOfflineNotes(database)
            if (version == 8) verifyBrowsingHistory(database)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    private suspend fun verifyOfflineNotes(database: AppDatabase) {
        val notes = database.offlineNoteDao()
        val e621 = OfflineNoteEntity("e621", 7, "[]", 1000)
        val blep = OfflineNoteEntity("blep", 7, "[{\"id\":1}]", 2000)
        assertTrue(notes.upsertIfDownloaded(e621))
        assertFalse(notes.upsertIfDownloaded(blep))
        assertEquals(e621, notes.load("e621", 7))
        assertNull(notes.load("blep", 7))
        assertNull(notes.load("e621", 8))

        val downloads = database.downloadDao()
        downloads.replaceAll(
            items = downloads.loadAll().map { it.copy(width = 800, height = 600, hasNotes = true) },
            removedOfflineNotes = listOf(DownloadKey("e621", 7)),
        )
        assertNull(notes.load("e621", 7))
        val migrated = downloads.loadAll().single()
        assertEquals(800, migrated.width)
        assertEquals(600, migrated.height)
        assertEquals(true, migrated.hasNotes)

        downloads.replaceAll(items = emptyList())
        assertFalse(notes.upsertIfDownloaded(e621))
        assertNull(notes.load("e621", 7))
    }

    private suspend fun verifyBrowsingHistory(database: AppDatabase) {
        val history = database.browsingHistoryDao()
        val first = BrowsingHistoryEntity("e621", 10, 100, "{\"id\":10}")
        val second = BrowsingHistoryEntity("e621", 11, 100, "{\"id\":11}")
        val other = BrowsingHistoryEntity("blep", 10, 50, "{\"id\":10}")
        history.record(first, limit = 2)
        history.record(second, limit = 2)
        history.record(other, limit = 2)
        assertEquals(listOf(second, first), history.loadAll("e621"))
        assertEquals(listOf(other), history.loadAll("blep"))

        val updated = first.copy(viewedAt = 300, payload = "{\"id\":10,\"score\":5}")
        val third = BrowsingHistoryEntity("e621", 12, 250, "{\"id\":12}")
        history.record(updated, limit = 2)
        history.record(third, limit = 2)
        assertEquals(listOf(updated, third), history.loadAll("e621"))
        assertEquals(listOf(other), history.loadAll("blep"))

        history.delete("e621", 12)
        assertEquals(listOf(updated), history.loadAll("e621"))
        history.replaceAll("e621", listOf(third, second, first), limit = 2)
        assertEquals(listOf(third, second), history.loadAll("e621"))
        history.clear("e621")
        assertEquals(emptyList<BrowsingHistoryEntity>(), history.loadAll("e621"))
        assertEquals(listOf(other), history.loadAll("blep"))

        val store = RoomBrowsingHistoryStore(history)
        val repository = BrowsingHistoryRepository(store, Site.BLEP, now = { 500L })
        val post = repository.load().single().post.copy(rating = "s", tags = listOf("forest"), favorited = true)
        repository.record(post)
        val restored = repository.readSnapshot().single()
        assertEquals(500L, restored.viewedAt)
        assertEquals(post.copy(favorited = false), restored.post)
    }

    private suspend fun verifyPoolDaos(database: AppDatabase) {
        val bookmarks = database.poolBookmarkDao()
        val progress = database.readingProgressDao()
        val e621 = PoolBookmarkEntity("e621", 48, "comic", "story", "series", 3, "cover", 10, 20, "true:example")
        val blep = e621.copy(site = "blep", name = "other", coverFilterKey = null)
        bookmarks.insert(e621)
        bookmarks.mergeAll("blep", listOf(blep))
        assertEquals(e621, bookmarks.loadAll("e621").single())
        assertEquals(blep, bookmarks.loadAll("blep").single())
        bookmarks.replaceAll("e621", listOf(e621.copy(name = "renamed")))
        assertEquals("renamed", bookmarks.loadAll("e621").single().name)
        assertEquals(blep, bookmarks.loadAll("blep").single())

        val first = ReadingProgressEntity("e621", 48, 10, 0, 3, false, 40)
        val second = first.copy(site = "blep", lastPostId = 99, lastPageIndex = 2, completed = true)
        progress.insert(first)
        progress.mergeAll("blep", listOf(second))
        bookmarks.delete("e621", 48)
        assertEquals(emptyList<PoolBookmarkEntity>(), bookmarks.loadAll("e621"))
        assertEquals(first, progress.loadAll("e621").single())
        assertEquals(second, progress.loadAll("blep").single())
        progress.replaceAll("e621", emptyList())
        assertEquals(emptyList<ReadingProgressEntity>(), progress.loadAll("e621"))
        assertEquals(second, progress.loadAll("blep").single())
    }
}
