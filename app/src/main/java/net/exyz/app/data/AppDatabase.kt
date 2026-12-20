package net.exyz.app.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection

@Entity(tableName = "bookmarks", primaryKeys = ["site", "postId"])
internal data class BookmarkEntity(
    val site: String,
    val postId: Long,
    val position: Int,
    val payload: String,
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
)

@Entity(tableName = "artist_subscriptions", primaryKeys = ["site", "artistTag"])
internal data class ArtistSubscriptionEntity(
    val site: String,
    val artistTag: String,
    val createdAt: Long,
    val lastSeenPostId: Long? = null,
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
            "AND (lastSeenPostId IS NULL OR lastSeenPostId < :postId)",
    )
    abstract suspend fun updateLastSeen(site: String, artistTag: String, postId: Long)

    @Query("DELETE FROM artist_subscriptions WHERE site = :site AND artistTag = :artistTag")
    abstract suspend fun delete(site: String, artistTag: String)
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

    @Transaction
    open suspend fun replaceAll(site: String, items: List<BookmarkEntity>) {
        require(items.all { it.site == site })
        clear(site)
        insertAll(items)
    }
}

@Dao
internal abstract class DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt ASC")
    abstract suspend fun loadAll(): List<DownloadEntity>

    @Query("DELETE FROM downloads")
    abstract suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<DownloadEntity>)

    @Transaction
    open suspend fun replaceAll(items: List<DownloadEntity>) {
        clear()
        insertAll(items)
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

@Database(
    entities = [BookmarkEntity::class, DownloadEntity::class, ArtistSubscriptionEntity::class],
    version = 6,
    exportSchema = false,
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun downloadDao(): DownloadDao
    abstract fun artistSubscriptionDao(): ArtistSubscriptionDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "exyz.db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { instance = it }
            }
    }
}
