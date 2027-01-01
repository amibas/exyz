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

/** Replace approval belongs to the original membership even after an identical resubscription. */
internal fun List<ArtistSubscription>.sameRestoreBasis(other: List<ArtistSubscription>): Boolean =
    this == other && indices.all { this[it].generation == other[it].generation }

internal class SubscriptionReadChange(
    private val generations: Map<String, String>,
    private val idsByArtist: Map<String, Set<Long>>,
    private val seeds: Map<String, Long>,
) {
    fun applyTo(row: ArtistSubscriptionEntity): ArtistSubscriptionEntity {
        val tag = row.artistTag
        if (generations[tag] != row.generation) return row
        val baseline = row.lastSeenPostId ?: seeds[tag]?.takeIf { it > 0L }
        val requested = idsByArtist[tag].orEmpty()
        if (requested.isEmpty() && baseline == row.lastSeenPostId) return row
        val existing = decodeReadIds(row.readPostIds)
        val minimum = baseline ?: 0L
        if (baseline == row.lastSeenPostId && requested.none { it > minimum && it !in existing }) return row
        val reads = (existing + requested).filter { it > minimum }.sorted()
        return row.copy(lastSeenPostId = baseline, readPostIds = reads.joinToString(","))
    }
}

private fun decodeReadIds(value: String): Set<Long> =
    if (value.isEmpty()) emptySet() else value.splitToSequence(',').map { it.toLong() }.toSet()

internal interface ArtistSubscriptionStore {
    suspend fun loadAll(site: String): List<ArtistSubscriptionEntity>
    suspend fun insert(item: ArtistSubscriptionEntity)
    suspend fun updateCoverage(site: String, change: SubscriptionReadChange): List<ArtistSubscriptionEntity>
    suspend fun delete(site: String, artistTag: String)
    suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>)
}

internal class RoomArtistSubscriptionStore(
    private val dao: ArtistSubscriptionDao,
) : ArtistSubscriptionStore {
    override suspend fun loadAll(site: String): List<ArtistSubscriptionEntity> = dao.loadAll(site)

    override suspend fun insert(item: ArtistSubscriptionEntity) = dao.insert(item)

    override suspend fun updateCoverage(site: String, change: SubscriptionReadChange) = dao.updateCoverageBatch(site, change)

    override suspend fun delete(site: String, artistTag: String) = dao.delete(site, artistTag)

    override suspend fun replaceAll(site: String, items: List<ArtistSubscriptionEntity>) = dao.replaceAll(site, items)
}

internal class ArtistSubscriptionRepository(
    private val store: ArtistSubscriptionStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = locks.getValue(site)
    // UI equality intentionally ignores a new membership with identical Backup content.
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
        insertLocked(tag)
        true
    }

    /** Returns true when [rawTag] is valid and unsubscribed, including when already absent. */
    suspend fun unsubscribe(rawTag: String): Boolean = mutate(rawTag) { tag ->
        store.delete(site.id, tag)
        if (tag in _subscribedArtistTags.value) {
            publish(currentSubscriptions.filterNot { it.artistTag == tag })
        }
        true
    }

    /** Returns whether [rawTag] is subscribed after toggling; rejected tags return false. */
    suspend fun toggle(rawTag: String): Boolean = mutate(rawTag) { tag ->
        if (tag in _subscribedArtistTags.value) {
            store.delete(site.id, tag)
            publish(currentSubscriptions.filterNot { it.artistTag == tag })
            false
        } else {
            insertLocked(tag)
            true
        }
    }

    private suspend fun insertLocked(tag: String) {
        store.insert(ArtistSubscriptionEntity(site.id, tag, now(), generation = UUID.randomUUID().toString()))
        reloadLocked()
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
                val generations = expected.asSequence().filter { it.site == site }.associate { it.artistTag to it.generation }
                val change = SubscriptionReadChange(generations, idsByArtist, seeds)
                publishRows(store.updateCoverage(site.id, change))
            }
        }
    }

    suspend fun readSnapshot(forRestore: Boolean = false): List<ArtistSubscription> = withContext(Dispatchers.IO) {
        mutex.withLock { reloadLocked(forRestore) }
    }

    suspend fun replaceSnapshot(
        items: List<ArtistSubscription>,
        expected: List<ArtistSubscription>? = null,
        mode: RestoreMode = RestoreMode.REPLACE,
    ) = withContext(Dispatchers.IO) {
        validateSnapshot(items)
        mutex.withLock {
            if (expected != null) {
                val current = reloadLocked(forRestore = true)
                if (!current.sameRestoreBasis(expected)) throw RestoreConflict()
            }
            val next = mergeArtistSubscriptionSnapshots(items.asSequence())
            val retained = if (mode == RestoreMode.MERGE) {
                checkNotNull(expected).associate { it.artistTag to it.generation }
            } else emptyMap()
            store.replaceAll(site.id, next.map { it.toEntity(retained[it.artistTag] ?: UUID.randomUUID().toString()) })
            reloadLocked()
            Unit
        }
    }

    private fun validateSnapshot(items: List<ArtistSubscription>) {
        require(items.all { it.site == site && isEligibleArtistTag(it.artistTag) })
    }

    private fun ArtistSubscription.toEntity(generation: String) = ArtistSubscriptionEntity(site.id, artistTag, createdAt, lastSeenPostId,
        generation, readPostIds.sorted().joinToString(","))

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

    private suspend fun reloadLocked(forRestore: Boolean = false): List<ArtistSubscription> =
        publishRows(store.loadAll(site.id), forRestore)

    private fun publishRows(rows: List<ArtistSubscriptionEntity>, forRestore: Boolean = false): List<ArtistSubscription> {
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
