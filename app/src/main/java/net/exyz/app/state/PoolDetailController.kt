package net.exyz.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.exyz.app.data.PoolMetadataLoader
import net.exyz.app.data.toPoolOnlineErrorEvidence
import net.exyz.app.model.Blacklist
import net.exyz.app.model.PoolLocalEvidence
import net.exyz.app.model.PoolOnlineEvidence
import net.exyz.app.model.PoolOrderSnapshot
import net.exyz.app.model.PoolPageEvidence
import net.exyz.app.model.PoolPageReason
import net.exyz.app.model.PoolPageStatus
import net.exyz.app.model.PoolReadOutcome
import net.exyz.app.model.PoolReadingDecision
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.evaluatePoolReading

/**
 * Only an unrequested page advances the search.
 * For an omitted explicit/resume target, performs at most one individual confirmation lookup
 * per attempt without fanning out to other omitted IDs; inconclusive results stay UNKNOWN.
 */
internal suspend inline fun PoolOrderSnapshot.resolveReadingStart(
    explicitTargetId: Long? = null,
    decide: () -> PoolReadingDecision,
    fetch: (IntRange) -> Unit,
    confirmSingle: (Long) -> PoolOnlineEvidence? = { null },
    onConfirmed: (Long, PoolOnlineEvidence) -> Unit = { _, _ -> },
): PoolReadingDecision {
    var confirmedOnce = false
    while (true) {
        val decision = decide()
        val target = decision.unresolvedTarget ?: return decision
        val index = checkNotNull(denseIndexOf(target.postId))
        when (decision.decisions[index].reason) {
            PoolPageReason.NOT_LOADED -> {
                fetch(checkNotNull(decision.targetBatch))
            }
            PoolPageReason.OMITTED_IN_BATCH -> {
                if (confirmedOnce || explicitTargetId == null || target.postId != explicitTargetId) {
                    return decision
                }
                confirmedOnce = true
                val evidence = confirmSingle(target.postId) ?: return decision
                when (evidence) {
                    is PoolOnlineEvidence.Available,
                    PoolOnlineEvidence.ConfirmedAbsent,
                    PoolOnlineEvidence.Deleted,
                    is PoolOnlineEvidence.AccessDenied,
                    -> onConfirmed(target.postId, evidence)
                    PoolOnlineEvidence.Omitted,
                    is PoolOnlineEvidence.TransientError,
                    PoolOnlineEvidence.NotLoaded,
                    -> return decision
                }
            }
            else -> return decision
        }
    }
}

internal data class PoolDetailUiState(
    val pool: PoolSummary? = null,
    val site: Site? = null,
    val orderVersion: Long = 0L,
    val loadedPosts: List<Post> = emptyList(),
    val visiblePosts: List<Post> = emptyList(),
    val policy: PoolReadingPolicy? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    // True while loading or retrying a later grid batch, including its failed state.
    val appending: Boolean = false,
    val resolvingStart: Boolean = false,
    val error: Int? = null,
    val endReached: Boolean = false,
    val decision: PoolReadingDecision? = null,
    val startDecision: PoolReadingDecision? = null,
    val omittedIds: Set<Long> = emptySet(),
    val failedIds: Set<Long> = emptySet(),
) {
    val hasMore: Boolean get() = pool?.orderKnown == true && !endReached
    val poolEmpty: Boolean get() = pool?.orderKnown == true && pool.postIds.isEmpty()
    val filteredEmpty: Boolean get() = loadedPosts.isNotEmpty() && visiblePosts.isEmpty()
    val individualRefusal: Boolean get() = decision?.decisions?.any {
        it.confirmedIndividual && when (it.reason) {
            PoolPageReason.ACCESS_DENIED, PoolPageReason.REVOKED, PoolPageReason.CONFIRMED_ABSENT, PoolPageReason.DELETED -> true
            else -> false
        }
    } == true

    // An unrequested next batch alone is ordinary paging, not a partial failure.
    val outcome: PoolReadOutcome get() = when {
        poolEmpty -> PoolReadOutcome.EMPTY_POOL
        visiblePosts.isNotEmpty() -> if (error != null || failedIds.isNotEmpty() || omittedIds.isNotEmpty()) {
            PoolReadOutcome.PARTIAL
        } else PoolReadOutcome.READY
        loading || loadingMore -> PoolReadOutcome.LOADING
        error != null || failedIds.isNotEmpty() || omittedIds.isNotEmpty() || individualRefusal -> PoolReadOutcome.FAILED
        filteredEmpty -> PoolReadOutcome.FILTERED_ALL
        else -> decision?.outcome ?: PoolReadOutcome.LOADING
    }
}

/**
 * Loads a single [PoolSummary]'s Posts in a frozen [PoolOrderSnapshot], one batch at a time.
 * Metadata knowledge, paging progress, and content/access [PoolReadingPolicy] stay independent
 * so safe-mode, blacklist, author-block, and revocation changes take effect immediately without
 * re-fetching or disturbing loaded readable pages.
 */
internal class PoolDetailController(
    private val scope: CoroutineScope,
    private val loadBatch: suspend (List<Long>, Long) -> PoolBatchFetchResult,
    private val batchSize: Int = PoolMetadataLoader.BATCH_SIZE,
    private val confirmSinglePost: (suspend (Long, Long?) -> PoolOnlineEvidence)? = null,
    private val loadLocalEvidence: (suspend (Set<Long>) -> Map<Long, PoolLocalEvidence>)? = null,
) {
    private val _state = MutableStateFlow(PoolDetailUiState())
    val state: StateFlow<PoolDetailUiState> = _state.asStateFlow()

    private var generation = 0L
    private var nextOrderVersion = 0L
    private var job: Job? = null
    private var gridRequest: Any? = null
    private var currentPool: PoolSummary? = null
    private var currentSite: Site? = null
    private var currentLocalPosts: List<Post>? = null
    private var orderSnapshot: PoolOrderSnapshot? = null
    private var batches: List<List<Long>> = emptyList()
    private var nextBatch = 0
    private data class BatchFailure(val message: Int, val append: Boolean)
    private val failedBatches = linkedMapOf<Int, BatchFailure>()
    private val fetched = LinkedHashMap<Long, Post>()
    private val omitted = HashSet<Long>()
    private val failed = HashSet<Long>()
    private val failedEvidence = HashMap<Long, PoolOnlineEvidence>()
    private val localEvidence = HashMap<Long, PoolLocalEvidence>()
    private val confirmedEvidence = HashMap<Long, PoolOnlineEvidence>()
    private val confirmedIndividualIds = HashSet<Long>()
    private var lastStartProgress: ReadingProgress? = null
    private var lastStartLocalPositions: Map<Long, Int> = emptyMap()
    private var policy = PoolReadingPolicy(safe = false, rules = Blacklist(""))

    /**
     * Opens [pool] on [site]. When [keepFrozenOrder] is true and a known order snapshot is already
     * active for the same Pool and Site, remote ordering edits do not disturb the active session.
     */
    fun open(
        pool: PoolSummary,
        site: Site,
        localPosts: List<Post>? = null,
        keepFrozenOrder: Boolean = false,
        orderVersionOverride: Long? = null,
    ) {
        val sameTarget = currentPool?.id == pool.id && currentSite == site && currentLocalPosts == localPosts
        if (sameTarget && currentPool == pool && (orderVersionOverride == null || orderVersionOverride == orderSnapshot?.orderVersion)) return
        if (sameTarget && keepFrozenOrder && currentPool?.orderKnown == true && pool.orderKnown) return

        val token = ++generation
        gridRequest = null
        job?.cancel()
        currentPool = pool
        currentSite = site
        currentLocalPosts = localPosts
        val version = orderVersionOverride ?: ++nextOrderVersion
        val snapshot = if (localPosts != null && !pool.orderKnown) {
            PoolOrderSnapshot(site, pool.id, version, localPosts.map(Post::id), declaredCount = pool.postCount)
        } else {
            PoolOrderSnapshot.from(pool, site, version)
        }
        orderSnapshot = snapshot
        batches = if (localPosts == null && snapshot.orderKnown) snapshot.orderedIds.chunked(batchSize) else emptyList()
        nextBatch = 0
        failedBatches.clear()
        fetched.clear()
        omitted.clear()
        failed.clear()
        failedEvidence.clear()
        localEvidence.clear()
        confirmedEvidence.clear()
        confirmedIndividualIds.clear()
        lastStartProgress = null
        lastStartLocalPositions = emptyMap()

        val empty = batches.isEmpty()
        if (localPosts != null) {
            for (post in localPosts) {
                if (post.site == site) fetched.putIfAbsent(post.id, post)
            }
            _state.value = PoolDetailUiState(
                pool = pool,
                site = site,
                orderVersion = version,
                loading = false,
                endReached = snapshot.orderKnown,
            )
            publish()
        } else {
            _state.value = PoolDetailUiState(
                pool = pool,
                site = site,
                orderVersion = version,
                loading = !empty,
                endReached = empty && snapshot.orderKnown,
            )
            if (empty) {
                publish()
            } else {
                launchGridBatch(token, 0)
            }
        }
    }

    suspend fun resolveStart(
        progress: ReadingProgress?,
        localPositions: Map<Long, Int> = emptyMap(),
        retryUnresolved: Boolean = false,
    ): Long? {
        val snapshot = orderSnapshot ?: return null
        val current = _state.value
        if (current.resolvingStart) return null
        val token = generation
        _state.value = current.copy(resolvingStart = true)
        try {
            if (current.loadingMore) {
                val gridBatch = failedBatches.keys.firstOrNull() ?: nextBatch
                val target = readingDecision(snapshot, progress, localPositions).unresolvedTarget
                if (target != null && target.postId in batches[gridBatch]) {
                    job?.join()
                    if (generation != token) return null
                } else {
                    gridRequest = null
                    job?.cancel()
                    job = null
                    restoreInterruptedBatch()
                }
            }
            val explicitTargetId = if (retryUnresolved) current.startDecision?.unresolvedTarget?.postId
                else progress?.takeUnless { it.completed }?.lastPostId
            if (retryUnresolved) {
                val pending = current.startDecision
                val unresolved = pending?.unresolvedTarget
                if (unresolved != null && pending.decisionFor(unresolved.postId)?.reason != PoolPageReason.OMITTED_IN_BATCH) {
                    fetch(token, checkNotNull(pending.targetBatch).first / batchSize)
                    if (generation != token) return null
                }
            }
            if (failed.isNotEmpty()) {
                refreshLocalEvidence(token, failed.toSet())
                if (generation != token) return null
                publish(keepFlags = true)
            }
            val decision = snapshot.resolveReadingStart(
                explicitTargetId = explicitTargetId,
                decide = { readingDecision(snapshot, progress, localPositions) },
                fetch = { range ->
                    fetch(token, range.first / batchSize)
                    if (generation != token) return null
                },
                confirmSingle = { postId ->
                    val confirmed = confirmSinglePost?.invoke(postId, snapshot.orderVersion)
                    if (generation != token) return null
                    confirmed
                },
                onConfirmed = { postId, evidence ->
                    applyConfirmedEvidence(postId, evidence)
                },
            )
            if (generation != token) return null
            val selected = decision.selected
            if (selected != null) {
                lastStartProgress = null
                lastStartLocalPositions = emptyMap()
                _state.value = _state.value.copy(startDecision = null)
                return selected.postId
            }
            if (decision.unresolvedTarget != null) {
                lastStartProgress = progress
                lastStartLocalPositions = localPositions
                _state.value = _state.value.copy(startDecision = decision)
            }
            return null
        } finally {
            if (generation == token) _state.value = _state.value.copy(resolvingStart = false)
        }
    }

    fun clearStartRecovery() {
        lastStartProgress = null
        lastStartLocalPositions = emptyMap()
        if (_state.value.startDecision != null) {
            _state.value = _state.value.copy(startDecision = null)
        }
    }

    private fun applyConfirmedEvidence(postId: Long, evidence: PoolOnlineEvidence) {
        val activeSite = currentSite
        when (evidence) {
            is PoolOnlineEvidence.Available -> {
                if (evidence.post.id == postId && (activeSite == null || evidence.post.site == activeSite)) {
                    fetched[postId] = evidence.post
                    omitted.remove(postId)
                    failed.remove(postId)
                    failedEvidence.remove(postId)
                    confirmedEvidence.remove(postId)
                    confirmedIndividualIds += postId
                }
            }
            PoolOnlineEvidence.ConfirmedAbsent,
            PoolOnlineEvidence.Deleted,
            is PoolOnlineEvidence.AccessDenied,
            -> {
                fetched.remove(postId)
                omitted.remove(postId)
                failed.remove(postId)
                failedEvidence.remove(postId)
                confirmedEvidence[postId] = evidence
                confirmedIndividualIds += postId
            }
            PoolOnlineEvidence.Omitted,
            is PoolOnlineEvidence.TransientError,
            PoolOnlineEvidence.NotLoaded,
            -> Unit
        }
        publish(keepFlags = true)
    }

    fun loadMore() {
        val current = _state.value
        if (!current.hasMore || current.loading || current.loadingMore || current.resolvingStart || current.error != null) return
        val batch = nextBatch
        if (batch >= batches.size) {
            _state.value = current.copy(endReached = true)
            return
        }
        val token = generation
        _state.value = current.copy(loadingMore = true, appending = current.visiblePosts.isNotEmpty())
        launchGridBatch(token, batch)
    }

    private fun restoreInterruptedBatch() {
        val failure = failedBatches.values.firstOrNull()
        _state.value = _state.value.copy(
            loading = false,
            loadingMore = false,
            error = failure?.message,
            appending = failure?.append == true,
        )
    }

    fun retry() {
        val current = _state.value
        val (batch, failure) = failedBatches.entries.firstOrNull() ?: return
        if (current.pool == null || current.loading || current.loadingMore) return
        if (batch >= batches.size) return
        val token = generation
        val initial = current.loadedPosts.isEmpty()
        _state.value = current.copy(
            error = null,
            loading = initial,
            loadingMore = !initial,
            appending = failure.append,
        )
        launchGridBatch(token, batch)
    }

    fun setPolicy(nextPolicy: PoolReadingPolicy) {
        policy = nextPolicy
        if (_state.value.pool != null) publish(keepFlags = true)
    }

    fun resumeTarget(progress: ReadingProgress?, localPositions: Map<Long, Int> = emptyMap()): Long? {
        val snapshot = orderSnapshot ?: return null
        return readingDecision(snapshot, progress, localPositions).preferredTarget?.postId
    }

    fun close() {
        generation++
        gridRequest = null
        job?.cancel()
        job = null
        currentPool = null
        currentSite = null
        currentLocalPosts = null
        orderSnapshot = null
        batches = emptyList()
        nextBatch = 0
        failedBatches.clear()
        fetched.clear()
        omitted.clear()
        failed.clear()
        failedEvidence.clear()
        localEvidence.clear()
        confirmedEvidence.clear()
        confirmedIndividualIds.clear()
        lastStartProgress = null
        lastStartLocalPositions = emptyMap()
        _state.value = PoolDetailUiState()
    }

    private fun launchGridBatch(token: Long, batch: Int) {
        val request = Any()
        gridRequest = request
        job = scope.launch { fetch(token, batch, request) }
    }

    private fun isCurrent(token: Long, request: Any?): Boolean =
        token == generation && (request == null || request === gridRequest)

    private suspend fun fetch(token: Long, batchIndex: Int, request: Any? = null) {
        if (!isCurrent(token, request)) return
        val targeted = request == null
        val batchIds = batches[batchIndex]
        // A reading jump can fail alongside an earlier grid request. Keep each retry's origin.
        val append = failedBatches[batchIndex]?.append ?: (!targeted && _state.value.appending)
        val requestedSet = batchIds.toHashSet()
        val activeSite = currentSite
        val activeOrderVersion = orderSnapshot?.orderVersion
        try {
            val result = loadBatch(batchIds, checkNotNull(activeOrderVersion))
            if (!isCurrent(token, request)) return
            for ((id, post) in result.postsById) {
                if (id in requestedSet && (activeSite == null || post.site == activeSite)) {
                    fetched.putIfAbsent(id, post)
                    omitted.remove(id)
                    failed.remove(id)
                    failedEvidence.remove(id)
                }
            }
            for (id in result.omittedIds) {
                if (id in requestedSet && id !in fetched && id !in confirmedEvidence) {
                    omitted += id
                    failed.remove(id)
                    failedEvidence.remove(id)
                }
            }
            val batchError = result.error
            if (batchError != null) {
                val onlineError = batchError.toPoolOnlineErrorEvidence(singlePost = false)
                for (id in requestedSet) {
                    if (result.failed(id) && id !in fetched) {
                        failed += id
                        if (failedEvidence[id] !is PoolOnlineEvidence.AccessDenied) failedEvidence[id] = onlineError
                    }
                }
                refreshLocalEvidence(token, requestedSet, request)
                if (!isCurrent(token, request)) return
                failedBatches[batchIndex] = BatchFailure(userMessage(batchError), append)
                publish()
                return
            }
            // A jump may fill a later batch. Only advance over a contiguous loaded prefix.
            while (nextBatch < batches.size && batches[nextBatch].all { it in fetched || it in omitted || it in confirmedEvidence }) nextBatch++
            val clearedFailure = failedBatches.remove(batchIndex) != null
            publish(keepFlags = targeted && !clearedFailure)
        } catch (error: Throwable) {
            if (error is CancellationException) {
                if (!targeted && isCurrent(token, request)) {
                    restoreInterruptedBatch()
                }
                throw error
            }
            if (!isCurrent(token, request)) return
            val onlineError = error.toPoolOnlineErrorEvidence(singlePost = false)
            for (id in requestedSet) {
                if (id !in fetched) {
                    failed += id
                    if (failedEvidence[id] !is PoolOnlineEvidence.AccessDenied) failedEvidence[id] = onlineError
                }
            }
            refreshLocalEvidence(token, requestedSet, request)
            if (!isCurrent(token, request)) return
            failedBatches[batchIndex] = BatchFailure(userMessage(error), append)
            publish()
        }
    }

    private suspend fun refreshLocalEvidence(token: Long, ids: Set<Long>, request: Any? = null) {
        val load = loadLocalEvidence ?: return
        val candidates = ids.filterTo(HashSet()) {
            (failedEvidence[it] as? PoolOnlineEvidence.TransientError)?.allowsFallback == true &&
                it !in omitted && it !in confirmedEvidence
        }
        val copies = if (candidates.isEmpty()) emptyMap() else load(candidates)
        if (!isCurrent(token, request)) return
        localEvidence.keys.removeAll(ids)
        localEvidence.putAll(copies)
    }

    private fun readingDecision(
        snapshot: PoolOrderSnapshot,
        progress: ReadingProgress? = null,
        localPositions: Map<Long, Int> = emptyMap(),
    ): PoolReadingDecision {
        val localMode = currentLocalPosts != null
        val effectivePolicy = if (localMode) policy.copy(offlineOnly = true) else policy
        val evidence = HashMap<Long, PoolPageEvidence>(snapshot.orderedIds.size)
        for (id in snapshot.orderedIds) {
            val loaded = fetched[id]
            evidence[id] = when {
                localMode -> if (loaded != null) {
                    PoolPageEvidence(
                        local = PoolLocalEvidence.Complete(
                            rating = loaded.rating,
                            tags = loaded.tags.toSet(),
                            artists = loaded.artists,
                            uploaderId = loaded.uploaderId,
                            uploaderName = loaded.uploaderName,
                            fileReadable = true,
                            post = loaded,
                            downloadMetadata = true,
                        ),
                    )
                } else {
                    PoolPageEvidence(local = PoolLocalEvidence.None)
                }
                loaded != null -> PoolPageEvidence(
                    online = PoolOnlineEvidence.Available(loaded),
                    confirmedIndividual = id in confirmedIndividualIds,
                )
                id in confirmedEvidence -> PoolPageEvidence(
                    online = confirmedEvidence.getValue(id),
                    confirmedIndividual = true,
                )
                id in omitted -> PoolPageEvidence(online = PoolOnlineEvidence.Omitted)
                id in failed -> PoolPageEvidence(
                    online = failedEvidence.getValue(id),
                    local = localEvidence[id] ?: PoolLocalEvidence.None,
                )
                else -> PoolPageEvidence(online = PoolOnlineEvidence.NotLoaded)
            }
        }
        return evaluatePoolReading(snapshot, evidence, effectivePolicy, progress, localPositions, batchSize)
    }

    private fun publish(keepFlags: Boolean = false) {
        val error = failedBatches.values.firstOrNull()
        val snapshot = orderSnapshot ?: return
        val localMode = currentLocalPosts != null
        val decision = readingDecision(snapshot)
        val ordered = snapshot.orderedIds.mapNotNull(fetched::get)
        val visible = decision.readable.mapNotNull { fetched[it.postId] }
        val prev = _state.value
        val updatedStartDecision = if (prev.startDecision != null) {
            readingDecision(snapshot, lastStartProgress, lastStartLocalPositions)
        } else {
            null
        }
        _state.value = prev.copy(
            orderVersion = snapshot.orderVersion,
            loadedPosts = ordered,
            visiblePosts = visible,
            policy = policy,
            loading = if (keepFlags) prev.loading else false,
            loadingMore = if (keepFlags) prev.loadingMore else false,
            error = if (keepFlags) prev.error else error?.message,
            appending = if (keepFlags) prev.appending else error?.append == true,
            endReached = if (localMode) snapshot.orderKnown else (snapshot.orderKnown && nextBatch >= batches.size),
            decision = decision,
            startDecision = updatedStartDecision,
            omittedIds = omitted.toSet(),
            failedIds = failed.toSet(),
        )
    }
}

internal fun adjacentPosts(posts: List<Post>, currentId: Long): Pair<Post?, Post?> {
    val index = posts.indexOfFirst { it.id == currentId }
    if (index < 0) return null to null
    return posts.getOrNull(index - 1) to posts.getOrNull(index + 1)
}
