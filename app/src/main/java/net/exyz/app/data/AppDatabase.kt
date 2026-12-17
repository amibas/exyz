package net.exyz.app.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection

@Entity(tableName = "bookmarks")
internal data class BookmarkEntity(
    @PrimaryKey val postId: Long,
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
    val permissionDenied: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val poolId: Long? = null,
    val poolName: String? = null,
    val poolPosition: Int? = null,
)

@Dao
internal abstract class BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY position ASC")
    abstract suspend fun loadAll(): List<BookmarkEntity>

    @Query("SELECT COUNT(*) FROM bookmarks")
    abstract suspend fun count(): Int

    @Query("DELETE FROM bookmarks")
    abstract suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<BookmarkEntity>)

    @Transaction
    open suspend fun replaceAll(items: List<BookmarkEntity>) {
        clear()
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

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        for (sql in listOf(
            "ALTER TABLE downloads ADD COLUMN poolId INTEGER",
            "ALTER TABLE downloads ADD COLUMN poolName TEXT",
            "ALTER TABLE downloads ADD COLUMN poolPosition INTEGER",
        )) {
            val statement = connection.prepare(sql)
            try {
                statement.step()
            } finally {
                statement.close()
            }
        }
    }
}

@Database(entities = [BookmarkEntity::class, DownloadEntity::class], version = 2, exportSchema = false)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "exyz.db")
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
    }
}
