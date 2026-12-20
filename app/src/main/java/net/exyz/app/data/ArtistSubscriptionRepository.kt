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
    suspend fun delete(site: String, artistTag: String)
}

internal class RoomArtistSubscriptionStore(
    private val dao: ArtistSubscriptionDao,
) : ArtistSubscriptionStore {
    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> = dao.loadAll(site)

    override suspend fun insert(item: ArtistSubscriptionEntity) = dao.insert(item)

    override suspend fun delete(site: String, artistTag: String) = dao.delete(site, artistTag)
}

internal class ArtistSubscriptionRepository(
    private val store: ArtistSubscriptionStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private val _subscriptions = MutableStateFlow<List<ArtistSubscription>>(emptyList())
    val subscriptions: StateFlow<List<ArtistSubscription>> = _subscriptions.asStateFlow()
    private val _subscribedArtistTags = MutableStateFlow<Set<String>>(emptySet())
    val subscribedArtistTags: StateFlow<Set<String>> = _subscribedArtistTags.asStateFlow()

    suspend fun load(): List<ArtistSubscription> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = store.loadAll(site.id)
                .mapNotNull { entity ->
                    if (entity.site != site.id) return@mapNotNull null
                    val validation = validateArtistTag(entity.artistTag)
                    if (validation is ArtistTagValidation.Valid) {
                        ArtistSubscription(site, validation.tag, entity.createdAt)
                    } else {
                        null
                    }
                }
                .distinctBy { it.artistTag }
                .sortedWith(order)
            publish(loaded)
            loaded
        }
    }

    /** Returns true when [rawTag] is valid and subscribed, including when already subscribed. */
    suspend fun subscribe(rawTag: String): Boolean {
        val validation = validateArtistTag(rawTag)
        if (validation !is ArtistTagValidation.Valid) return false
        val tag = validation.tag
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                if (tag in _subscribedArtistTags.value) return@withLock true
                val createdAt = now()
                store.insert(ArtistSubscriptionEntity(site.id, tag, createdAt))
                publish((_subscriptions.value + ArtistSubscription(site, tag, createdAt)).sortedWith(order))
                true
            }
        }
    }

    /** Returns true when [rawTag] is valid and unsubscribed, including when already absent. */
    suspend fun unsubscribe(rawTag: String): Boolean {
        val validation = validateArtistTag(rawTag)
        if (validation !is ArtistTagValidation.Valid) return false
        val tag = validation.tag
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                store.delete(site.id, tag)
                if (tag in _subscribedArtistTags.value) {
                    publish(_subscriptions.value.filterNot { it.artistTag == tag })
                }
                true
            }
        }
    }

    /** Returns whether [rawTag] is subscribed after toggling; rejected tags return false. */
    suspend fun toggle(rawTag: String): Boolean {
        val validation = validateArtistTag(rawTag)
        if (validation !is ArtistTagValidation.Valid) return false
        val tag = validation.tag
        return withContext(Dispatchers.IO) {
            mutex.withLock {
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
        }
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
