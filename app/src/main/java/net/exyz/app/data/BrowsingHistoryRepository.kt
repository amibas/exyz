package net.exyz.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import org.json.JSONException
import org.json.JSONObject

internal interface BrowsingHistoryStore {
    /** Returns the site's entries ordered by descending view time and Post ID. */
    suspend fun loadAll(site: String): List<BrowsingHistoryEntry>
    suspend fun record(site: String, entry: BrowsingHistoryEntry, limit: Int)
    suspend fun delete(site: String, postId: Long)
    suspend fun clear(site: String)
    suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntry>)
}

internal class RoomBrowsingHistoryStore(
    private val dao: BrowsingHistoryDao,
) : BrowsingHistoryStore {
    override suspend fun loadAll(site: String): List<BrowsingHistoryEntry> {
        val resolvedSite = requireNotNull(Site.fromId(site))
        return dao.loadAll(site).mapNotNull { entity ->
            try {
                val post = PostJson.fromJson(JSONObject(entity.payload), resolvedSite)
                if (post.id == entity.postId) {
                    BrowsingHistoryEntry(resolvedSite, post.withoutFavorite(), entity.viewedAt)
                } else null
            } catch (_: JSONException) {
                null
            }
        }
    }

    override suspend fun record(site: String, entry: BrowsingHistoryEntry, limit: Int) {
        require(entry.site.id == site)
        dao.record(entry.toEntity(), limit)
    }

    override suspend fun delete(site: String, postId: Long) = dao.delete(site, postId)

    override suspend fun clear(site: String) = dao.clear(site)

    override suspend fun replaceAll(site: String, items: List<BrowsingHistoryEntry>) {
        require(items.all { it.site.id == site })
        dao.replaceAll(site, items.map { it.toEntity() })
    }
}

internal class BrowsingHistoryRepository(
    private val store: BrowsingHistoryStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    private val _history = MutableStateFlow<List<BrowsingHistoryEntry>>(emptyList())
    val history: StateFlow<List<BrowsingHistoryEntry>> = _history.asStateFlow()

    suspend fun load(): List<BrowsingHistoryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked() }
    }

    suspend fun record(post: Post) = withContext(Dispatchers.IO) {
        require(post.site == site)
        mutex.withLock {
            ensureLoadedLocked()
            val entry = BrowsingHistoryEntry(site, post.withoutFavorite(), now())
            store.record(site.id, entry, MAX_ENTRIES)
            _history.value = buildList(_history.value.size + 1) {
                _history.value.filterTo(this) { it.postId != entry.postId }
                add(entry)
                sortWith(order)
                if (size > MAX_ENTRIES) removeAt(lastIndex)
            }
        }
    }

    suspend fun remove(postId: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            store.delete(site.id, postId)
            if (_history.value.any { it.postId == postId }) {
                _history.value = _history.value.filterNot { it.postId == postId }
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            store.clear(site.id)
            _history.value = emptyList()
            loaded = true
        }
    }

    suspend fun readSnapshot(): List<BrowsingHistoryEntry> = load()

    suspend fun replaceSnapshot(items: List<BrowsingHistoryEntry>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        mutex.withLock {
            val next = boundedSnapshot(items.asSequence())
            store.replaceAll(site.id, next)
            _history.value = next
            loaded = true
        }
    }

    suspend fun mergeSnapshot(items: List<BrowsingHistoryEntry>) = withContext(Dispatchers.IO) {
        require(items.all { it.site == site })
        if (items.isEmpty()) return@withContext
        mutex.withLock {
            val current = store.loadAll(site.id)
            val next = boundedSnapshot(current.asSequence() + items.asSequence())
            if (next != current) store.replaceAll(site.id, next)
            _history.value = next
            loaded = true
        }
    }

    private fun boundedSnapshot(items: Sequence<BrowsingHistoryEntry>): List<BrowsingHistoryEntry> {
        val unique = HashMap<Long, BrowsingHistoryEntry>()
        for (item in items) {
            val current = unique[item.postId]
            if (current == null || item.viewedAt > current.viewedAt) unique[item.postId] = item
        }
        return unique.values.sortedWith(order).take(MAX_ENTRIES).map { entry ->
            if (entry.post.favorited) entry.copy(post = entry.post.withoutFavorite()) else entry
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun reloadLocked(): List<BrowsingHistoryEntry> {
        val stored = store.loadAll(site.id)
        val bounded = if (stored.size > MAX_ENTRIES) stored.take(MAX_ENTRIES) else stored
        _history.value = bounded
        loaded = true
        return bounded
    }

    companion object {
        private const val MAX_ENTRIES = 500
        private val locks = Site.entries.associateWith { Mutex() }
        private val repositories = mutableMapOf<Site, BrowsingHistoryRepository>()
        private val order = compareByDescending<BrowsingHistoryEntry> { it.viewedAt }
            .thenByDescending { it.postId }

        fun get(context: Context, site: Site): BrowsingHistoryRepository = synchronized(repositories) {
            repositories.getOrPut(site) {
                val dao = AppDatabase.get(context).browsingHistoryDao()
                BrowsingHistoryRepository(RoomBrowsingHistoryStore(dao), site)
            }
        }
    }
}

internal class BrowsingHistoryRecorder(
    private val repository: BrowsingHistoryRepository,
    private val site: Site,
    private val enabled: () -> Boolean,
) {
    suspend fun postOpened(post: Post) {
        if (!enabled() || post.site != site) return
        repository.record(post)
    }
}

private fun Post.withoutFavorite(): Post = if (favorited) copy(favorited = false) else this

private fun BrowsingHistoryEntry.toEntity() = BrowsingHistoryEntity(
    site = site.id,
    postId = post.id,
    viewedAt = viewedAt,
    payload = PostJson.toJson(post).toString(),
)
