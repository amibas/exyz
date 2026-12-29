package net.exyz.app.reading

/**
 * Pure Kotlin reference model (differential oracle) for #149/#155 Pool reading rules.
 *
 * Intentionally independent of production helpers, Android, Room, coroutines, and scheduling.
 * Separates knowledge state (loaded / omitted / failed / unknown) from permission state
 * (safe mode / blacklist / Site access denial / deletion) and preserves original Pool slot indices.
 */
internal class PoolReadingOracle(
    val rawIds: List<Long>,
    val facts: Map<Long, Fact> = emptyMap(),
    val siteId: String = "e621",
    val orderKnown: Boolean = true,
    val declaredCount: Int? = null,
    val localPositions: Map<Long, Int> = emptyMap(),
    val policy: Policy = Policy(),
    val evidenceById: Map<Long, PageEvidence> = emptyMap(),
) {
    /** Compact per-Post scenario input used by hand-worked examples and fuzz tests. */
    enum class Fact {
        ONLINE,
        LOCAL,
        FILTERED,
        FILTERED_SAFE,
        FILTERED_BLACKLIST,
        DENIED,
        AUTH_REQUIRED,
        ABSENT,
        DELETED,
        OMITTED,
        TRANSIENT_ERROR,
        UNKNOWN,
        LOCAL_MISSING,
        LOCAL_INCOMPLETE_META,
        LOCAL_NOT_DONE,
    }

    /** Orthogonal online + local evidence matching the Site transport and download adapter seams. */
    data class PageEvidence(
        val online: OnlineState = OnlineState.NOT_LOADED,
        val local: LocalState = LocalState.NONE,
        val confirmedIndividual: Boolean = false,
    )

    sealed interface OnlineState {
        data object NOT_LOADED : OnlineState
        data class AVAILABLE(
            val rating: String,
            val tags: Set<String> = emptySet(),
            val hasMedia: Boolean = true,
        ) : OnlineState

        /** Successful search batch omitted this ID; wire format gives no per-Post cause. */
        data object OMITTED : OnlineState

        /** Temporary failure (timeout, network, HTTP 429 or server failure). */
        data class TRANSIENT_ERROR(val code: String = "network") : OnlineState

        /** Explicit Site refusal (HTTP 403 denied / HTTP 401 auth). Blocks local fallback. */
        data class ACCESS_DENIED(val code: String = "denied") : OnlineState

        /** Confirmed individual lookup HTTP 404. Blocks local fallback. */
        data object CONFIRMED_ABSENT : OnlineState

        /** Confirmed deletion/removal. Blocks local fallback. */
        data object DELETED : OnlineState
    }

    sealed interface LocalState {
        data object NONE : LocalState
        data class COMPLETE(
            val rating: String?,
            val tags: Set<String>,
            val fileReadable: Boolean = true,
        ) : LocalState

        data object NOT_DONE : LocalState
        data object INCOMPLETE_META : LocalState
    }

    data class Policy(
        val safeMode: Boolean = false,
        val blacklistTags: Set<String> = emptySet(),
        val offlineOnly: Boolean = false,
        val siteAccessDenied: Boolean = false,
    )

    enum class Status { READABLE, CONFIRMED_UNREADABLE, UNKNOWN }

    enum class Reason {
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
        ACCESS_DENIED,
        CONFIRMED_ABSENT,
        DELETED,
        MEDIA_MISSING,
        LOCAL_MISSING_FILE,
        LOCAL_INCOMPLETE_METADATA,
        LOCAL_NOT_DONE,
    }

    enum class Outcome {
        EMPTY_POOL,
        LOADING,
        READY,
        PARTIAL,
        FILTERED_ALL,
        OFFLINE_UNAVAILABLE,
        FAILED,
    }

    sealed interface Action {
        data class OpenTarget(val page: Page) : Action
        data class RetryTarget(val page: Page, val individualConfirm: Boolean) : Action
        data class OpenAlternative(val page: Page) : Action
        data object LoadMore : Action
        data object SearchNextReadable : Action
    }

    data class Page(val postId: Long, val slot: Int)

    data class PageDecision(
        val page: Page,
        val status: Status,
        val reason: Reason,
        val source: Source = Source.NONE,
    ) {
        enum class Source { NONE, ONLINE, LOCAL_FALLBACK, LOCAL_OFFLINE }
    }

    data class Mark(
        val postId: Long?,
        val slot: Int,
        val completed: Boolean = false,
        val siteId: String = "e621",
    )

    data class Decision(
        val orderedIds: List<Long>,
        val decisions: List<PageDecision>,
        val readable: List<Page>,
        val selected: Page?,
        val unresolvedTarget: Page?,
        val alternative: Page?,
        val outcome: Outcome,
        val actions: Set<Action>,
        val canLoadMore: Boolean,
        val canCompleteSelected: Boolean,
        val targetBatch: IntRange?,
    )

    private val orderedEntries: List<Page> = buildList {
        val seen = HashSet<Long>()
        for ((index, id) in rawIds.withIndex()) {
            if (seen.add(id)) add(Page(id, index))
        }
    }

    val orderedIds: List<Long> = orderedEntries.map { it.postId }

    fun slotOf(postId: Long): Int? = orderedEntries.firstOrNull { it.postId == postId }?.slot

    fun originalPositionOf(postId: Long, slot: Int): Int = localPositions[postId] ?: slot

    fun read(mark: Mark? = null, batchSize: Int = DEFAULT_BATCH_SIZE): Decision {
        // Ignore progress marks scoped to a different Site.
        val scopedMark = mark?.takeIf { it.siteId == siteId }
        val pageDecisions = orderedEntries.map { entry -> evaluate(entry.postId, entry.slot) }
        val readable = pageDecisions.filter { it.status == Status.READABLE }.map { it.page }
        val hasUnknown = pageDecisions.any { it.status == Status.UNKNOWN }
        val hasTransientError = pageDecisions.any {
            it.reason == Reason.TRANSIENT_FAILURE || it.reason == Reason.OMITTED_IN_BATCH
        }
        val effectiveCount = maxOf(orderedIds.size, declaredCount ?: 0)

        // Bookmark summary with postCount > 0 and no postIds is unresolved, never empty.
        if (!orderKnown) {
            val outcome = if (policy.offlineOnly) Outcome.OFFLINE_UNAVAILABLE else Outcome.LOADING
            return Decision(
                orderedIds = emptyList(),
                decisions = emptyList(),
                readable = emptyList(),
                selected = null,
                unresolvedTarget = null,
                alternative = null,
                outcome = outcome,
                actions = emptySet(),
                canLoadMore = false,
                canCompleteSelected = false,
                targetBatch = null,
            )
        }

        if (orderedIds.isEmpty()) {
            val outcome = when {
                declaredCount != null && declaredCount > 0 && !policy.offlineOnly -> Outcome.LOADING
                declaredCount != null && declaredCount > 0 && policy.offlineOnly -> Outcome.OFFLINE_UNAVAILABLE
                else -> Outcome.EMPTY_POOL
            }
            return Decision(
                orderedIds = emptyList(),
                decisions = emptyList(),
                readable = emptyList(),
                selected = null,
                unresolvedTarget = null,
                alternative = null,
                outcome = outcome,
                actions = emptySet(),
                canLoadMore = false,
                canCompleteSelected = false,
                targetBatch = null,
            )
        }

        var selected: Page? = null
        var unresolvedTarget: Page? = null
        var alternative: Page? = null
        var targetBatch: IntRange? = null
        val actions = LinkedHashSet<Action>()

        if (scopedMark == null || scopedMark.completed) {
            // Start at the first readable page unless an earlier slot is still unknown.
            val firstNonBlocked = pageDecisions.firstOrNull { it.status != Status.CONFIRMED_UNREADABLE }
            when (firstNonBlocked?.status) {
                Status.READABLE -> {
                    selected = firstNonBlocked.page
                    actions += Action.OpenTarget(firstNonBlocked.page)
                }
                Status.UNKNOWN -> {
                    unresolvedTarget = firstNonBlocked.page
                    targetBatch = batchRangeFor(orderedIds.indexOf(firstNonBlocked.page.postId), orderedIds.size, batchSize)
                    actions += Action.RetryTarget(
                        firstNonBlocked.page,
                        individualConfirm = firstNonBlocked.reason == Reason.OMITTED_IN_BATCH,
                    )
                    actions += Action.SearchNextReadable
                    val firstReadable = readable.firstOrNull()
                    if (firstReadable != null) {
                        alternative = firstReadable
                        actions += Action.OpenAlternative(firstReadable)
                    }
                }
                Status.CONFIRMED_UNREADABLE, null -> Unit
            }
        } else {
            val anchorIdx = scopedMark.postId?.let { orderedIds.indexOf(it) } ?: -1
            if (anchorIdx >= 0) {
                val anchorDecision = pageDecisions[anchorIdx]
                when (anchorDecision.status) {
                    Status.READABLE -> {
                        selected = anchorDecision.page
                        actions += Action.OpenTarget(anchorDecision.page)
                    }
                    Status.UNKNOWN -> {
                        // Never silently advance past an unknown saved target.
                        unresolvedTarget = anchorDecision.page
                        targetBatch = batchRangeFor(anchorIdx, orderedIds.size, batchSize)
                        actions += Action.RetryTarget(
                            anchorDecision.page,
                            individualConfirm = anchorDecision.reason == Reason.OMITTED_IN_BATCH,
                        )
                        val alt = nearestReadable(pageDecisions, anchorIdx)
                        if (alt != null) {
                            alternative = alt
                            actions += Action.OpenAlternative(alt)
                        }
                    }
                    Status.CONFIRMED_UNREADABLE -> {
                        val fallback = resolveFromConfirmedUnreadable(pageDecisions, anchorIdx)
                        when (fallback.kind) {
                            FallbackKind.READABLE -> {
                                selected = fallback.page
                                actions += Action.OpenTarget(fallback.page!!)
                            }
                            FallbackKind.UNKNOWN -> {
                                unresolvedTarget = fallback.page
                                targetBatch = batchRangeFor(orderedIds.indexOf(fallback.page!!.postId), orderedIds.size, batchSize)
                                actions += Action.RetryTarget(
                                    fallback.page,
                                    individualConfirm = fallback.individualConfirm,
                                )
                                val alt = nearestReadable(pageDecisions, anchorIdx)
                                if (alt != null) {
                                    alternative = alt
                                    actions += Action.OpenAlternative(alt)
                                }
                            }
                            FallbackKind.NONE -> Unit
                        }
                    }
                }
            } else {
                // Saved Post is confirmed absent from the Pool order: relocate by saved original position/slot.
                val startPos = scopedMark.slot.coerceAtLeast(0)
                val firstAtOrAfter = pageDecisions.indexOfFirst { originalPositionOf(it.page.postId, it.page.slot) >= startPos }
                val candidateStart = if (firstAtOrAfter >= 0) firstAtOrAfter else orderedIds.lastIndex
                val fallback = resolveFromConfirmedUnreadable(
                    pageDecisions = pageDecisions,
                    anchorIdx = candidateStart,
                    includeAnchor = firstAtOrAfter >= 0,
                )
                when (fallback.kind) {
                    FallbackKind.READABLE -> {
                        selected = fallback.page
                        actions += Action.OpenTarget(fallback.page!!)
                    }
                    FallbackKind.UNKNOWN -> {
                        unresolvedTarget = fallback.page
                        targetBatch = batchRangeFor(orderedIds.indexOf(fallback.page!!.postId), orderedIds.size, batchSize)
                        actions += Action.RetryTarget(
                            fallback.page,
                            individualConfirm = fallback.individualConfirm,
                        )
                        val alt = nearestReadable(pageDecisions, candidateStart)
                        if (alt != null) {
                            alternative = alt
                            actions += Action.OpenAlternative(alt)
                        }
                    }
                    FallbackKind.NONE -> Unit
                }
            }
        }

        val canLoadMore = !policy.offlineOnly && hasUnknown
        if (canLoadMore) {
            actions += Action.LoadMore
        }
        val canCompleteSelected = selected?.let { page ->
            val decisionIndex = orderedIds.indexOf(page.postId)
            canCompleteAt(decisionIndex, pageDecisions, effectiveCount)
        } ?: false

        val outcome = when {
            readable.isNotEmpty() && (hasUnknown || hasTransientError) -> Outcome.PARTIAL
            readable.isNotEmpty() -> Outcome.READY
            policy.offlineOnly -> Outcome.OFFLINE_UNAVAILABLE
            hasTransientError -> Outcome.FAILED
            hasUnknown -> Outcome.LOADING
            else -> Outcome.FILTERED_ALL
        }

        return Decision(
            orderedIds = orderedIds,
            decisions = pageDecisions,
            readable = readable,
            selected = selected,
            unresolvedTarget = unresolvedTarget,
            alternative = alternative,
            outcome = outcome,
            actions = actions,
            canLoadMore = canLoadMore,
            canCompleteSelected = canCompleteSelected,
            targetBatch = targetBatch,
        )
    }

    /** True only when settled page is readable and no later page up to [effectiveCount] is readable or unknown. */
    private fun canCompleteAt(decisionIndex: Int, decisions: List<PageDecision>, effectiveCount: Int): Boolean {
        val settled = decisions.getOrNull(decisionIndex) ?: return false
        if (settled.status != Status.READABLE) return false
        val settledOriginalPos = originalPositionOf(settled.page.postId, settled.page.slot)
        if (effectiveCount > rawIds.size) {
            // Partial local download (e.g. 30 of 100): subset end cannot prove Pool completion.
            if (settledOriginalPos < effectiveCount - 1) return false
        }
        for (i in decisionIndex + 1 until decisions.size) {
            if (decisions[i].status != Status.CONFIRMED_UNREADABLE) return false
            val next = decisions[i]
            if (next.reason == Reason.LOCAL_MISSING_FILE || next.reason == Reason.LOCAL_NOT_DONE ||
                next.reason == Reason.LOCAL_INCOMPLETE_METADATA || next.reason == Reason.MEDIA_MISSING) return false
            val evidence = evidenceById[next.page.postId]
            if (next.reason == Reason.ACCESS_DENIED && evidence != null && !evidence.confirmedIndividual) return false
        }
        return true
    }

    private enum class FallbackKind { READABLE, UNKNOWN, NONE }

    private data class Fallback(
        val kind: FallbackKind,
        val page: Page? = null,
        val individualConfirm: Boolean = false,
    )

    private fun resolveFromConfirmedUnreadable(
        pageDecisions: List<PageDecision>,
        anchorIdx: Int,
        includeAnchor: Boolean = false,
    ): Fallback {
        val forwardStart = if (includeAnchor) anchorIdx else anchorIdx + 1
        for (i in forwardStart until pageDecisions.size) {
            val d = pageDecisions[i]
            if (d.status == Status.READABLE) return Fallback(FallbackKind.READABLE, d.page)
            if (d.status == Status.UNKNOWN) {
                return Fallback(FallbackKind.UNKNOWN, d.page, d.reason == Reason.OMITTED_IN_BATCH)
            }
        }
        for (i in (forwardStart - 1).coerceAtMost(pageDecisions.lastIndex) downTo 0) {
            val d = pageDecisions[i]
            if (d.status == Status.READABLE) return Fallback(FallbackKind.READABLE, d.page)
            if (d.status == Status.UNKNOWN) {
                return Fallback(FallbackKind.UNKNOWN, d.page, d.reason == Reason.OMITTED_IN_BATCH)
            }
        }
        return Fallback(FallbackKind.NONE)
    }

    private fun nearestReadable(pageDecisions: List<PageDecision>, anchorIdx: Int): Page? {
        for (i in (anchorIdx + 1).coerceAtLeast(0) until pageDecisions.size) {
            if (pageDecisions[i].status == Status.READABLE) return pageDecisions[i].page
        }
        for (i in (anchorIdx - 1).coerceAtMost(pageDecisions.lastIndex) downTo 0) {
            if (pageDecisions[i].status == Status.READABLE) return pageDecisions[i].page
        }
        return null
    }

    private fun evaluate(postId: Long, slot: Int): PageDecision {
        val page = Page(postId, slot)
        // Site-level access denial blocks both online and local copies immediately.
        if (policy.siteAccessDenied) {
            return PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.ACCESS_DENIED)
        }
        val explicit = evidenceById[postId]
        if (explicit != null) return evaluateEvidence(page, explicit)
        return evaluateFact(page, facts[postId] ?: Fact.UNKNOWN)
    }

    private fun evaluateEvidence(page: Page, evidence: PageEvidence): PageDecision {
        if (policy.offlineOnly) {
            return evaluateLocal(page, evidence.local, PageDecision.Source.LOCAL_OFFLINE)
        }
        return when (val online = evidence.online) {
            is OnlineState.AVAILABLE -> {
                val filterReason = checkFilter(online.rating, online.tags)
                when {
                    filterReason != null -> PageDecision(page, Status.CONFIRMED_UNREADABLE, filterReason)
                    !online.hasMedia -> PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.MEDIA_MISSING)
                    else -> PageDecision(page, Status.READABLE, Reason.ONLINE_MEDIA, PageDecision.Source.ONLINE)
                }
            }
            OnlineState.CONFIRMED_ABSENT ->
                PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.CONFIRMED_ABSENT)
            OnlineState.DELETED ->
                PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.DELETED)
            is OnlineState.ACCESS_DENIED ->
                PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.ACCESS_DENIED)
            OnlineState.OMITTED ->
                // Successful batch omission cannot justify deletion or reusing a stale local copy.
                PageDecision(page, Status.UNKNOWN, Reason.OMITTED_IN_BATCH)
            is OnlineState.TRANSIENT_ERROR -> {
                val local = evaluateLocal(page, evidence.local, PageDecision.Source.LOCAL_FALLBACK)
                if (local.status == Status.READABLE) local
                else PageDecision(page, Status.UNKNOWN, Reason.TRANSIENT_FAILURE)
            }
            OnlineState.NOT_LOADED -> PageDecision(page, Status.UNKNOWN, Reason.NOT_LOADED)
        }
    }

    private fun evaluateLocal(
        page: Page,
        local: LocalState,
        source: PageDecision.Source,
    ): PageDecision = when (local) {
        LocalState.NONE -> PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_MISSING_FILE)
        LocalState.NOT_DONE -> PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_NOT_DONE)
        LocalState.INCOMPLETE_META -> PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_INCOMPLETE_METADATA)
        is LocalState.COMPLETE -> {
            if (!local.fileReadable) {
                PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_MISSING_FILE)
            } else {
                val normalized = local.rating?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                when {
                    policy.safeMode && normalized != "s" ->
                        PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.FILTERED_SAFE_MODE)
                    policy.blacklistTags.isNotEmpty() && (normalized == null || local.tags.isEmpty()) ->
                        PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_INCOMPLETE_METADATA)
                    local.tags.any { it.lowercase() in policy.blacklistTags } ->
                        PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.FILTERED_BLACKLIST)
                    else -> PageDecision(
                        page,
                        Status.READABLE,
                        if (source == PageDecision.Source.LOCAL_OFFLINE) Reason.LOCAL_OFFLINE else Reason.LOCAL_FALLBACK,
                        source,
                    )
                }
            }
        }
    }

    private fun evaluateFact(page: Page, fact: Fact): PageDecision = when (fact) {
        Fact.ONLINE ->
            if (policy.offlineOnly) PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_MISSING_FILE)
            else PageDecision(page, Status.READABLE, Reason.ONLINE_MEDIA, PageDecision.Source.ONLINE)
        Fact.LOCAL ->
            if (policy.offlineOnly) PageDecision(page, Status.READABLE, Reason.LOCAL_OFFLINE, PageDecision.Source.LOCAL_OFFLINE)
            else PageDecision(page, Status.READABLE, Reason.LOCAL_FALLBACK, PageDecision.Source.LOCAL_FALLBACK)
        Fact.FILTERED, Fact.FILTERED_BLACKLIST ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.FILTERED_BLACKLIST)
        Fact.FILTERED_SAFE ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.FILTERED_SAFE_MODE)
        Fact.DENIED, Fact.AUTH_REQUIRED ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.ACCESS_DENIED)
        Fact.ABSENT ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.CONFIRMED_ABSENT)
        Fact.DELETED ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.DELETED)
        Fact.OMITTED ->
            PageDecision(page, Status.UNKNOWN, Reason.OMITTED_IN_BATCH)
        Fact.TRANSIENT_ERROR ->
            PageDecision(page, Status.UNKNOWN, Reason.TRANSIENT_FAILURE)
        Fact.UNKNOWN ->
            PageDecision(page, Status.UNKNOWN, Reason.NOT_LOADED)
        Fact.LOCAL_MISSING ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_MISSING_FILE)
        Fact.LOCAL_INCOMPLETE_META ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_INCOMPLETE_METADATA)
        Fact.LOCAL_NOT_DONE ->
            PageDecision(page, Status.CONFIRMED_UNREADABLE, Reason.LOCAL_NOT_DONE)
    }

    private fun checkFilter(rating: String, tags: Set<String>): Reason? {
        val normalized = rating.trim().lowercase()
        if (policy.safeMode && normalized != "s") return Reason.FILTERED_SAFE_MODE
        if (tags.any { it.lowercase() in policy.blacklistTags }) return Reason.FILTERED_BLACKLIST
        return null
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 12

        fun batchRangeFor(slot: Int, total: Int, batchSize: Int = DEFAULT_BATCH_SIZE): IntRange? {
            if (total <= 0 || slot !in 0 until total || batchSize <= 0) return null
            val start = (slot / batchSize) * batchSize
            return start until minOf(start + batchSize, total)
        }
    }
}
