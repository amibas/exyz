package net.exyz.app.data

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.DownloadLocation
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

    @Test
    fun failedCollaborationWriteRollsBackAndRetryCommitsBothArtists() = withLegacyDatabase(10) { context, name ->
        val database = AppDatabase.create(context, name)
        try {
            val repository = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(database.artistSubscriptionDao()), Site.BLEP) { 1L }
            repository.subscribe("second")
            repository.updateLastSeen(mapOf("second" to 321L))
            val before = repository.readSnapshot()
            val reads = mapOf("legacy_artist" to setOf(324L), "second" to setOf(324L))
            val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, flags).use { sqlite ->
                sqlite.execSQL(
                    "CREATE TRIGGER reject_read BEFORE UPDATE ON artist_subscriptions WHEN NEW.artistTag = 'second' " +
                        "BEGIN SELECT RAISE(ABORT, 'controlled write failure'); END",
                )
                try {
                    repository.recordReads(before, reads)
                    org.junit.Assert.fail("Expected SQLite to reject the second artist")
                } catch (_: android.database.sqlite.SQLiteException) {
                    assertEquals(before, repository.subscriptions.value)
                    assertEquals(before, repository.readSnapshot())
                }
                sqlite.execSQL("DROP TRIGGER reject_read")
            }
            repository.recordReads(before, reads)
            assertEquals(reads, repository.readSnapshot().associate { it.artistTag to it.readPostIds })
        } finally {
            database.close()
        }
    }

    @Test
    fun v10SubscriptionCoverageSurvivesUpgradeAndReopen() = withLegacyDatabase(10) { context, name ->
        var database = AppDatabase.create(context, name)
        val repository = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(database.artistSubscriptionDao()), Site.BLEP)
        val legacy = repository.readSnapshot()
        assertEquals(321L, legacy.single().lastSeenPostId)
        repository.recordReads(legacy, mapOf("legacy_artist" to setOf(322L, 324L)))
        database.close()
        database = AppDatabase.create(context, name)
        try {
            val reopened = ArtistSubscriptionRepository(RoomArtistSubscriptionStore(database.artistSubscriptionDao()), Site.BLEP).readSnapshot().single()
            assertEquals(321L, reopened.lastSeenPostId)
            assertEquals(setOf(322L, 324L), reopened.readPostIds)
        } finally {
            database.close()
        }
    }

    @Test
    fun v9PreservesDownloadsNotesAndReadingProgressAcrossSnapshotWritesAndRestart() = withLegacyDatabase(9) { context, name ->
        val first = PoolMembership(80, "Legacy Pool", 1, 2)
        val second = PoolMembership(40, "Second", 0, 4)
        val shared = DownloadKey("e621", 12)
        val single = DownloadKey("e621", 7)
        val partial = DownloadKey("e621", 13)
        withDownloadStore(context, name) { database, store ->
            val records = store.load().associateBy { it.key }
            assertEquals(3, records.size)
            val page = records.getValue(shared)
            assertFalse(page.standalone)
            assertEquals(listOf(first), page.memberships)
            assertEquals(DownloadState.DONE, page.state)
            assertEquals("Translation", loadStoredOfflineNotes(database, Site.E621, 12)?.single()?.body)
            assertTrue(records.getValue(single).standalone)
            assertTrue(records.getValue(single).memberships.isEmpty())
            val unfinished = records.getValue(partial)
            assertEquals(DownloadState.QUEUED, unfinished.state)
            assertEquals(25L, unfinished.bytesDownloaded)
            assertFalse(unfinished.standalone)
            assertEquals(listOf(PoolMembership(90, null, null, null)), unfinished.memberships)

            assertFalse(store.save(records.values.map {
                if (it.key == shared) it.withSelections(false, listOf(first, first)) else it
            }, listOf(shared)))
            assertEquals(listOf(first), store.load().single { it.key == shared }.memberships)
            assertEquals("Translation", loadStoredOfflineNotes(database, Site.E621, 12)?.single()?.body)

            assertTrue(store.save(records.values.map {
                when (it.key) {
                    shared, single -> it.withSelections(it.standalone, it.memberships + second)
                    else -> it
                }
            }))
            assertTrue(store.save(store.load().map {
                if (it.key == partial) it.copy(progress = 0.5f, bytesDownloaded = 50) else it
            }))
        }
        withDownloadStore(context, name) { database, store ->
            val records = store.load().associateBy { it.key }
            val page = records.getValue(shared)
            assertEquals(listOf(first, second), page.memberships)
            assertFalse(page.standalone)
            assertEquals(DownloadLocation.PRIVATE, page.location)
            assertEquals("file:///private/12.png", page.localUri)
            assertEquals("pools/80/12.png", page.relativePath)
            assertEquals(800, page.width)
            assertEquals(600, page.height)
            assertEquals(true, page.hasNotes)
            assertEquals(listOf("forest"), page.tags)
            val standalone = records.getValue(single)
            assertTrue(standalone.standalone)
            assertEquals(listOf(second), standalone.memberships)
            assertEquals("content://local/7", standalone.localUri)
            assertEquals(DownloadLocation.DOWNLOADS, standalone.location)
            val unfinished = records.getValue(partial)
            assertEquals(50L, unfinished.bytesDownloaded)
            assertEquals(100L, unfinished.totalBytes)
            assertEquals(0.5f, unfinished.progress)
            assertEquals(DownloadState.QUEUED, unfinished.state)
            assertEquals(DownloadLocation.PICTURES, unfinished.location)
            assertEquals("pools/90/13.png", unfinished.relativePath)
            assertEquals(listOf(PoolMembership(90, null, null, null)), unfinished.memberships)

            assertTrue(store.save(records.values.map {
                if (it.key == shared) it.withSelections(false, listOf(first)) else it
            }))
            val retained = store.load()
            assertEquals(listOf(first), retained.single { it.key == shared }.memberships)
            assertEquals("Translation", loadStoredOfflineNotes(database, Site.E621, 12)?.single()?.body)
            assertTrue(store.save(retained.filterNot { it.key == shared }, listOf(shared)))
            assertNull(loadStoredOfflineNotes(database, Site.E621, 12))
            assertEquals(emptyList<Any>(), loadStoredOfflineNotes(database, Site.E621, 7))
            assertEquals(
                ReadingProgressEntity("e621", 80, 7, 0, 2, false, 300),
                RoomReadingProgressStore(database.readingProgressDao()).loadAll("e621").single(),
            )
        }
        withDownloadStore(context, name) { database, store ->
            assertFalse(store.load().any { it.key == shared })
            assertTrue(store.load().single { it.key == single }.standalone)
            assertNull(loadStoredOfflineNotes(database, Site.E621, 12))
            assertEquals(7L, RoomReadingProgressStore(database.readingProgressDao()).loadAll("e621").single().lastPostId)
        }
    }

    @Test
    fun legacyDownloadFileImportsPoolMembershipAndStandaloneSelection() = withLegacyDatabase(9) { context, name ->
        context.filesDir.mkdirs()
        context.filesDir.resolve("downloads.json").writeText(
            """[{"site":"blep","postId":101,"filename":"page.png","poolId":44,"poolName":"Legacy","poolPosition":0,"poolPostCount":3},{"site":"blep","postId":102,"filename":"single.png"}]""",
        )
        withDownloadStore(context, name) { _, store ->
            val records = store.load().associateBy { it.key }
            val grouped = records.getValue(DownloadKey("blep", 101))
            assertFalse(grouped.standalone)
            assertEquals(listOf(PoolMembership(44, "Legacy", 0, 3)), grouped.memberships)
            assertTrue(records.getValue(DownloadKey("blep", 102)).standalone)
        }
        withDownloadStore(context, name) { _, store ->
            val records = store.load().associateBy { it.key }
            assertEquals(listOf(PoolMembership(44, "Legacy", 0, 3)), records.getValue(DownloadKey("blep", 101)).memberships)
            assertTrue(records.getValue(DownloadKey("blep", 102)).standalone)
        }
    }

    @Test
    fun failedLegacyImportIsRetiredAfterFirstSuccessfulSnapshot() = withLegacyDatabase(9) { context, name ->
        withDownloadStore(context, name) { _, store ->
            store.load()
            context.getSharedPreferences("exyz_downloads", Context.MODE_PRIVATE).edit().putLong("post_555", 987L).commit()
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                raw.execSQL("CREATE TRIGGER reject_legacy BEFORE INSERT ON downloads WHEN NEW.postId = 555 BEGIN SELECT RAISE(FAIL, 'reject'); END")
                val imported = store.load()
                assertTrue(imported.any { it.postId == 555L })
                raw.execSQL("DROP TRIGGER reject_legacy")
                assertTrue(store.save(imported.filterNot { it.postId == 555L }))
            }
        }
        withDownloadStore(context, name) { _, store ->
            assertFalse(store.load().any { it.postId == 555L })
        }
    }

    private suspend fun withDownloadStore(
        context: Context,
        name: String,
        check: suspend (AppDatabase, DownloadStore) -> Unit,
    ) {
        val database = AppDatabase.create(context, name)
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val settings = SettingsRepository.create(InstrumentationRegistry.getInstrumentation().targetContext, scope)
            check(database, AndroidDownloadStore(context, database, settings))
        } finally {
            scope.cancel()
            database.close()
        }
    }

    private fun withLegacyDatabase(version: Int, verify: suspend (Context, String) -> Unit) = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-$version-${System.nanoTime()}.db"
        // Isolate legacy downloads.json and preferences from the running application.
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = target.cacheDir.resolve(name)
            override fun getSharedPreferences(key: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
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
            if (version >= 9) {
                database.execSQL("ALTER TABLE bookmarks ADD COLUMN folderId TEXT")
                database.execSQL(
                    "CREATE TABLE bookmark_folders (site TEXT NOT NULL, folderId TEXT NOT NULL, " +
                        "name TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(site, folderId))",
                )
                database.execSQL(
                    "CREATE TABLE browsing_history (site TEXT NOT NULL, postId INTEGER NOT NULL, " +
                        "viewedAt INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(site, postId))",
                )
                database.execSQL(
                    "INSERT INTO downloads (site, postId, filename, mime, sourceUrl, artists, ext, location, state, " +
                        "progress, bytesDownloaded, totalBytes, localUri, relativePath, permissionDenied, createdAt, " +
                        "updatedAt, poolId, poolName, poolPosition, poolPostCount, width, height, hasNotes, tags) VALUES " +
                        "('e621', 12, '12.png', 'image/png', 'https://e621.net/12.png', '[]', 'png', 'PRIVATE', " +
                        "'DONE', 1, 40, 40, 'file:///private/12.png', 'pools/80/12.png', 0, 10, 20, 80, 'Legacy Pool', " +
                        "1, 2, 800, 600, 1, '[\"forest\"]'), " +
                        "('e621', 13, '13.png', 'image/png', 'https://e621.net/13.png', '[]', 'png', 'PICTURES', " +
                        "'QUEUED', 0.25, 25, 100, NULL, 'pools/90/13.png', 0, 30, 40, 90, NULL, NULL, NULL, NULL, NULL, NULL, '[]')",
                )
                database.execSQL(
                    """INSERT INTO offline_notes VALUES ('e621', 12, '[{"id":1,"postId":12,"x":2,"y":3,"width":40,"height":10,"isActive":true,"body":"Translation"}]', 2000)""",
                )
            }
            if (version >= 10) {
                database.execSQL("ALTER TABLE downloads ADD COLUMN standalone INTEGER NOT NULL DEFAULT 1")
                database.execSQL("CREATE TABLE download_pools (site TEXT NOT NULL, postId INTEGER NOT NULL, poolId INTEGER NOT NULL, poolName TEXT, poolPosition INTEGER, poolPostCount INTEGER, PRIMARY KEY(site, postId, poolId))")
            }
            database.version = version
        }
        try {
            verify(context, name)
        } finally {
            context.deleteDatabase(name)
            target.deleteSharedPreferences(name)
            context.filesDir.deleteRecursively()
        }
    }

    private fun verifyMigration(version: Int) = withLegacyDatabase(version) { context, name ->
        val database = AppDatabase.create(context, name)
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
            assertEquals(500L, database.artistSubscriptionDao().loadAll("e621").single().lastSeenPostId)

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
            pools = emptyList(),
            removedOfflineNotes = listOf(DownloadKey("e621", 7)),
        )
        assertNull(notes.load("e621", 7))
        val migrated = downloads.loadAll().single()
        assertEquals(800, migrated.width)
        assertEquals(600, migrated.height)
        assertEquals(true, migrated.hasNotes)

        downloads.replaceAll(items = emptyList(), pools = emptyList())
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
