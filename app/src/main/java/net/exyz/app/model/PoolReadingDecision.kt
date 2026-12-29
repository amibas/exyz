package net.exyz.app.model

/**
 * Frozen, deduplicated Pool order snapshot with O(1) index maps (D2).
 *
 * A reading session holds one snapshot so remote edits never shift page indices mid-read;
 * re-entry refreshes the snapshot with a new [orderVersion] and re-anchors by Site + Post ID.
 */
internal class PoolOrderSnapshot(
    val site: Site,
    val poolId: Long,
    val orderVersion: Long,
    val rawIds: List<Long>,
    val orderKnown: Boolean = true,
    val declaredCount: Long? = null,
) {
    private val orderedEntries: List<PoolPageRef> = buildList {
        val seen = HashSet<Long>(rawIds.size)
        for ((index, id) in rawIds.withIndex()) {
            if (seen.add(id)) add(PoolPageRef(id, index))
        }
    }

    val orderedIds: List<Long> = orderedEntries.map(PoolPageRef::postId)

    private val slotById: Map<Long, Int> = buildMap(orderedEntries.size) {
        for (entry in orderedEntries) put(entry.postId, entry.slot)
    }

    private val denseIndexById: Map<Long, Int> = buildMap(orderedEntries.size) {
        for ((denseIndex, entry) in orderedEntries.withIndex()) put(entry.postId, denseIndex)
    }

    val entries: List<PoolPageRef> get() = orderedEntries

    fun slotOf(postId: Long): Int? = slotById[postId]

    fun denseIndexOf(postId: Long): Int? = denseIndexById[postId]

    companion object {
        fun from(pool: PoolSummary, site: Site, orderVersion: Long): PoolOrderSnapshot = PoolOrderSnapshot(
            site = site,
            poolId = pool.id,
            orderVersion = orderVersion,
            rawIds = pool.postIds,
            orderKnown = pool.orderKnown,
            declaredCount = pool.postCount.takeIf { it > 0L },
        )
    }
}

internal enum class PoolPageStatus { READABLE, CONFIRMED_UNREADABLE, UNKNOWN }

internal enum class PoolPageReason {
    NONE,
    ONLINE_MEDIA,
    LOCAL_FALLBACK,
    LOCAL_OFFLINE,
    SUMMARY_ONLY,
    NOT_LOADED,
    OMITTED_IN_BATCH,
    TRANSIENT_FAILURE,
    FILTERED_SAFE_MODE,
    FILTERED_BLACKLIST,
    FILTERED_AUTHOR,
    ACCESS_DENIED,
    REVOKED,
    CONFIRMED_ABSENT,
    DELETED,
    MEDIA_MISSING,
    LOCAL_MISSING_FILE,
    LOCAL_INCOMPLETE_METADATA,
    LOCAL_NOT_DONE,
}

internal enum class PoolPageSource { NONE, ONLINE, LOCAL_FALLBACK, LOCAL_OFFLINE }

internal enum class PoolReadOutcome {
    EMPTY_POOL,
    LOADING,
    READY,
    PARTIAL,
    FILTERED_ALL,
    OFFLINE_UNAVAILABLE,
    FAILED,
}

internal data class PoolPageRef(val postId: Long, val slot: Int)

internal data class PoolPageDecision(
    val page: PoolPageRef,
    val status: PoolPageStatus,
    val reason: PoolPageReason,
    val source: PoolPageSource = PoolPageSource.NONE,
    val confirmedIndividual: Boolean = false,
)

internal sealed interface PoolOnlineEvidence {
    data object NotLoaded : PoolOnlineEvidence
    data class Available(val post: Post) : PoolOnlineEvidence {
        val hasMedia = post.original.isNotBlank() || post.sample.isNotBlank() || post.preview.isNotBlank() ||
            post.video.isNotBlank() || post.videoSources.any { it.url.isNotBlank() }
    }

    /** Successful batch omitted this ID; wire format gives no per-Post cause. */
    data object Omitted : PoolOnlineEvidence

    /** A retryable page failure can be inconclusive even when local fallback is prohibited. */
    data class TransientError(val code: String = "network", val allowsFallback: Boolean = true) : PoolOnlineEvidence

    /** Explicit Site refusal (401/403). Blocks local fallback. */
    data class AccessDenied(val code: String = "denied") : PoolOnlineEvidence

    /** Confirmed individual absence (404). Blocks local fallback. */
    data object ConfirmedAbsent : PoolOnlineEvidence

    /** Confirmed deletion/removal. Blocks local fallback. */
    data object Deleted : PoolOnlineEvidence
}

internal sealed interface PoolLocalEvidence {
    data object None : PoolLocalEvidence
    data class Complete(
        val rating: String?,
        val tags: Set<String>,
        val artists: List<String> = emptyList(),
        val uploaderId: Long = 0L,
        val uploaderName: String = "",
        val fileReadable: Boolean = true,
        val post: Post? = null,
        val downloadMetadata: Boolean = false,
    ) : PoolLocalEvidence

    data object NotDone : PoolLocalEvidence
    data object IncompleteMetadata : PoolLocalEvidence
}

internal data class PoolPageEvidence(
    val online: PoolOnlineEvidence = PoolOnlineEvidence.NotLoaded,
    val local: PoolLocalEvidence = PoolLocalEvidence.None,
    val confirmedIndividual: Boolean = false,
)

internal data class PoolReadingPolicy(
    val safe: Boolean,
    val rules: Blacklist,
    val blockAuthors: Boolean = false,
    val offlineOnly: Boolean = false,
    val siteAccessDenied: Boolean = false,
    val revokedIds: Set<Long> = emptySet(),
    val deniedIds: Set<Long> = emptySet(),
) {
    fun permits(post: Post): Boolean = !siteAccessDenied && post.id !in revokedIds && post.id !in deniedIds &&
        post.passesContentFilter(safe, rules, blockAuthors)

    fun coverFilterKey(): String = poolCoverFilterKey(safe, rules, blockAuthors)
}

internal data class PoolReadingDecision(
    val orderVersion: Long,
    val orderedIds: List<Long>,
    val decisions: List<PoolPageDecision>,
    val readable: List<PoolPageRef>,
    val selected: PoolPageRef?,
    val unresolvedTarget: PoolPageRef?,
    val alternative: PoolPageRef?,
    val outcome: PoolReadOutcome,
    val canCompleteSelected: Boolean,
    val targetBatch: IntRange?,
) {
    /** Navigation target when a caller chooses to open either the confirmed or unresolved saved page. */
    val preferredTarget: PoolPageRef? get() = selected ?: unresolvedTarget

    fun decisionFor(postId: Long): PoolPageDecision? = decisions.firstOrNull { it.page.postId == postId }
}

internal const val DEFAULT_POOL_BATCH_SIZE = 12

internal fun poolBatchRangeFor(slot: Int, total: Int, batchSize: Int = DEFAULT_POOL_BATCH_SIZE): IntRange? {
    if (total <= 0 || slot !in 0 until total || batchSize <= 0) return null
    val start = (slot / batchSize) * batchSize
    return start until minOf(start + batchSize, total)
}

/**
 * Single decision owner for Readable Pool Page evaluation, ordered fallback, and resume selection.
 *
 * Separates tri-state knowledge ([PoolPageStatus]) from permission ([PoolReadingPolicy]), keeps
 * policy changes immediately effective inside the frozen [snapshot], and never treats summary-only
 * or unknown pages as empty, filtered, or complete.
 */
internal fun evaluatePoolReading(
    snapshot: PoolOrderSnapshot,
    evidenceById: Map<Long, PoolPageEvidence>,
    policy: PoolReadingPolicy,
    progress: ReadingProgress? = null,
    localPositions: Map<Long, Int> = emptyMap(),
    batchSize: Int = DEFAULT_POOL_BATCH_SIZE,
): PoolReadingDecision {
    val scopedMark = progress?.takeIf { it.site == snapshot.site && it.poolId == snapshot.poolId }
    val declared = snapshot.declaredCount?.toInt()
    val effectiveCount = maxOf(snapshot.orderedIds.size, declared ?: 0)

    fun originalPositionOf(page: PoolPageRef): Int = localPositions[page.postId] ?: page.slot

    if (!snapshot.orderKnown) {
        return PoolReadingDecision(
            orderVersion = snapshot.orderVersion,
            orderedIds = emptyList(),
            decisions = emptyList(),
            readable = emptyList(),
            selected = null,
            unresolvedTarget = null,
            alternative = null,
            outcome = if (policy.offlineOnly) PoolReadOutcome.OFFLINE_UNAVAILABLE else PoolReadOutcome.LOADING,
            canCompleteSelected = false,
            targetBatch = null,
        )
    }

    if (snapshot.orderedIds.isEmpty()) {
        val outcome = when {
            declared != null && declared > 0 && !policy.offlineOnly -> PoolReadOutcome.LOADING
            declared != null && declared > 0 && policy.offlineOnly -> PoolReadOutcome.OFFLINE_UNAVAILABLE
            else -> PoolReadOutcome.EMPTY_POOL
        }
        return PoolReadingDecision(
            orderVersion = snapshot.orderVersion,
            orderedIds = emptyList(),
            decisions = emptyList(),
            readable = emptyList(),
            selected = null,
            unresolvedTarget = null,
            alternative = null,
            outcome = outcome,
            canCompleteSelected = false,
            targetBatch = null,
        )
    }

    val pageDecisions = snapshot.entries.map { entry ->
        evaluatePage(entry, evidenceById[entry.postId], policy)
    }
    val readable = pageDecisions.filter { it.status == PoolPageStatus.READABLE }.map { it.page }
    val hasUnknown = pageDecisions.any { it.status == PoolPageStatus.UNKNOWN }
    val hasTransientError = pageDecisions.any {
        it.status == PoolPageStatus.UNKNOWN && it.reason != PoolPageReason.NOT_LOADED
    }

    val unfinished = scopedMark?.takeUnless { it.completed }
    val start = if (unfinished == null) 0 else unfinished.lastPostId?.let(snapshot::denseIndexOf)
        ?: pageDecisions.indexOfFirst { originalPositionOf(it.page) >= unfinished.lastPageIndex }
            .takeIf { it >= 0 } ?: pageDecisions.size
    val target = pageDecisions.findInOrder(start) { it.status != PoolPageStatus.CONFIRMED_UNREADABLE }
    val selected = target?.takeIf { it.status == PoolPageStatus.READABLE }?.page
    val unresolvedTarget = target?.takeIf { it.status == PoolPageStatus.UNKNOWN }?.page
    val alternative = unresolvedTarget?.let {
        pageDecisions.findInOrder(start) { it.status == PoolPageStatus.READABLE }?.page
    }
    val targetBatch = unresolvedTarget?.let {
        poolBatchRangeFor(checkNotNull(snapshot.denseIndexOf(it.postId)), pageDecisions.size, batchSize)
    }
    val canCompleteSelected = selected?.let { page ->
        val denseIdx = snapshot.denseIndexOf(page.postId) ?: return@let false
        snapshot.confirmedEnd(denseIdx, originalPositionOf(page), effectiveCount) { pageDecisions[it] }
    } ?: false

    val outcome = when {
        readable.isNotEmpty() && (hasUnknown || hasTransientError) -> PoolReadOutcome.PARTIAL
        readable.isNotEmpty() -> PoolReadOutcome.READY
        policy.offlineOnly -> PoolReadOutcome.OFFLINE_UNAVAILABLE
        hasTransientError -> PoolReadOutcome.FAILED
        hasUnknown -> PoolReadOutcome.LOADING
        else -> PoolReadOutcome.FILTERED_ALL
    }

    return PoolReadingDecision(
        orderVersion = snapshot.orderVersion,
        orderedIds = snapshot.orderedIds,
        decisions = pageDecisions,
        readable = readable,
        selected = selected,
        unresolvedTarget = unresolvedTarget,
        alternative = alternative,
        outcome = outcome,
        canCompleteSelected = canCompleteSelected,
        targetBatch = targetBatch,
    )
}

internal fun evaluatePage(
    page: PoolPageRef,
    evidence: PoolPageEvidence?,
    policy: PoolReadingPolicy,
): PoolPageDecision {
    if (policy.siteAccessDenied) {
        return PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.ACCESS_DENIED, confirmedIndividual = evidence?.confirmedIndividual == true)
    }
    if (page.postId in policy.revokedIds) {
        return PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.REVOKED, confirmedIndividual = evidence?.confirmedIndividual == true)
    }
    val resolved = evidence ?: PoolPageEvidence()
    // A refused batch or an earlier omission withholds copies, but cannot prove this page absent.
    if (page.postId in policy.deniedIds && (policy.offlineOnly ||
            resolved.online != PoolOnlineEvidence.NotLoaded && resolved.online != PoolOnlineEvidence.Omitted)) {
        return PoolPageDecision(page, PoolPageStatus.UNKNOWN, PoolPageReason.ACCESS_DENIED)
    }
    if (policy.offlineOnly) {
        return evaluateLocal(page, resolved.local, policy, PoolPageSource.LOCAL_OFFLINE)
    }
    return when (val online = resolved.online) {
        is PoolOnlineEvidence.Available -> {
            val filterReason = postFilterReason(policy.safe, policy.rules, policy.blockAuthors, online.post.rating) { online.post }
            when {
                filterReason != null -> PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, filterReason, confirmedIndividual = resolved.confirmedIndividual)
                !online.hasMedia -> PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.MEDIA_MISSING, confirmedIndividual = resolved.confirmedIndividual)
                else -> PoolPageDecision(page, PoolPageStatus.READABLE, PoolPageReason.ONLINE_MEDIA, PoolPageSource.ONLINE, confirmedIndividual = resolved.confirmedIndividual)
            }
        }
        PoolOnlineEvidence.ConfirmedAbsent ->
            PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.CONFIRMED_ABSENT, confirmedIndividual = resolved.confirmedIndividual)
        PoolOnlineEvidence.Deleted ->
            PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.DELETED, confirmedIndividual = resolved.confirmedIndividual)
        is PoolOnlineEvidence.AccessDenied -> PoolPageDecision(
            page, if (resolved.confirmedIndividual) PoolPageStatus.CONFIRMED_UNREADABLE else PoolPageStatus.UNKNOWN,
            PoolPageReason.ACCESS_DENIED, confirmedIndividual = resolved.confirmedIndividual,
        )
        PoolOnlineEvidence.Omitted ->
            // Successful omission never justifies deletion or falling back to a stale local copy.
            PoolPageDecision(page, PoolPageStatus.UNKNOWN, PoolPageReason.OMITTED_IN_BATCH)
        is PoolOnlineEvidence.TransientError -> {
            val local = if (online.allowsFallback) evaluateLocal(page, resolved.local, policy, PoolPageSource.LOCAL_FALLBACK) else null
            if (local?.status == PoolPageStatus.READABLE) local
            else PoolPageDecision(page, PoolPageStatus.UNKNOWN, PoolPageReason.TRANSIENT_FAILURE)
        }
        PoolOnlineEvidence.NotLoaded -> PoolPageDecision(page, PoolPageStatus.UNKNOWN, PoolPageReason.NOT_LOADED)
    }
}

internal fun Post.passesContentFilter(safe: Boolean, rules: Blacklist, blockAuthors: Boolean, uploadOwner: Long? = null): Boolean =
    postFilterReason(safe, rules, blockAuthors, rating) {
        if (uploaderId <= 0 && uploadOwner != null) copy(uploaderId = uploadOwner) else this
    } == null

internal fun String?.isSafeRating(): Boolean = this?.trim().equals("s", ignoreCase = true)

internal fun List<Post>.filterBySafety(safeOnly: Boolean): List<Post> {
    if (!safeOnly || isEmpty()) return this
    return filter { it.rating.isSafeRating() }
}

/** Check original local evidence before projecting a download's missing fields onto a Post. */
internal inline fun postFilterReason(
    safe: Boolean,
    rules: Blacklist,
    blockAuthors: Boolean,
    rating: String?,
    localTags: Collection<String>? = null,
    downloadMetadata: Boolean = false,
    post: () -> Post,
): PoolPageReason? {
    if (safe && !rating.isSafeRating()) return PoolPageReason.FILTERED_SAFE_MODE
    if (rules.isEmpty) return null
    if (localTags != null && (rating.isNullOrBlank() || localTags.none { it.isNotBlank() })) {
        return PoolPageReason.LOCAL_INCOMPLETE_METADATA
    }
    val subject = post()
    if (blockAuthors && rules.hidesAuthor(subject.uploaderId, subject.uploaderName)) return PoolPageReason.FILTERED_AUTHOR
    val hidden = if (downloadMetadata) rules.hidesDownload(subject) else rules.hides(subject)
    return if (hidden) PoolPageReason.FILTERED_BLACKLIST else null
}

private fun evaluateLocal(
    page: PoolPageRef,
    local: PoolLocalEvidence,
    policy: PoolReadingPolicy,
    source: PoolPageSource,
): PoolPageDecision = when (local) {
    PoolLocalEvidence.None -> PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.LOCAL_MISSING_FILE)
    PoolLocalEvidence.NotDone -> PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.LOCAL_NOT_DONE)
    PoolLocalEvidence.IncompleteMetadata ->
        PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.LOCAL_INCOMPLETE_METADATA)
    is PoolLocalEvidence.Complete -> {
        if (!local.fileReadable) {
            PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, PoolPageReason.LOCAL_MISSING_FILE)
        } else {
            val reason = postFilterReason(
                policy.safe, policy.rules, policy.blockAuthors, local.rating, local.tags, local.downloadMetadata,
            ) {
                local.post ?: Post(
                    id = page.postId, preview = "", sample = "", original = "", video = "", ext = "png",
                    width = 0, height = 0, score = 0, favorites = 0, rating = local.rating.orEmpty(),
                    artists = local.artists, tags = local.tags.toList(), description = "", favorited = false,
                    uploaderId = local.uploaderId, uploaderName = local.uploaderName,
                )
            }
            if (reason != null) PoolPageDecision(page, PoolPageStatus.CONFIRMED_UNREADABLE, reason)
            else PoolPageDecision(
                page = page,
                status = PoolPageStatus.READABLE,
                reason = if (source == PoolPageSource.LOCAL_OFFLINE) PoolPageReason.LOCAL_OFFLINE else PoolPageReason.LOCAL_FALLBACK,
                source = source,
            )
        }
    }
}

internal inline fun PoolOrderSnapshot.confirmedEnd(
    denseIndex: Int,
    slot: Int,
    total: Int,
    later: (Int) -> PoolPageDecision?,
): Boolean {
    if (!orderKnown || (total > rawIds.size && slot < total - 1)) return false
    for (index in denseIndex + 1 until entries.size) {
        val decision = later(index) ?: return false
        if (decision.status != PoolPageStatus.CONFIRMED_UNREADABLE) return false
        when (decision.reason) {
            PoolPageReason.LOCAL_MISSING_FILE, PoolPageReason.LOCAL_NOT_DONE,
            PoolPageReason.LOCAL_INCOMPLETE_METADATA, PoolPageReason.MEDIA_MISSING -> return false
            PoolPageReason.ACCESS_DENIED -> if (!decision.confirmedIndividual) return false
            else -> Unit
        }
    }
    return true
}

private inline fun List<PoolPageDecision>.findInOrder(
    start: Int,
    matches: (PoolPageDecision) -> Boolean,
): PoolPageDecision? {
    for (i in start until size) if (matches(this[i])) return this[i]
    for (i in start - 1 downTo 0) if (matches(this[i])) return this[i]
    return null
}
