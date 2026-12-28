package net.exyz.app.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDatabaseMigrationTest {
    @Test
    fun downloadSnapshotRestoresEachSitesSelectionsEvenWhenLegacyPoolFieldsAreStale() {
        val post = DownloadEntity(
            site = "e621", postId = 12, filename = "12.png", mime = "image/png", sourceUrl = "https://example.com/12.png",
            artists = "", ext = "png", location = "PRIVATE", state = "DONE", progress = 1f, bytesDownloaded = 40,
            totalBytes = 40, downloadId = null, localUri = "file:///12.png", permissionDenied = false,
            createdAt = 1, updatedAt = 2, poolId = 99, standalone = false,
        )
        val a = PoolMembership(8, "A", 1, 3)
        val b = PoolMembership(4, "B", null, null)
        val other = PoolMembership(8, "Other", 3, 5)
        val snapshot = DownloadSnapshot(
            listOf(post, post.copy(site = "blep", standalone = true)),
            listOf(
                DownloadPoolEntity("e621", 12, a),
                DownloadPoolEntity("blep", 12, other),
                DownloadPoolEntity("e621", 12, b),
            ),
        )

        val records = snapshot.toRecords()
        val shared = records.getValue(DownloadKey("e621", 12))
        assertEquals(listOf(a, b), shared.memberships)
        assertEquals(8L, shared.poolId)
        assertFalse(shared.standalone)
        val single = records.getValue(DownloadKey("blep", 12))
        assertEquals(listOf(other), single.memberships)
        assertEquals(null, single.poolId)
        assertTrue(single.standalone)
    }

    private class RecordingConnection : SQLiteConnection {
        val prepared = mutableListOf<String>()
        val executed = mutableListOf<String>()
        var closed = false

        override fun prepare(sql: String): SQLiteStatement {
            prepared += sql
            return Statement(sql, executed)
        }

        override fun close() {
            closed = true
        }
    }

    private class Statement(
        private val sql: String,
        private val executed: MutableList<String>,
    ) : SQLiteStatement {
        var stepped = 0
        var closed = false

        override fun bindBlob(index: Int, value: ByteArray) = Unit
        override fun bindDouble(index: Int, value: Double) = Unit
        override fun bindLong(index: Int, value: Long) = Unit
        override fun bindText(index: Int, value: String) = Unit
        override fun bindNull(index: Int) = Unit
        override fun getBlob(index: Int): ByteArray = error("unused")
        override fun getDouble(index: Int): Double = error("unused")
        override fun getLong(index: Int): Long = error("unused")
        override fun getText(index: Int): String = error("unused")
        override fun isNull(index: Int): Boolean = error("unused")
        override fun getColumnCount(): Int = error("unused")
        override fun getColumnName(index: Int): String = error("unused")
        override fun getColumnType(index: Int): Int = error("unused")
        override fun reset() = Unit
        override fun clearBindings() = Unit

        override fun step(): Boolean {
            stepped++
            executed += sql.replace(Regex("\\s+"), " ").trim()
            return false
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun migration4To5CreatesArtistSubscriptionsTableWithoutTouchingExistingTables() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_4_5.migrate(connection)

        assertEquals(1, connection.prepared.size)
        assertEquals(1, connection.executed.size)
        val sql = connection.executed.single()
        assertTrue(sql.startsWith("CREATE TABLE IF NOT EXISTS `artist_subscriptions`"))
        assertTrue(sql.contains("`site` TEXT NOT NULL"))
        assertTrue(sql.contains("`artistTag` TEXT NOT NULL"))
        assertTrue(sql.contains("`createdAt` INTEGER NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(`site`, `artistTag`)"))
        assertFalse(sql.contains("bookmarks", ignoreCase = true))
        assertFalse(sql.contains("downloads", ignoreCase = true))
    }

    @Test
    fun migration5To6AddsNullableLastSeenPostIdColumn() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_5_6.migrate(connection)

        assertEquals(1, connection.prepared.size)
        assertEquals(1, connection.executed.size)
        val sql = connection.executed.single()
        assertTrue(sql.startsWith("ALTER TABLE `artist_subscriptions` ADD COLUMN `lastSeenPostId` INTEGER"))
        assertFalse(sql.contains("NOT NULL", ignoreCase = true))
    }

    @Test
    fun migration6To7CreatesPoolTablesAndAddsNullableDownloadCount() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_6_7.migrate(connection)

        assertEquals(3, connection.prepared.size)
        assertEquals(3, connection.executed.size)
        assertEquals("ALTER TABLE `downloads` ADD COLUMN `poolPostCount` INTEGER", connection.executed[0])
        val bookmarkSql = connection.executed[1]
        assertTrue(bookmarkSql.startsWith("CREATE TABLE IF NOT EXISTS `pool_bookmarks`"))
        assertTrue(bookmarkSql.contains("PRIMARY KEY(`site`, `poolId`)"))
        assertTrue(bookmarkSql.contains("`coverUrl` TEXT"))
        assertTrue(bookmarkSql.contains("`coverFilterKey` TEXT,"))
        val progressSql = connection.executed[2]
        assertTrue(progressSql.startsWith("CREATE TABLE IF NOT EXISTS `pool_reading_progress`"))
        assertTrue(progressSql.contains("`lastPostId` INTEGER"))
        assertTrue(progressSql.contains("`completed` INTEGER NOT NULL"))
        assertTrue(progressSql.contains("PRIMARY KEY(`site`, `poolId`)"))
    }

    @Test
    fun migration7To8AddsDownloadMetadataColumnsAndCreatesOfflineNotesTable() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_7_8.migrate(connection)

        assertEquals(4, connection.prepared.size)
        assertEquals(4, connection.executed.size)
        assertEquals("ALTER TABLE `downloads` ADD COLUMN `width` INTEGER", connection.executed[0])
        assertEquals("ALTER TABLE `downloads` ADD COLUMN `height` INTEGER", connection.executed[1])
        assertEquals("ALTER TABLE `downloads` ADD COLUMN `hasNotes` INTEGER", connection.executed[2])
        val notesSql = connection.executed[3]
        assertTrue(notesSql.startsWith("CREATE TABLE IF NOT EXISTS `offline_notes`"))
        assertTrue(notesSql.contains("`site` TEXT NOT NULL"))
        assertTrue(notesSql.contains("`postId` INTEGER NOT NULL"))
        assertTrue(notesSql.contains("`notesJson` TEXT NOT NULL"))
        assertTrue(notesSql.contains("`updatedAt` INTEGER NOT NULL"))
        assertTrue(notesSql.contains("PRIMARY KEY(`site`, `postId`)"))
        assertFalse(notesSql.contains("bookmarks", ignoreCase = true))
        assertFalse(notesSql.contains("downloads", ignoreCase = true))
    }

    @Test
    fun migration8To9AddsNullableBookmarkFolderIdAndCreatesBookmarkFoldersTable() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_8_9.migrate(connection)

        assertEquals(
            "ALTER TABLE `bookmarks` ADD COLUMN `folderId` TEXT",
            connection.executed.single { it.startsWith("ALTER TABLE `bookmarks`") },
        )
        val foldersSql = connection.executed.single { it.startsWith("CREATE TABLE IF NOT EXISTS `bookmark_folders`") }
        assertTrue(foldersSql.contains("`site` TEXT NOT NULL"))
        assertTrue(foldersSql.contains("`folderId` TEXT NOT NULL"))
        assertTrue(foldersSql.contains("`name` TEXT NOT NULL"))
        assertTrue(foldersSql.contains("`createdAt` INTEGER NOT NULL"))
        assertTrue(foldersSql.contains("PRIMARY KEY(`site`, `folderId`)"))
        assertFalse(foldersSql.contains("downloads", ignoreCase = true))
    }

    @Test
    fun migration8To9CreatesBrowsingHistoryTable() = runBlocking {
        val connection = RecordingConnection()

        MIGRATION_8_9.migrate(connection)

        val sql = connection.executed.single { it.startsWith("CREATE TABLE IF NOT EXISTS `browsing_history`") }
        assertTrue(sql.contains("`site` TEXT NOT NULL"))
        assertTrue(sql.contains("`postId` INTEGER NOT NULL"))
        assertTrue(sql.contains("`viewedAt` INTEGER NOT NULL"))
        assertTrue(sql.contains("`payload` TEXT NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(`site`, `postId`)"))
        assertFalse(sql.contains("DROP", ignoreCase = true))
        assertFalse(sql.contains("bookmarks", ignoreCase = true))
        assertFalse(sql.contains("downloads", ignoreCase = true))
    }
}
