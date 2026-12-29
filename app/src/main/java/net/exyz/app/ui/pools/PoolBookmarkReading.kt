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
import net.exyz.app.model.PoolReadingDecision
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.evaluatePoolReading
import net.exyz.app.state.resolveReadingStart
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.post.ArtworkConnectionsCache
import java.io.IOException

internal fun downloadedPoolRecords(records: Collection<DownloadRecord>, site: Site, poolId: Long): List<DownloadRecord> =
    records.downloadedPoolRecords(site.id, poolId)

internal fun DownloadRecord.hasDownloadedPoolPage(): Boolean =
    state == DownloadState.DONE && !localUri.isNullOrBlank()

internal fun DownloadRecord.isReadablePoolPage(safe: Boolean, rules: Blacklist): Boolean =
    hasDownloadedPoolPage() && passesContentFilter(safe, rules)

internal fun DownloadRecord.toPoolLocalEvidence(fileReadable: Boolean): PoolLocalEvidence =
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
): PoolReadingDecision? {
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
    return if (ordered.hasFullDownload(snapshot.declaredCount?.toInt(), decision.readable.size)) decision
    else decision.copy(canCompleteSelected = false)
}

internal fun List<DownloadRecord>.hasFullDownload(total: Int?, readable: Int): Boolean =
    total != null && total > 0 && total == readable && size == total &&
        withIndex().all { (index, record) -> record.poolPosition == index }

internal suspend fun resolvePoolBookmarkStart(
    pool: PoolSummary?,
    downloads: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean = false,
    revokedIds: Set<Long> = emptySet(),
    snapshot: PoolOrderSnapshot? = pool?.let {
        PoolOrderSnapshot.from(it, progress?.site ?: downloads.firstOrNull()?.siteValue ?: Site.E621, 0L)
    },
    displayUri: (DownloadRecord) -> String? = DownloadRecord::localUri,
    confirmSinglePost: (suspend (Long) -> PoolOnlineEvidence)? = null,
    onDecision: (PoolReadingDecision) -> Unit = {},
    loadPosts: suspend (List<Long>) -> List<Post>,
): AppRoute.PoolReader? {
    suspend fun offlineStart() = withContext(Dispatchers.IO) {
        val poolId = downloads.firstOrNull()?.poolId ?: return@withContext null
        val start = resolveDownloadedPoolPost(downloads, progress, safe, rules, blockAuthors, revokedIds) {
            displayUri(it) != null
        } ?: return@withContext null
        AppRoute.PoolReader(poolId, start, offlineOnly = true)
    }
    if (snapshot == null || !snapshot.orderKnown) return offlineStart()
    val policy = PoolReadingPolicy(safe, rules, blockAuthors, revokedIds = revokedIds)
    val evidence = HashMap<Long, PoolPageEvidence>()
    var offline = false
    val explicitTargetId = progress?.takeUnless { it.completed }?.lastPostId
    val decision = snapshot.resolveReadingStart(
        explicitTargetId = explicitTargetId,
        decide = { evaluatePoolReading(snapshot, evidence, policy, progress) },
        fetch = { range ->
            val batch = snapshot.orderedIds.subList(range.first, range.last + 1)
            val batchSet = batch.toHashSet()
            try {
                for (post in loadPosts(batch)) {
                    if (post.site == snapshot.site && post.id in batchSet) {
                        evidence.putIfAbsent(post.id, PoolPageEvidence(online = PoolOnlineEvidence.Available(post)))
                    }
                }
                for (id in batch) evidence.putIfAbsent(id, PoolPageEvidence(online = PoolOnlineEvidence.Omitted))
            } catch (error: IOException) {
                if (error.isPermanentBridgeError()) return null
                val failure = error.toPoolOnlineErrorEvidence(singlePost = false)
                offline = evidence.isEmpty() && batch.size == snapshot.orderedIds.size
                withContext(Dispatchers.IO) {
                    for (id in batch) {
                        val local = downloads.firstOrNull { it.postId == id && it.site == snapshot.site.id }
                        evidence[id] = PoolPageEvidence(failure, local?.toPoolLocalEvidence(displayUri(local) != null) ?: PoolLocalEvidence.None)
                    }
                }
            }
        },
        confirmSingle = { postId -> confirmSinglePost?.invoke(postId) },
        onConfirmed = { postId, confirmed ->
            if (confirmed !is PoolOnlineEvidence.Available || (confirmed.post.id == postId && confirmed.post.site == snapshot.site)) {
                evidence[postId] = PoolPageEvidence(online = confirmed, confirmedIndividual = true)
            }
        },
    )
    onDecision(decision)
    val selected = decision.selected
    if (selected != null) return AppRoute.PoolReader(snapshot.poolId, selected.postId)
    return if (offline) offlineStart() else null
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
    } catch (error: IOException) {
        if (error.isPermanentBridgeError()) return null
        siteSession.poolCache.get(bookmark.poolId)
    }
    if (requestSession != siteSession.epoch.get()) return null
    if (pool != null && pool.orderKnown) {
        session.libraries.poolBookmarks.refresh(pool, null, null, updateCover = false)
    }
    val snapshot = pool?.let { siteSession.poolCoordinator.freezeOrderSnapshot(it, forceRefresh = it.orderKnown) }
    val downloaded = downloadedPoolRecords(downloads.records.value.values, bookmark.site, bookmark.poolId)
    val progress = session.libraries.readingProgress.load(bookmark.poolId)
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
        snapshot = snapshot,
        displayUri = downloads::displayUri,
        confirmSinglePost = { postId ->
            siteSession.poolCoordinator.confirmSinglePost(
                postId = postId,
                requestSession = requestSession,
                poolId = bookmark.poolId,
                expectedOrderVersion = snapshot?.orderVersion,
            )
        },
    ) { ids ->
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
