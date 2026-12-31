package net.exyz.app.data

import android.content.Context
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.room3.migration.Migration
import kotlinx.coroutines.flow.Flow
import androidx.sqlite.SQLiteConnection
import net.exyz.app.model.BROWSING_HISTORY_LIMIT

@Entity(tableName = "bookmarks", primaryKeys = ["site", "postId"])
internal data class BookmarkEntity(
    val site: String,
    val postId: Long,
    val position: Int,
    val payload: String,
    val folderId: String? = null,
)

@Entity(tableName = "bookmark_folders", primaryKeys = ["site", "folderId"])
internal data class BookmarkFolderEntity(
    val site: String,
    val folderId: String,
    val name: String,
    val createdAt: Long,
)

@Entity(tableName = "downloads", primaryKeys = ["site", "postId"])
internal data class DownloadEntity(
    val site: String,
    val postId: Long,
    val filename: String,
    val mime: String,
    val sourceUrl: String,
    val artists: String,
    val ext: String,
    val location: String,
    val state: String,
    val progress: Float?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val downloadId: Long?,
    val localUri: String?,
    val relativePath: String? = null,
    val permissionDenied: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val poolId: Long? = null,
    val poolName: String? = null,
    val poolPosition: Int? = null,
    val rating: String? = null,
    val tags: String? = null,
    val poolPostCount: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val hasNotes: Boolean? = null,
    @ColumnInfo(defaultValue = "1") val standalone: Boolean,
)

@Entity(tableName = "download_pools", primaryKeys = ["site", "postId", "poolId"])
internal data class DownloadPoolEntity(
    val site: String,
    val postId: Long,
    @Embedded val membership: PoolMembership,
)

@Entity(tableName = "offline_notes", primaryKeys = ["site", "postId"])
internal data class OfflineNoteEntity(
    val site: String,
    val postId: Long,
    val notesJson: String,
    val updatedAt: Long,
)

@Entity(tableName = "artist_subscriptions", primaryKeys = ["site", "artistTag"])
internal data class ArtistSubscriptionEntity(
    val site: String,
    val artistTag: String,
    val createdAt: Long,
    val lastSeenPostId: Long? = null,
    @ColumnInfo(defaultValue = "''") val generation: String = "",
    @ColumnInfo(defaultValue = "''") val readPostIds: String = "",
)

@Entity(tableName = "pool_bookmarks", primaryKeys = ["site", "poolId"])
internal data class PoolBookmarkEntity(
    val site: String,
    val poolId: Long,
    val name: String,
    val description: String,
    val category: String,
    val postCount: Long,
    val coverUrl: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val coverFilterKey: String? = null,
)

@Entity(tableName = "pool_reading_progress", primaryKeys = ["site", "poolId"])
internal data class ReadingProgressEntity(
    val site: String,
    val poolId: Long,
    val lastPostId: Long?,
    val lastPageIndex: Int,
    val totalPosts: Int,
    val completed: Boolean,
    val updatedAt: Long,
)

@Entity(tableName = "browsing_history", primaryKeys = ["site", "postId"])
internal data class BrowsingHistoryEntity(
    val site: String,
    val postId: Long,
    val viewedAt: Long,
    val payload: String,
)

@Dao
internal abstract class ArtistSubscriptionDao {
    @Query("SELECT * FROM artist_subscriptions WHERE site = :site ORDER BY createdAt DESC, artistTag ASC")
    abstract suspend fun loadAll(site: String): List<ArtistSubscriptionEntity>

    @Query("SELECT COUNT(*) FROM artist_subscriptions WHERE site = :site")
    abstract suspend fun count(site: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(item: ArtistSubscriptionEntity)

    @Query(
        "UPDATE artist_subscriptions SET lastSeenPostId = :postId " +
            "WHERE site = :site AND artistTag = :artistTag " +
            "AND lastSeenPostId IS NULL",
    )
    abstract suspend fun updateLastSeen(site: String, artistTag: String, postId: Long)

    @Query(
        "UPDATE artist_subscriptions SET lastSeenPostId = :baseline, readPostIds = :readIds " +
            "WHERE site = :site AND artistTag = :artistTag AND generation = :generation",
    )
    protected abstract suspend fun updateCoverage(site: String, artistTag: String, generation: String, baseline: Long?, readIds: String): Int

    @Transaction
    open suspend fun updateCoverageBatch(site: String, change: SubscriptionReadChange): List<ArtistSubscriptionEntity> =
        loadAll(site).map { row ->
            val next = change.applyTo(row)
            if (next !== row) {
                check(updateCoverage(site, row.artistTag, row.generation, next.lastSeenPostId, next.readPostIds) == 1)
            }
            next
        }

    @Query("DELETE FROM artist_subscriptions WHERE site = :site AND artistTag = :artistTag")
    abstract suspend fun delete(site: String, artistTag: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<ArtistSubscriptionEntity>)

    @Query("DELETE FROM artist_subscriptions WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Transaction
    open suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
    }
}

@Dao
internal abstract class BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE site = :site ORDER BY position ASC")
    abstract suspend fun loadAll(site: String): List<BookmarkEntity>

    @Query("SELECT COUNT(*) FROM bookmarks WHERE site = :site")
    abstract suspend fun count(site: String): Int

    @Query("DELETE FROM bookmarks WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<BookmarkEntity>)

    @Query(
        "UPDATE bookmarks SET folderId = :folderId WHERE site = :site AND postId IN (:postIds) " +
            "AND (:folderId IS NULL OR EXISTS (SELECT 1 FROM bookmark_folders WHERE site = :site AND folderId = :folderId))",
    )
    abstract suspend fun moveFolder(site: String, postIds: List<Long>, folderId: String?): Int

    @Transaction
    open suspend fun moveFolders(site: String, postIds: Set<Long>, folderId: String?): Int =
        postIds.chunked(900).sumOf { moveFolder(site, it, folderId) }

    @Query("SELECT COALESCE(MIN(position) - 1, 0) FROM bookmarks WHERE site = :site")
    abstract suspend fun firstPosition(site: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(item: BookmarkEntity)

    @Transaction
    open suspend fun prepend(item: BookmarkEntity) {
        insert(item.copy(position = firstPosition(item.site)))
    }

    @Query("DELETE FROM bookmarks WHERE site = :site AND postId = :postId")
    abstract suspend fun delete(site: String, postId: Long)

    @Query("UPDATE bookmarks SET payload = :payload WHERE site = :site AND postId = :postId")
    abstract suspend fun updatePayload(site: String, postId: Long, payload: String)

    @Transaction
    open suspend fun replaceAll(site: String, items: List<BookmarkEntity>) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
    }
}

@Dao
internal abstract class BookmarkFolderDao {
    @Query("SELECT * FROM bookmark_folders WHERE site = :site ORDER BY createdAt ASC, folderId ASC")
    abstract suspend fun loadAll(site: String): List<BookmarkFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insert(item: BookmarkFolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<BookmarkFolderEntity>)

    @Query("UPDATE bookmark_folders SET name = :name WHERE site = :site AND folderId = :folderId")
    abstract suspend fun rename(site: String, folderId: String, name: String): Int

    @Query("UPDATE bookmarks SET folderId = NULL WHERE site = :site AND folderId = :folderId")
    abstract suspend fun clearAssignments(site: String, folderId: String)

    @Query("DELETE FROM bookmark_folders WHERE site = :site AND folderId = :folderId")
    abstract suspend fun deleteRow(site: String, folderId: String): Int

    @Query("DELETE FROM bookmark_folders WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Query("DELETE FROM bookmarks WHERE site = :site")
    abstract suspend fun clearBookmarks(site: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertBookmarks(items: List<BookmarkEntity>)

    /** Atomically returns every Post Bookmark in the folder to Uncategorized before removing it. */
    @Transaction
    open suspend fun deleteFolderUncategorizing(site: String, folderId: String): Boolean {
        clearAssignments(site, folderId)
        return deleteRow(site, folderId) > 0
    }

    @Transaction
    open suspend fun replaceLibrary(
        site: String,
        folders: List<BookmarkFolderEntity>,
        bookmarks: List<BookmarkEntity>,
    ) {
        require(folders.all { it.site == site })
        require(bookmarks.all { it.site == site })
        clearBookmarks(site)
        clear(site)
        insertAll(folders)
        insertBookmarks(bookmarks)
    }
}

@Dao
internal abstract class PoolBookmarkDao {
    @Query("SELECT * FROM pool_bookmarks WHERE site = :site ORDER BY createdAt DESC, poolId ASC")
    abstract suspend fun loadAll(site: String): List<PoolBookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insert(item: PoolBookmarkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<PoolBookmarkEntity>)

    @Transaction
    open suspend fun mergeAll(site: String, items: List<PoolBookmarkEntity>) {
        require(items.all { it.site == site })
        insertAll(items)
    }

    @Query("DELETE FROM pool_bookmarks WHERE site = :site AND poolId = :poolId")
    abstract suspend fun delete(site: String, poolId: Long)

    @Query("DELETE FROM pool_bookmarks WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Transaction
    open suspend fun replaceAll(site: String, items: List<PoolBookmarkEntity>) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
    }
}

@Dao
internal abstract class ReadingProgressDao {
    @Query("SELECT * FROM pool_reading_progress WHERE site = :site ORDER BY updatedAt DESC, poolId ASC")
    abstract suspend fun loadAll(site: String): List<ReadingProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insert(item: ReadingProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<ReadingProgressEntity>)

    @Transaction
    open suspend fun mergeAll(site: String, items: List<ReadingProgressEntity>) {
        require(items.all { it.site == site })
        insertAll(items)
    }

    @Query("DELETE FROM pool_reading_progress WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Transaction
    open suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
    }
}

@Dao
internal abstract class BrowsingHistoryDao {
    @Query("SELECT * FROM browsing_history WHERE site = :site ORDER BY viewedAt DESC, postId DESC")
    abstract suspend fun loadAll(site: String): List<BrowsingHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: BrowsingHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<BrowsingHistoryEntity>)

    @Query("DELETE FROM browsing_history WHERE site = :site AND postId = :postId")
    abstract suspend fun delete(site: String, postId: Long)

    @Query("DELETE FROM browsing_history WHERE site = :site")
    abstract suspend fun clear(site: String)

    @Query(
        "DELETE FROM browsing_history WHERE site = :site AND postId NOT IN (" +
            "SELECT postId FROM browsing_history WHERE site = :site " +
            "ORDER BY viewedAt DESC, postId DESC LIMIT :limit)",
    )
    abstract suspend fun prune(site: String, limit: Int)

    @Transaction
    open suspend fun record(item: BrowsingHistoryEntity, limit: Int) {
        require(limit > 0)
        upsert(item)
        prune(item.site, limit)
    }

    @Transaction
    open suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntity>, limit: Int = BROWSING_HISTORY_LIMIT) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
        prune(site, limit)
    }
}

@Dao
internal abstract class OfflineNoteDao {
    @Query("SELECT * FROM offline_notes WHERE site = :site AND postId = :postId LIMIT 1")
    abstract suspend fun load(site: String, postId: Long): OfflineNoteEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM downloads WHERE site = :site AND postId = :postId)")
    abstract suspend fun hasDownload(site: String, postId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: OfflineNoteEntity)

    /**
     * Atomically persists Notes only while the matching download still exists, preventing a
     * concurrent delete from leaving an orphaned offline_notes row behind.
     */
    @Transaction
    open suspend fun upsertIfDownloaded(item: OfflineNoteEntity): Boolean {
        if (!hasDownload(item.site, item.postId)) return false
        upsert(item)
        return true
    }
}

@Dao
internal abstract class DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt ASC")
    abstract suspend fun loadAll(): List<DownloadEntity>

    @Query("SELECT * FROM download_pools ORDER BY rowid")
    protected abstract suspend fun loadPools(): List<DownloadPoolEntity>

    @Transaction
    open suspend fun loadSnapshot() = DownloadSnapshot(loadAll(), loadPools())

    @Query("DELETE FROM download_pools")
    protected abstract suspend fun clearPools()

    @Insert
    protected abstract suspend fun insertPools(items: List<DownloadPoolEntity>)

    @Query("DELETE FROM downloads")
    protected abstract suspend fun clear()

    @Query("DELETE FROM offline_notes WHERE site = :site AND postId = :postId")
    abstract suspend fun deleteOfflineNote(site: String, postId: Long)

    @Insert
    protected abstract suspend fun insertAll(items: List<DownloadEntity>)

    @Transaction
    open suspend fun replaceAll(
        items: List<DownloadEntity>,
        pools: List<DownloadPoolEntity>,
        removedOfflineNotes: Collection<DownloadKey> = emptyList(),
    ) {
        clearPools()
        clear()
        insertAll(items)
        insertPools(pools)
        for (key in removedOfflineNotes) deleteOfflineNote(key.site, key.postId)
    }
}

private fun SQLiteConnection.execute(sql: String) {
    val statement = prepare(sql)
    try {
        statement.step()
    } finally {
        statement.close()
    }
}

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        for (sql in listOf(
            "ALTER TABLE downloads ADD COLUMN poolId INTEGER",
            "ALTER TABLE downloads ADD COLUMN poolName TEXT",
            "ALTER TABLE downloads ADD COLUMN poolPosition INTEGER",
        )) {
            connection.execute(sql)
        }
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) {
        for (sql in listOf(
            "ALTER TABLE downloads ADD COLUMN rating TEXT",
            "ALTER TABLE downloads ADD COLUMN tags TEXT",
            "CREATE TABLE bookmarks_new (" +
                "site TEXT NOT NULL, " +
                "postId INTEGER NOT NULL, " +
                "position INTEGER NOT NULL, " +
                "payload TEXT NOT NULL, " +
                "PRIMARY KEY(site, postId))",
            "INSERT INTO bookmarks_new (site, postId, position, payload) " +
                "SELECT 'e621', postId, position, payload FROM bookmarks",
            "DROP TABLE bookmarks",
            "ALTER TABLE bookmarks_new RENAME TO bookmarks",
        )) {
            connection.execute(sql)
        }
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE downloads ADD COLUMN relativePath TEXT")
    }
}

internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `artist_subscriptions` (" +
                "`site` TEXT NOT NULL, " +
                "`artistTag` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site`, `artistTag`))",
        )
    }
}

internal val MIGRATION_5_6 = object : Migration(5, 6) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE `artist_subscriptions` ADD COLUMN `lastSeenPostId` INTEGER")
    }
}

internal val MIGRATION_6_7 = object : Migration(6, 7) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE `downloads` ADD COLUMN `poolPostCount` INTEGER")
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `pool_bookmarks` (" +
                "`site` TEXT NOT NULL, " +
                "`poolId` INTEGER NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`description` TEXT NOT NULL, " +
                "`category` TEXT NOT NULL, " +
                "`postCount` INTEGER NOT NULL, " +
                "`coverUrl` TEXT, " +
                "`coverFilterKey` TEXT, " +
                "`createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site`, `poolId`))",
        )
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `pool_reading_progress` (" +
                "`site` TEXT NOT NULL, " +
                "`poolId` INTEGER NOT NULL, " +
                "`lastPostId` INTEGER, " +
                "`lastPageIndex` INTEGER NOT NULL, " +
                "`totalPosts` INTEGER NOT NULL, " +
                "`completed` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site`, `poolId`))",
        )
    }
}

internal val MIGRATION_7_8 = object : Migration(7, 8) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE `downloads` ADD COLUMN `width` INTEGER")
        connection.execute("ALTER TABLE `downloads` ADD COLUMN `height` INTEGER")
        connection.execute("ALTER TABLE `downloads` ADD COLUMN `hasNotes` INTEGER")
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `offline_notes` (" +
                "`site` TEXT NOT NULL, " +
                "`postId` INTEGER NOT NULL, " +
                "`notesJson` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site`, `postId`))",
        )
    }
}

internal val MIGRATION_8_9 = object : Migration(8, 9) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE `bookmarks` ADD COLUMN `folderId` TEXT")
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `bookmark_folders` (" +
                "`site` TEXT NOT NULL, " +
                "`folderId` TEXT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site`, `folderId`))",
        )
        connection.execute(
            "CREATE TABLE IF NOT EXISTS `browsing_history` (" +
                "`site` TEXT NOT NULL, " +
                "`postId` INTEGER NOT NULL, " +
                "`viewedAt` INTEGER NOT NULL, " +
                "`payload` TEXT NOT NULL, " +
                "PRIMARY KEY(`site`, `postId`))",
        )
    }
}

private val MIGRATION_9_10 = object : Migration(9, 10) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE downloads ADD COLUMN standalone INTEGER NOT NULL DEFAULT 1")
        connection.execute("UPDATE downloads SET standalone = 0 WHERE poolId IS NOT NULL")
        connection.execute(
            "CREATE TABLE download_pools (" +
                "site TEXT NOT NULL, postId INTEGER NOT NULL, poolId INTEGER NOT NULL, " +
                "poolName TEXT, poolPosition INTEGER, poolPostCount INTEGER, " +
                "PRIMARY KEY(site, postId, poolId))",
        )
        connection.execute(
            "INSERT INTO download_pools (site, postId, poolId, poolName, poolPosition, poolPostCount) " +
                "SELECT site, postId, poolId, poolName, poolPosition, poolPostCount FROM downloads WHERE poolId IS NOT NULL",
        )
    }
}

internal val MIGRATION_10_11 = object : Migration(10, 11) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execute("ALTER TABLE artist_subscriptions ADD COLUMN generation TEXT NOT NULL DEFAULT ''")
        connection.execute("ALTER TABLE artist_subscriptions ADD COLUMN readPostIds TEXT NOT NULL DEFAULT ''")
    }
}

@Database(
    entities = [
        BookmarkEntity::class,
        BookmarkFolderEntity::class,
        DownloadEntity::class,
        DownloadPoolEntity::class,
        ArtistSubscriptionEntity::class,
        PoolBookmarkEntity::class,
        ReadingProgressEntity::class,
        OfflineNoteEntity::class,
        BrowsingHistoryEntity::class,
    ],
    version = 11,
    exportSchema = false,
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun bookmarkFolderDao(): BookmarkFolderDao
    abstract fun downloadDao(): DownloadDao
    abstract fun artistSubscriptionDao(): ArtistSubscriptionDao
    abstract fun poolBookmarkDao(): PoolBookmarkDao
    abstract fun readingProgressDao(): ReadingProgressDao
    abstract fun offlineNoteDao(): OfflineNoteDao
    abstract fun browsingHistoryDao(): BrowsingHistoryDao

    companion object {
        fun create(context: Context, name: String = "exyz.db"): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                )
                .build()
    }
}
