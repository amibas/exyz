package net.exyz.app.data

import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

internal class FakeOfflineNotesStore(
    private val loadDelayMillis: Long = 0L,
) : OfflineNotesStore {
    val rows = linkedMapOf<Pair<String, Long>, OfflineNotesRecord>()
    private val activeLoads = AtomicInteger()
    @Volatile
    var maxConcurrentLoads: Int = 0

    override suspend fun load(site: String, postId: Long): OfflineNotesRecord? {
        val active = activeLoads.incrementAndGet()
        maxConcurrentLoads = maxOf(maxConcurrentLoads, active)
        return try {
            if (loadDelayMillis > 0L) delay(loadDelayMillis)
            rows[site to postId]
        } finally {
            activeLoads.decrementAndGet()
        }
    }

    override suspend fun save(record: OfflineNotesRecord) {
        rows[record.site to record.postId] = record
    }
}
