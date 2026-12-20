package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.Site
import net.exyz.app.model.validateArtistTag

internal interface ArtistSubscriptionStore {
    suspend fun loadAll(site: String): List<ArtistSubscriptionEntity>
    suspend fun insert(item: ArtistSubscriptionEntity)
    suspend fun updateLastSeen(site: String, artistTag: String, postId: Long)
    suspend fun delete(site: String, artistTag: String)
}

internal class RoomArtistSubscriptionStore(
    private val dao: ArtistSubscriptionDao,
) : ArtistSubscriptionStore {
    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> = dao.loadAll(site)

    override suspend fun insert(item: ArtistSubscriptionEntity) = dao.insert(item)

    override suspend fun updateLastSeen(site: String, artistTag: String, postId: Long) =
        dao.updateLastSeen(site, artistTag, postId)

    override suspend fun delete(site: String, artistTag: String) = dao.delete(site, artistTag)
}

internal class ArtistSubscriptionRepository(
    private val store: ArtistSubscriptionStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    private val _subscriptions = MutableStateFlow<List<ArtistSubscription>>(emptyList())
    val subscriptions: StateFlow<List<ArtistSubscription>> = _subscriptions.asStateFlow()
    private val _subscribedArtistTags = MutableStateFlow<Set<String>>(emptySet())
    val subscribedArtistTags: StateFlow<Set<String>> = _subscribedArtistTags.asStateFlow()

    suspend fun load(): List<ArtistSubscription> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked() }
    }

    /** Returns true when [rawTag] is valid and subscribed, including when already subscribed. */
    suspend fun subscribe(rawTag: String): Boolean = mutate(rawTag) { tag ->
        if (tag in _subscribedArtistTags.value) return@mutate true
        val createdAt = now()
        store.insert(ArtistSubscriptionEntity(site.id, tag, createdAt))
        publish((_subscriptions.value + ArtistSubscription(site, tag, createdAt)).sortedWith(order))
        true
    }

    /** Returns true when [rawTag] is valid and unsubscribed, including when already absent. */
    suspend fun unsubscribe(rawTag: String): Boolean = mutate(rawTag) { tag ->
        store.delete(site.id, tag)
        if (tag in _subscribedArtistTags.value) {
            publish(_subscriptions.value.filterNot { it.artistTag == tag })
        }
        true
    }

    /** Returns whether [rawTag] is subscribed after toggling; rejected tags return false. */
    suspend fun toggle(rawTag: String): Boolean = mutate(rawTag) { tag ->
        if (tag in _subscribedArtistTags.value) {
            store.delete(site.id, tag)
            publish(_subscriptions.value.filterNot { it.artistTag == tag })
            false
        } else {
            val createdAt = now()
            store.insert(ArtistSubscriptionEntity(site.id, tag, createdAt))
            publish((_subscriptions.value + ArtistSubscription(site, tag, createdAt)).sortedWith(order))
            true
        }
    }

    /** Monotonically advances `lastSeenPostId` for subscribed artists on this Site. */
    suspend fun updateLastSeen(updates: Map<String, Long>) {
        if (updates.isEmpty()) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureLoadedLocked()
                val normalized = HashMap<String, Long>(updates.size)
                for ((rawTag, postId) in updates) {
                    if (postId <= 0L) continue
                    val valid = validateArtistTag(rawTag) as? ArtistTagValidation.Valid ?: continue
                    val prev = normalized[valid.tag]
                    if (prev == null || postId > prev) normalized[valid.tag] = postId
                }
                if (normalized.isEmpty()) return@withLock
                var changed = false
                val next = _subscriptions.value.map { sub ->
                    val target = normalized[sub.artistTag] ?: return@map sub
                    val current = sub.lastSeenPostId
                    if (current == null || target > current) {
                        store.updateLastSeen(site.id, sub.artistTag, target)
                        changed = true
                        sub.copy(lastSeenPostId = target)
                    } else {
                        sub
                    }
                }
                if (changed) publish(next)
            }
        }
    }

    private suspend fun mutate(rawTag: String, action: suspend (String) -> Boolean): Boolean {
        val validation = validateArtistTag(rawTag)
        if (validation !is ArtistTagValidation.Valid) return false
        val tag = validation.tag
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureLoadedLocked()
                action(tag)
            }
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun reloadLocked(): List<ArtistSubscription> {
        val items = store.loadAll(site.id)
            .mapNotNull { entity ->
                if (entity.site != site.id) return@mapNotNull null
                val validation = validateArtistTag(entity.artistTag)
                if (validation is ArtistTagValidation.Valid) {
                    ArtistSubscription(site, validation.tag, entity.createdAt, entity.lastSeenPostId)
                } else {
                    null
                }
            }
            .distinctBy { it.artistTag }
            .sortedWith(order)
        publish(items)
        loaded = true
        return items
    }

    private fun publish(items: List<ArtistSubscription>) {
        _subscriptions.value = items
        _subscribedArtistTags.value = items.mapTo(HashSet()) { it.artistTag }
    }

    private companion object {
        val locks = Site.entries.associateWith { Mutex() }
        val order = compareByDescending<ArtistSubscription> { it.createdAt }.thenBy { it.artistTag }
    }
}
