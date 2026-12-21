package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site

internal interface PoolBookmarkStore {
    suspend fun loadAll(site: String): List<PoolBookmarkEntity>
    suspend fun find(site: String, poolId: Long): PoolBookmarkEntity?
    suspend fun insert(item: PoolBookmarkEntity)
    suspend fun insertAll(items: List<PoolBookmarkEntity>) {
        items.forEach { insert(it) }
    }
    suspend fun mergeAll(site: String, items: List<PoolBookmarkEntity>) {
        require(items.all { it.site == site })
        insertAll(items)
    }
    suspend fun delete(site: String, poolId: Long)
    suspend fun replaceAll(site: String, items: List<PoolBookmarkEntity>)
}

internal class RoomPoolBookmarkStore(
    private val dao: PoolBookmarkDao,
) : PoolBookmarkStore {
    override suspend fun loadAll(site: String): List<PoolBookmarkEntity> = dao.loadAll(site)

    override suspend fun find(site: String, poolId: Long): PoolBookmarkEntity? = dao.find(site, poolId)

    override suspend fun insert(item: PoolBookmarkEntity) = dao.insert(item)

    override suspend fun insertAll(items: List<PoolBookmarkEntity>) = dao.insertAll(items)

    override suspend fun mergeAll(site: String, items: List<PoolBookmarkEntity>) = dao.mergeAll(site, items)

    override suspend fun delete(site: String, poolId: Long) = dao.delete(site, poolId)

    override suspend fun replaceAll(site: String, items: List<PoolBookmarkEntity>) = dao.replaceAll(site, items)
}

internal interface ReadingProgressStore {
    suspend fun loadAll(site: String): List<ReadingProgressEntity>
    suspend fun find(site: String, poolId: Long): ReadingProgressEntity?
    suspend fun insert(item: ReadingProgressEntity)
    suspend fun insertAll(items: List<ReadingProgressEntity>) {
        items.forEach { insert(it) }
    }
    suspend fun mergeAll(site: String, items: List<ReadingProgressEntity>) {
        require(items.all { it.site == site })
        insertAll(items)
    }
    suspend fun delete(site: String, poolId: Long)
    suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>)
}

internal class RoomReadingProgressStore(
    private val dao: ReadingProgressDao,
) : ReadingProgressStore {
    override suspend fun loadAll(site: String): List<ReadingProgressEntity> = dao.loadAll(site)

    override suspend fun find(site: String, poolId: Long): ReadingProgressEntity? = dao.find(site, poolId)

    override suspend fun insert(item: ReadingProgressEntity) = dao.insert(item)

    override suspend fun insertAll(items: List<ReadingProgressEntity>) = dao.insertAll(items)

    override suspend fun mergeAll(site: String, items: List<ReadingProgressEntity>) = dao.mergeAll(site, items)

    override suspend fun delete(site: String, poolId: Long) = dao.delete(site, poolId)

    override suspend fun replaceAll(site: String, items: List<ReadingProgressEntity>) = dao.replaceAll(site, items)
}

internal class PoolBookmarkRepository(
    private val store: PoolBookmarkStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    private val _bookmarks = MutableStateFlow<List<PoolBookmark>>(emptyList())
    val bookmarks: StateFlow<List<PoolBookmark>> = _bookmarks.asStateFlow()
    private val _bookmarkedIds = MutableStateFlow<Set<Long>>(emptySet())
    val bookmarkedIds: StateFlow<Set<Long>> = _bookmarkedIds.asStateFlow()
    fun observeAll(): StateFlow<List<PoolBookmark>> = bookmarks
    fun observeBookmarkedIds(): StateFlow<Set<Long>> = bookmarkedIds

    suspend fun load(): List<PoolBookmark> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked() }
    }

    suspend fun isBookmarked(poolId: Long): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            poolId in _bookmarkedIds.value
        }
    }

    suspend fun bookmark(snapshot: PoolBookmark): PoolBookmark = withContext(Dispatchers.IO) {
        require(snapshot.site == site)
        mutex.withLock {
            ensureLoadedLocked()
            val existing = _bookmarks.value.firstOrNull { it.poolId == snapshot.poolId }
            val item = snapshot.copy(createdAt = existing?.createdAt ?: snapshot.createdAt)
            store.insert(item.toEntity())
            publish((_bookmarks.value.filterNot { it.poolId == item.poolId } + item).sortedWith(order))
            item
        }
    }

    suspend fun bookmark(
        poolId: Long,
        name: String,
        description: String,
        category: String,
        postCount: Long,
        coverUrl: String?,
        createdAt: Long = now(),
        updatedAt: Long = createdAt,
    ): PoolBookmark = bookmark(
        PoolBookmark(site, poolId, name, description, category, postCount, coverUrl, createdAt, updatedAt),
    )

    suspend fun unbookmark(poolId: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            store.delete(site.id, poolId)
            publish(_bookmarks.value.filterNot { it.poolId == poolId })
        }
    }

    suspend fun toggle(pool: PoolSummary, coverUrl: String?, filterKey: String?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            if (pool.id in _bookmarkedIds.value) {
                store.delete(site.id, pool.id)
                publish(_bookmarks.value.filterNot { it.poolId == pool.id })
                false
            } else {
                val time = now()
                val item = pool.bookmarkSnapshot(site, coverUrl, filterKey, time, time)
                store.insert(item.toEntity())
                publish((_bookmarks.value + item).sortedWith(order))
                true
            }
        }
    }

    suspend fun refresh(pool: PoolSummary, coverUrl: String?, filterKey: String?, updateCover: Boolean = true): PoolBookmark? =
        refresh(pool.bookmarkSnapshot(site, coverUrl, filterKey, 0L, now()), updateCover)

    /** Refreshes a saved bookmark and preserves its original creation time. */
    suspend fun refresh(snapshot: PoolBookmark, updateCover: Boolean = true): PoolBookmark? = withContext(Dispatchers.IO) {
        require(snapshot.site == site)
        mutex.withLock {
            ensureLoadedLocked()
            val existing = _bookmarks.value.firstOrNull { it.poolId == snapshot.poolId } ?: return@withLock null
            val item = snapshot.copy(
                createdAt = existing.createdAt,
                updatedAt = maxOf(snapshot.updatedAt, existing.updatedAt),
                coverUrl = if (updateCover) snapshot.coverUrl else existing.coverUrl,
                coverFilterKey = if (updateCover) snapshot.coverFilterKey else existing.coverFilterKey,
            )
            if (item.copy(updatedAt = existing.updatedAt) == existing) return@withLock existing
            store.insert(item.toEntity())
            publish((_bookmarks.value.filterNot { it.poolId == item.poolId } + item).sortedWith(order))
            item
        }
    }

    suspend fun refresh(
        poolId: Long,
        name: String,
        description: String,
        category: String,
        postCount: Long,
        coverUrl: String?,
        updatedAt: Long = now(),
    ): PoolBookmark? = refresh(
        PoolBookmark(site, poolId, name, description, category, postCount, coverUrl, 0L, updatedAt),
    )

    suspend fun readSnapshot(): List<PoolBookmark> = load()

    suspend fun writeSnapshot(items: List<PoolBookmark>) = replaceSnapshot(items)
    suspend fun writeAll(items: List<PoolBookmark>) = writeSnapshot(items)

    suspend fun replaceSnapshot(items: List<PoolBookmark>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        mutex.withLock {
            store.replaceAll(site.id, items.map { it.toEntity() })
            publish(items.sortedWith(order))
            loaded = true
        }
    }

    suspend fun mergeSnapshot(items: List<PoolBookmark>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        mutex.withLock {
            ensureLoadedLocked()
            val incoming = items.associateBy { it.poolId }
            val merged = _bookmarks.value.associateBy { it.poolId }.toMutableMap()
            val changed = ArrayList<PoolBookmark>(items.size)
            for ((poolId, item) in incoming) {
                val current = merged[poolId]
                if (current == null || item.updatedAt >= current.updatedAt) {
                    val next = item.copy(createdAt = current?.createdAt ?: item.createdAt)
                    merged[poolId] = next
                    changed += next
                }
            }
            store.mergeAll(site.id, changed.map { it.toEntity() })
            publish(merged.values.sortedWith(order))
        }
    }

    suspend fun mergeAll(items: List<PoolBookmark>) = mergeSnapshot(items)
    suspend fun replaceAll(items: List<PoolBookmark>) = replaceSnapshot(items)

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun reloadLocked(): List<PoolBookmark> {
        val items = store.loadAll(site.id).mapNotNull { entity ->
            if (entity.site == site.id) entity.toModel(site) else null
        }.distinctBy { it.poolId }.sortedWith(order)
        publish(items)
        loaded = true
        return items
    }

    private fun publish(items: List<PoolBookmark>) {
        _bookmarks.value = items
        _bookmarkedIds.value = items.mapTo(HashSet()) { it.poolId }
    }

    private companion object {
        val locks = Site.entries.associateWith { Mutex() }
        val order = compareByDescending<PoolBookmark> { it.createdAt }.thenBy { it.poolId }
    }
}

internal class ReadingProgressRepository(
    private val store: ReadingProgressStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    private val _progress = MutableStateFlow<List<ReadingProgress>>(emptyList())
    val progress: StateFlow<List<ReadingProgress>> = _progress.asStateFlow()
    val progressByPool: Flow<Map<Long, ReadingProgress>> = _progress.map { items -> items.associateBy { it.poolId } }
    fun observeAll(): StateFlow<List<ReadingProgress>> = progress

    suspend fun load(): List<ReadingProgress> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked() }
    }

    suspend fun load(poolId: Long): ReadingProgress? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            _progress.value.firstOrNull { it.poolId == poolId }
        }
    }

    fun observe(poolId: Long): Flow<ReadingProgress?> = progress.map { items ->
        items.firstOrNull { it.poolId == poolId }
    }

    fun observeForPool(poolId: Long): Flow<ReadingProgress?> = observe(poolId)

    suspend fun save(item: ReadingProgress): ReadingProgress = withContext(Dispatchers.IO) {
        require(item.site == site)
        mutex.withLock {
            ensureLoadedLocked()
            store.insert(item.toEntity())
            publish((_progress.value.filterNot { it.poolId == item.poolId } + item).sortedWith(order))
            item
        }
    }

    suspend fun save(
        poolId: Long,
        lastPostId: Long?,
        lastPageIndex: Int,
        totalPosts: Int,
        completed: Boolean,
        updatedAt: Long = now(),
    ): ReadingProgress = save(
        ReadingProgress(site, poolId, lastPostId, lastPageIndex, totalPosts, completed, updatedAt),
    )

    suspend fun clear(poolId: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            store.delete(site.id, poolId)
            publish(_progress.value.filterNot { it.poolId == poolId })
        }
    }

    suspend fun readSnapshot(): List<ReadingProgress> = load()
    suspend fun readAll(): List<ReadingProgress> = readSnapshot()

    suspend fun writeSnapshot(items: List<ReadingProgress>) = replaceSnapshot(items)
    suspend fun writeAll(items: List<ReadingProgress>) = writeSnapshot(items)

    suspend fun replaceSnapshot(items: List<ReadingProgress>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        mutex.withLock {
            store.replaceAll(site.id, items.map { it.toEntity() })
            publish(items.sortedWith(order))
            loaded = true
        }
    }

    suspend fun mergeSnapshot(items: List<ReadingProgress>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        mutex.withLock {
            ensureLoadedLocked()
            val merged = _progress.value.associateBy { it.poolId }.toMutableMap()
            val changed = ArrayList<ReadingProgress>(items.size)
            for (item in items) {
                val current = merged[item.poolId]
                if (current == null || item.updatedAt >= current.updatedAt) {
                    merged[item.poolId] = item
                    changed += item
                }
            }
            store.mergeAll(site.id, changed.map { it.toEntity() })
            publish(merged.values.sortedWith(order))
        }
    }

    suspend fun mergeAll(items: List<ReadingProgress>) = mergeSnapshot(items)
    suspend fun replaceAll(items: List<ReadingProgress>) = replaceSnapshot(items)

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun reloadLocked(): List<ReadingProgress> {
        val items = store.loadAll(site.id).mapNotNull { entity ->
            if (entity.site == site.id) entity.toModel(site) else null
        }.distinctBy { it.poolId }.sortedWith(order)
        publish(items)
        loaded = true
        return items
    }

    private fun publish(items: List<ReadingProgress>) {
        _progress.value = items
    }

    private companion object {
        val locks = Site.entries.associateWith { Mutex() }
        val order = compareByDescending<ReadingProgress> { it.updatedAt }.thenBy { it.poolId }
    }
}

private fun PoolSummary.bookmarkSnapshot(
    site: Site,
    coverUrl: String?,
    filterKey: String?,
    createdAt: Long,
    updatedAt: Long,
) = PoolBookmark(site, id, name, description, category, postCount, coverUrl, createdAt, updatedAt, filterKey)

private fun PoolBookmark.toEntity() = PoolBookmarkEntity(
    site.id, poolId, name, description, category, postCount, coverUrl, createdAt, updatedAt, coverFilterKey,
)

private fun PoolBookmarkEntity.toModel(site: Site) = PoolBookmark(
    site, poolId, name, description, category, postCount, coverUrl, createdAt, updatedAt, coverFilterKey,
)

private fun ReadingProgress.toEntity() = ReadingProgressEntity(
    site.id, poolId, lastPostId, lastPageIndex, totalPosts, completed, updatedAt,
)

private fun ReadingProgressEntity.toModel(site: Site) = ReadingProgress(
    site, poolId, lastPostId, lastPageIndex, totalPosts, completed, updatedAt,
)
