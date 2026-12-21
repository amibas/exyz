package net.exyz.app.data

import android.database.sqlite.SQLiteDatabase
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Test

class AppDatabaseMigrationTest {
    @Test
    fun v4DatabaseMigratesPreservingBookmarksAndDownloads() = verifyMigration(4)

    @Test
    fun v6DatabaseMigratesPreservingLibraryAndSupportingPoolDaos() = verifyMigration(6)

    private fun verifyMigration(version: Int) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-${version}-7-${System.nanoTime()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        context.deleteDatabase(name)

        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `bookmarks` (`site` TEXT NOT NULL, `postId` INTEGER NOT NULL, " +
                    "`position` INTEGER NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`site`, `postId`))",
            )
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `downloads` (`site` TEXT NOT NULL, `postId` INTEGER NOT NULL, " +
                    "`filename` TEXT NOT NULL, `mime` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `artists` TEXT NOT NULL, " +
                    "`ext` TEXT NOT NULL, `location` TEXT NOT NULL, `state` TEXT NOT NULL, `progress` REAL, " +
                    "`bytesDownloaded` INTEGER NOT NULL, `totalBytes` INTEGER NOT NULL, `downloadId` INTEGER, " +
                    "`localUri` TEXT, `relativePath` TEXT, `permissionDenied` INTEGER NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `poolId` INTEGER, `poolName` TEXT, " +
                    "`poolPosition` INTEGER, `rating` TEXT, `tags` TEXT, PRIMARY KEY(`site`, `postId`))",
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
            if (version == 6) {
                database.execSQL(
                    "CREATE TABLE artist_subscriptions (site TEXT NOT NULL, artistTag TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, lastSeenPostId INTEGER, PRIMARY KEY(site, artistTag))",
                )
                database.execSQL("INSERT INTO artist_subscriptions VALUES ('blep', 'legacy_artist', 80, 321)")
            }
            database.version = version
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*(if (version == 4) arrayOf(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7) else arrayOf(MIGRATION_6_7)))
            .build()
        try {
            val bookmarks = database.bookmarkDao().loadAll(Site.E621.id)
            assertEquals(1, bookmarks.size)
            assertEquals(42L, bookmarks.single().postId)
            assertEquals(0, bookmarks.single().position)
            assertEquals("bookmark payload", bookmarks.single().payload)

            val downloads = database.downloadDao().loadAll()
            assertEquals(1, downloads.size)
            val download = downloads.single()
            assertEquals(Site.E621.id, download.site)
            assertEquals(7L, download.postId)
            assertEquals("saved.png", download.filename)
            assertEquals("downloads/saved.png", download.relativePath)
            assertEquals("artist_one", download.tags)
            assertEquals(null, download.poolPostCount)
            if (version == 6) {
                assertEquals(ArtistSubscriptionEntity("blep", "legacy_artist", 80L, 321L),
                    database.artistSubscriptionDao().loadAll("blep").single())
                verifyPoolDaos(database)
                database.artistSubscriptionDao().delete("blep", "legacy_artist")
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
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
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
