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
import net.exyz.app.model.artistSubscriptionOrder
import net.exyz.app.model.isEligibleArtistTag
import net.exyz.app.model.mergeArtistSubscriptionSnapshots
import net.exyz.app.model.validateArtistTag
import java.util.UUID

internal interface ArtistSubscriptionStore {
    suspend fun loadAll(site: String): List<ArtistSubscriptionEntity>
    suspend fun insert(item: ArtistSubscriptionEntity)
    suspend fun updateCoverage(items: List<ArtistSubscriptionEntity>)
    suspend fun delete(site: String, artistTag: String)
    suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>)
}

internal class RoomArtistSubscriptionStore(
    private val dao: ArtistSubscriptionDao,
) : ArtistSubscriptionStore {
    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> = dao.loadAll(site)

    override suspend fun insert(item: ArtistSubscriptionEntity) = dao.insert(item)

    override suspend fun updateCoverage(items: List<ArtistSubscriptionEntity>) = dao.updateCoverageBatch(items)

    override suspend fun delete(site: String, artistTag: String) = dao.delete(site, artistTag)

    override suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) = dao.replaceAll(site, items)
}

internal class ArtistSubscriptionRepository(
    private val store: ArtistSubscriptionStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    private var loaded = false
    @Volatile private var currentSubscriptions: List<ArtistSubscription> = emptyList()
    private val _subscriptions = MutableStateFlow<List<ArtistSubscription>>(emptyList())
    val subscriptions: StateFlow<List<ArtistSubscription>> = _subscriptions.asStateFlow()
    private val _subscribedArtistTags = MutableStateFlow<Set<String>>(emptySet())
    val subscribedArtistTags: StateFlow<Set<String>> = _subscribedArtistTags.asStateFlow()

    suspend fun load(): List<ArtistSubscription> = readSnapshot()

    fun captureReadSubscriptions(): List<ArtistSubscription> = currentSubscriptions

    /** Returns true when [rawTag] is valid and subscribed, including when already subscribed. */
    suspend fun subscribe(rawTag: String): Boolean = mutate(rawTag) { tag ->
        if (tag in _subscribedArtistTags.value) return@mutate true
        val createdAt = now()
        val generation = UUID.randomUUID().toString()
        store.insert(ArtistSubscriptionEntity(site.id, tag, createdAt, generation = generation))
        publish((_subscriptions.value + ArtistSubscription(site, tag, createdAt).apply { this.generation = generation }).sortedWith(artistSubscriptionOrder))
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
            val generation = UUID.randomUUID().toString()
            store.insert(ArtistSubscriptionEntity(site.id, tag, createdAt, generation = generation))
            publish((_subscriptions.value + ArtistSubscription(site, tag, createdAt).apply { this.generation = generation }).sortedWith(artistSubscriptionOrder))
            true
        }
    }

    /** Seeds an uninitialized baseline; an established baseline never moves. */
    suspend fun updateLastSeen(updates: Map<String, Long>) {
        val expected = readSnapshot()
        val seeds = mutableMapOf<String, Long>()
        for ((rawTag, postId) in updates) {
            val tag = (validateArtistTag(rawTag) as? ArtistTagValidation.Valid)?.tag ?: continue
            if (postId > 0L) seeds[tag] = maxOf(seeds[tag] ?: 0L, postId)
        }
        recordReads(expected, emptyMap(), seeds)
    }

    /** Callers capture subscriptions before launching: stale subscription generations are ignored. */
    suspend fun recordReads(expected: List<ArtistSubscription>, idsByArtist: Map<String, Set<Long>>, seeds: Map<String, Long> = emptyMap()) {
        if (idsByArtist.isEmpty() && seeds.isEmpty()) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val rows = store.loadAll(site.id)
                val generations = expected.asSequence().filter { it.site == site }.associate { it.artistTag to it.generation }
                val updates = rows.mapNotNull { row ->
                    if (generations[row.artistTag] != row.generation) return@mapNotNull null
                    val seed = seeds[row.artistTag]?.takeIf { it > 0L }
                    val baseline = row.lastSeenPostId ?: seed
                    val existing = decodeReadIds(row.readPostIds)
                    val added = idsByArtist[row.artistTag].orEmpty().filter { it > 0L && (baseline == null || it > baseline) }
                    val reads = existing + added
                    if (baseline == row.lastSeenPostId && reads == existing) null
                    else row.copy(lastSeenPostId = baseline, readPostIds = reads.sorted().joinToString(","))
                }
                if (updates.isNotEmpty()) store.updateCoverage(updates)
                reloadLocked()
            }
        }
    }

    suspend fun readSnapshot(forRestore: Boolean = false): List<ArtistSubscription> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked(forRestore) }
    }

    suspend fun replaceSnapshot(items: List<ArtistSubscription>, expected: List<ArtistSubscription>? = null) = withContext(Dispatchers.IO) {
        validateSnapshot(items)
        mutex.withLock {
            if (expected != null) {
                val current = reloadLocked(forRestore = true)
                if (current != expected || current.zip(expected).any { (actual, prior) -> actual.generation != prior.generation }) {
                    throw RestoreConflict()
                }
            }
            val next = mergeArtistSubscriptionSnapshots(items.asSequence())
            store.replaceAll(site.id, next.map { it.toEntity().copy(generation = UUID.randomUUID().toString()) })
            reloadLocked()
            loaded = true
        }
    }

    private fun validateSnapshot(items: List<ArtistSubscription>) {
        require(items.all { it.site == site && isEligibleArtistTag(it.artistTag) })
    }

    private fun ArtistSubscription.toEntity() = ArtistSubscriptionEntity(site.id, artistTag, createdAt, lastSeenPostId,
        generation, readPostIds.sorted().joinToString(","))

    private fun decodeReadIds(value: String): Set<Long> =
        if (value.isEmpty()) emptySet() else value.split(',').map { it.toLong() }.toSet()

    private suspend fun mutate(rawTag: String, action: suspend (String) -> Boolean): Boolean {
        val validation = validateArtistTag(rawTag)
        if (validation !is ArtistTagValidation.Valid) return false
        val tag = validation.tag
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                reloadLocked()
                action(tag)
            }
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (!loaded) reloadLocked()
    }

    private suspend fun reloadLocked(forRestore: Boolean = false): List<ArtistSubscription> {
        val rows = store.loadAll(site.id)
        val items = rows.mapNotNull { entity ->
            if (entity.site != site.id) return@mapNotNull null
            val validation = validateArtistTag(entity.artistTag)
            if (validation is ArtistTagValidation.Valid) {
                ArtistSubscription(site, validation.tag, entity.createdAt, entity.lastSeenPostId, decodeReadIds(entity.readPostIds))
                    .apply { generation = entity.generation }
            } else {
                null
            }
        }.distinctBy { it.artistTag }.sortedWith(artistSubscriptionOrder)
        if (forRestore) check(items.size == rows.size)
        publish(items)
        loaded = true
        return items
    }

    private fun publish(items: List<ArtistSubscription>) {
        currentSubscriptions = items
        _subscriptions.value = items
        _subscribedArtistTags.value = items.mapTo(HashSet()) { it.artistTag }
    }

    private companion object {
        val locks = Site.entries.associateWith { Mutex() }
    }
}
