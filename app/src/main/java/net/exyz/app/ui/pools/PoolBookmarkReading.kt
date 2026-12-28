package net.exyz.app.ui.pools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.inPool
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.resolveResumeTarget
import net.exyz.app.model.resolvePositionedResumeTarget
import net.exyz.app.model.passesContentFilter
import net.exyz.app.ui.downloads.passesContentFilter
import net.exyz.app.data.toLocalPost
import net.exyz.app.SiteSessionContainer
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.post.ArtworkConnectionsCache

internal fun downloadedPoolRecords(records: Collection<DownloadRecord>, site: Site, poolId: Long): List<DownloadRecord> =
    records.mapNotNull { if (it.site == site.id) it.inPool(poolId) else null }.inPoolOrder()

internal fun List<DownloadRecord>.inPoolOrder(): List<DownloadRecord> =
    sortedWith(compareBy<DownloadRecord> { it.poolPosition ?: Int.MAX_VALUE }.thenBy { it.createdAt })

internal fun DownloadRecord.hasDownloadedPoolPage(): Boolean =
    state == DownloadState.DONE && !localUri.isNullOrBlank()

internal fun DownloadRecord.isReadablePoolPage(safe: Boolean, rules: Blacklist): Boolean =
    hasDownloadedPoolPage() && passesContentFilter(safe, rules)

internal fun resolveDownloadedPoolPost(
    records: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
): Long? {
    val ordered = records.inPoolOrder().distinctBy { it.postId }
    val visible = ordered.filter { it.isReadablePoolPage(safe, rules) }.map { it.postId }
    return resolvePositionedResumeTarget(ordered.map { it.postId }, visible, progress) { index ->
        ordered[index].poolPosition ?: index
    }
}

internal suspend fun resolvePoolBookmarkStart(
    pool: PoolSummary?,
    downloads: List<DownloadRecord>,
    progress: ReadingProgress?,
    safe: Boolean,
    rules: Blacklist,
    loadPosts: suspend (String) -> List<Post>,
): AppRoute.PoolReader? {
    if (pool != null) {
        val ordered = pool.postIds.distinct()
        val loaded = PoolMetadataLoader.load(pool.copy(postIds = ordered).toArtworkPool(), loadPosts) { post ->
            post.passesContentFilter(safe, rules)
        }
        if (loaded.loadedBatchCount > 0 || ordered.isEmpty()) {
            val start = resolveResumeTarget(ordered, loaded.posts.map { it.id }, progress) ?: return null
            return AppRoute.PoolReader(pool.id, start)
        }
    }
    val poolId = downloads.firstOrNull()?.poolId ?: return null
    val start = resolveDownloadedPoolPost(downloads, progress, safe, rules) ?: return null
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
            val posts = eligible.mapNotNull { record ->
                displayUri(record)?.let { record.toLocalPost().copy(preview = it) }
            }
            val positions = records.mapIndexed { index, record -> record.postId to (record.poolPosition ?: index) }.toMap()
            OfflinePoolPages(posts, completed.isNotEmpty() && eligible.isEmpty(), positions)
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
    val auth = siteSession.credentials.get()
    val pool = try {
        siteSession.loadPool(bookmark.poolId, requestSession)
    } catch (_: Exception) {
        siteSession.poolCache.get(bookmark.poolId)
    }
    if (requestSession != siteSession.epoch.get()) return null
    if (pool != null) session.libraries.poolBookmarks.refresh(pool, null, null, updateCover = false)
    val downloaded = downloadedPoolRecords(downloads.records.value.values, bookmark.site, bookmark.poolId)
    val progress = session.libraries.readingProgress.progress.value.firstOrNull { it.poolId == bookmark.poolId }
    val start = resolvePoolBookmarkStart(pool, downloaded, progress, safe, rules) { query ->
        cache.searches.await(query, { tags ->
            siteSession.galleryGateway.search(tags, page = 1, limit = 40, credentials = auth) {
                requestSession == siteSession.epoch.get()
            }
        }, retry = true).getOrThrow()
    }
    if (requestSession != siteSession.epoch.get()) return null
    if (start?.offlineOnly == false && pool != null) cache.pools.prime(pool.id, pool.toArtworkPool())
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
