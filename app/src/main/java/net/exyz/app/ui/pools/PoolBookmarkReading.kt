package net.exyz.app.ui.pools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.downloadedPoolRecords
import net.exyz.app.data.inPoolOrder
import net.exyz.app.data.isPermanentBridgeError
import net.exyz.app.data.passesContentFilter
import net.exyz.app.data.poolPositions
import net.exyz.app.data.toArtworkPool
import net.exyz.app.data.toLocalPost
import net.exyz.app.data.toPoolOnlineErrorEvidence
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolLocalEvidence
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageEvidence
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.evaluatePoolReading
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.post.ArtworkConnectionsCache
import java.io.IOException

internal fun downloadedPoolRecords(records: Collection<DownloadRecord>, site: Site, poolId: Long): List<DownloadRecord> =
    records.downloadedPoolRecords(site.id, poolId)

internal fun DownloadRecord.hasDownloadedPoolPage(): Boolean =
    state == DownloadState.DONE && !localUri.isNullOrBlank()

internal fun DownloadRecord.isReadablePoolPage(safe: Boolean, rules: Blacklist): Boolean =
    hasDownloadedPoolPage() && passesContentFilter(safe, rules)

internal fun DownloadRecord.toPoolLocalEvidence(fileReadable: Boolean = hasDownloadedPoolPage()): PoolLocalEvidence =
    if (state != DownloadState.DONE) PoolLocalEvidence.NotDone
    else PoolLocalEvidence.Complete(
        rating = rating,
        tags = tags.toSet(),
        artists = artists,
        fileReadable = fileReadable && !localUri.isNullOrBlank(),
        post = toLocalPost(),
        downloadMetadata = true,
    )

internal fun resolveDownloadedPoolPost(
    records: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean = false,
    revokedIds: Set<Long> = emptySet(),
    siteAccessDenied: Boolean = false,
    deniedIds: Set<Long> = emptySet(),
    fileReadable: (DownloadRecord) -> Boolean = DownloadRecord::hasDownloadedPoolPage,
): Long? {
    val policy = PoolReadingPolicy(
        safe = safe,
        rules = rules,
        blockAuthors = blockAuthors,
        offlineOnly = true,
        siteAccessDenied = siteAccessDenied,
        revokedIds = revokedIds,
        deniedIds = deniedIds,
    )
    return evaluateDownloadedPool(records, progress, policy, fileReadable)?.selected?.postId
}

internal fun evaluateDownloadedPool(
    records: List<DownloadRecord>,
    progress: ReadingProgress?,
    policy: PoolReadingPolicy,
    fileReadable: (DownloadRecord) -> Boolean,
): net.exyz.app.model.PoolReadingDecision? {
    val ordered = records.inPoolOrder().distinctBy { it.postId }
    if (ordered.isEmpty()) return null
    val first = ordered.first()
    val site = first.siteValue
    val poolId = first.poolId ?: 0L
    val snapshot = PoolOrderSnapshot(
        site = site,
        poolId = poolId,
        orderVersion = 0L,
        rawIds = ordered.map(DownloadRecord::postId),
        orderKnown = true,
        declaredCount = ordered.maxOfOrNull { it.poolPostCount ?: 0 }?.takeIf { it > 0 }?.toLong(),
    )
    val positions = HashMap<Long, Int>(ordered.size)
    val evidence = HashMap<Long, PoolPageEvidence>(ordered.size)
    for ((index, record) in ordered.withIndex()) {
        positions[record.postId] = record.poolPosition ?: index
        evidence[record.postId] = PoolPageEvidence(
            local = record.toPoolLocalEvidence(fileReadable = fileReadable(record)),
        )
    }
    val decision = evaluatePoolReading(snapshot, evidence, policy.copy(offlineOnly = true), progress, positions)
    if (!decision.canCompleteSelected) return decision
    val full = snapshot.declaredCount == decision.readable.size.toLong() &&
        ordered.withIndex().all { (index, record) -> record.poolPosition == index }
    return if (full) decision else decision.copy(canCompleteSelected = false)
}

internal suspend fun resolvePoolBookmarkStart(
    pool: PoolSummary?,
    downloads: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean = false,
    revokedIds: Set<Long> = emptySet(),
    loadPosts: suspend (String) -> List<Post>,
): AppRoute.PoolReader? {
    if (pool != null) {
        val site = progress?.site ?: downloads.firstOrNull()?.siteValue ?: Site.E621
        val snapshot = PoolOrderSnapshot.from(pool, site, orderVersion = 0L)
        if (!snapshot.orderKnown) {
            return resolveOfflineBookmarkStart(downloads, progress, safe, rules, blockAuthors, revokedIds)
        }
        val ordered = snapshot.orderedIds
        val evidence = HashMap<Long, PoolPageEvidence>(ordered.size)
        val localById = downloads.inPoolOrder().distinctBy { it.postId }.associateBy { it.postId }
        var loadedBatchCount = 0

        for (batch in ordered.chunked(PoolMetadataLoader.BATCH_SIZE)) {
            val requested = batch.toHashSet()
            val query = batch.joinToString(",", prefix = "id:")
            var batchLoaded = false
            var lastError: Throwable? = null
            for (attempt in 0 until 2) {
                try {
                    val found = LinkedHashMap<Long, Post>()
                    for (item in loadPosts(query)) {
                        if (item.id in requested && item.site == site) {
                            found.putIfAbsent(item.id, item)
                        }
                    }
                    for (id in batch) {
                        val post = found[id]
                        evidence[id] = PoolPageEvidence(
                            online = if (post != null) PoolOnlineEvidence.Available(post) else PoolOnlineEvidence.Omitted,
                            local = localById[id]?.toPoolLocalEvidence() ?: PoolLocalEvidence.None,
                        )
                    }
                    loadedBatchCount++
                    batchLoaded = true
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    lastError = error
                    if (error !is IOException || error.isPermanentBridgeError()) break
                }
            }
            if (!batchLoaded) {
                val onlineError = lastError?.toPoolOnlineErrorEvidence(singlePost = requested.size == 1)
                    ?: PoolOnlineEvidence.TransientError()
                for (id in batch) {
                    evidence[id] = PoolPageEvidence(
                        online = onlineError,
                        local = localById[id]?.toPoolLocalEvidence() ?: PoolLocalEvidence.None,
                    )
                }
            }
        }

        if (loadedBatchCount > 0 || ordered.isEmpty()) {
            val policy = PoolReadingPolicy(
                safe = safe,
                rules = rules,
                blockAuthors = blockAuthors,
                offlineOnly = false,
                revokedIds = revokedIds,
            )
            val start = evaluatePoolReading(snapshot, evidence, policy, progress).selected?.postId ?: return null
            return AppRoute.PoolReader(pool.id, start)
        }
    }
    return resolveOfflineBookmarkStart(downloads, progress, safe, rules, blockAuthors, revokedIds)
}

private fun resolveOfflineBookmarkStart(
    downloads: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean,
    revokedIds: Set<Long>,
): AppRoute.PoolReader? {
    val poolId = downloads.firstOrNull()?.poolId ?: return null
    val start = resolveDownloadedPoolPost(downloads, progress, safe, rules, blockAuthors, revokedIds) ?: return null
    return AppRoute.PoolReader(poolId, start, offlineOnly = true)
}

@Composable
internal fun rememberBookmarkedPoolDetail(
    bookmark: PoolSummary?,
    site: Site,
    username: String?,
    load: suspend (Long) -> PoolSummary?,
): Pair<PoolSummary?, Boolean> {
    var online by remember(bookmark, site, username) { mutableStateOf<PoolSummary?>(null) }
    var loading by remember(bookmark, site, username) { mutableStateOf(bookmark != null) }
    LaunchedEffect(bookmark, site, username) {
        if (bookmark != null) {
            try {
                online = load(bookmark.id)
            } finally {
                loading = false
            }
        }
    }
    return online to loading
}

internal data class OfflinePoolPages(
    val posts: List<Post>?,
    val allFiltered: Boolean = false,
    val positions: Map<Long, Int> = emptyMap(),
    val displayUris: Map<Long, String> = emptyMap(),
    val loading: Boolean = false,
)

@Composable
internal fun rememberOfflinePoolPages(
    records: List<DownloadRecord>?,
    safe: Boolean,
    rules: Blacklist,
    displayUri: (DownloadRecord) -> String?,
): OfflinePoolPages {
    var result by remember(records, safe, rules) {
        mutableStateOf(OfflinePoolPages(records?.let { emptyList() }, loading = !records.isNullOrEmpty()))
    }
    LaunchedEffect(records, safe, rules) {
        if (records == null) return@LaunchedEffect
        result = withContext(Dispatchers.IO) {
            val completed = records.filter { it.hasDownloadedPoolPage() }
            val eligible = completed.filter { it.isReadablePoolPage(safe, rules) }
            val uris = eligible.mapNotNull { record -> displayUri(record)?.let { record.postId to it } }.toMap()
            val posts = eligible.filter { it.postId in uris }.map { it.toLocalPost() }
            val positions = records.poolPositions()
            OfflinePoolPages(posts, completed.isNotEmpty() && eligible.isEmpty(), positions, uris)
        }
    }
    return result
}

internal suspend fun resolveQuickRead(
    bookmark: PoolBookmark,
    session: SiteSessionContainer,
    downloads: DownloadCoordinator,
    cache: ArtworkConnectionsCache,
    safe: Boolean,
    rules: Blacklist,
): AppRoute.PoolReader? {
    val siteSession = session.session
    val requestSession = siteSession.epoch.get()
    val pool = try {
        siteSession.poolCoordinator.loadPoolSummary(bookmark.poolId, requestSession, forceRefresh = true)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        siteSession.poolCache.get(bookmark.poolId)
    }
    if (requestSession != siteSession.epoch.get()) return null
    if (pool != null && pool.orderKnown) {
        session.libraries.poolBookmarks.refresh(pool, null, null, updateCover = false)
    }
    val snapshot = pool?.let { siteSession.poolCoordinator.freezeOrderSnapshot(it, forceRefresh = it.orderKnown) }
    val downloaded = downloadedPoolRecords(downloads.records.value.values, bookmark.site, bookmark.poolId)
    val progress = session.libraries.readingProgress.progress.value.firstOrNull {
        it.site == bookmark.site && it.poolId == bookmark.poolId
    }
    val blockAuthors = siteSession.preferences.state.value.value.blockAuthors
    val revokedIds = siteSession.postCache.revokedIds.value
    val start = resolvePoolBookmarkStart(
        pool = pool,
        downloads = downloaded,
        progress = progress,
        safe = safe,
        rules = rules,
        blockAuthors = blockAuthors,
        revokedIds = revokedIds,
    ) { query ->
        val ids = query.removePrefix("id:").split(",").filter { it.isNotBlank() }.map(String::toLong)
        val batch = siteSession.poolCoordinator.loadPosts(
            ids = ids,
            poolId = bookmark.poolId,
            expectedOrderVersion = snapshot?.orderVersion,
            requestSession = requestSession,
        )
        batch.error?.let { throw it }
        ids.mapNotNull(batch.postsById::get)
    }
    if (requestSession != siteSession.epoch.get()) return null
    if (start?.offlineOnly == false && pool != null && pool.orderKnown) {
        cache.pools.prime(pool.id, pool.toArtworkPool())
    }
    return start
}

@Composable
internal fun PoolQuickReadEffect(
    request: PoolBookmark?,
    enabled: Boolean,
    safe: Boolean,
    rules: Blacklist,
    resolve: suspend (PoolBookmark) -> AppRoute.PoolReader?,
    onResolved: (PoolBookmark, AppRoute.PoolReader?) -> Unit,
    onFinished: (PoolBookmark) -> Unit,
) {
    val resolved by rememberUpdatedState(onResolved)
    val finished by rememberUpdatedState(onFinished)
    LaunchedEffect(request, enabled, safe, rules) {
        if (request == null || !enabled) return@LaunchedEffect
        try {
            resolved(request, resolve(request))
        } finally {
            finished(request)
        }
    }
}
