package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.VoteDirection
import net.exyz.app.model.supportsNotes
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource

internal data class PostVisit(val post: Post, val origin: PostDetailSource)

/** Deliberate openings awaiting their first visible, permitted detail; never saved to disk. */
internal class PostVisitJournal : ViewModel() {
    private var pending: AppRoute.PostDetail? = null
    fun open(route: AppRoute.PostDetail) {
        pending = route
    }

    fun retain(route: AppRoute?) {
        if (pending != null && pending != route) pending = null
    }

    fun take(route: AppRoute.PostDetail, post: Post): PostVisit? {
        if (pending != route || post.id != route.postId) return null
        pending = null
        return PostVisit(post, route.source)
    }
}

internal data class PostDetailUiState(
    val post: Post? = null,
    val loading: Boolean = false,
    val error: Int? = null,
    val notes: List<Note> = emptyList(),
    val notesLoading: Boolean = false,
    val tagCounts: Map<String, Long> = emptyMap(),
    val vote: VoteState = VoteState(),
)

/**
 * Pure Navigation 3 entry-scoped [ViewModel] backing **Post** detail.
 * Hydrates immediately from [SiteSession.postCache], local **Post Bookmarks**, or [DownloadRecord]
 * lookup; falls back to fetching the **Post** by ID through [GalleryGateway] on cold restoration.
 * Owns [CommentThread], online/offline **Note** resolution, tag counts, and reactive
 * [SiteSession.favoriteOverrides] overlay.
 */
internal class PostDetailViewModel(
    val siteSession: SiteSession,
    private val postId: Long,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    commentGateway: CommentGateway? = null,
    private val offlineNotesResolver: OfflineNotesResolver? = null,
    private val localPostLookup: suspend (Long) -> Post? = { null },
    coroutineScope: CoroutineScope? = null,
    private val fromDownload: Boolean = false,
    uploadOwner: Long? = null,
    revalidateOnOpen: Boolean = false,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val baseState = MutableStateFlow(PostDetailUiState())
    private val votes = siteSession.attachPostVote(postId, vmScope.coroutineContext.job, uploadOwner)
    private var download: Post? = null
    @Volatile private var opening = 0L
    private var detailJob: kotlinx.coroutines.Job? = null
    private val ownerAccount = siteSession.accountGeneration
    fun isPostPermitted(post: Post): Boolean = ownerAccount == siteSession.accountGeneration && votes.permits(post)

    val comments: CommentThread? = commentGateway?.let { gw ->
        CommentThread(
            scope = vmScope,
            gateway = gw,
            credentials = siteSession.credentials::get,
            safeOnly = siteSession::isEffectiveSafe,
            session = siteSession.epoch::get,
            siteSession = siteSession,
        )
    }

    val state: StateFlow<PostDetailUiState> = combine(
        baseState,
        siteSession.favoriteOverrides,
        votes.state,
        siteSession.preferences.state,
        siteSession.safeOnly,
    ) { current, overrides, snapshot, prefs, _ ->
        if (ownerAccount != siteSession.accountGeneration) return@combine PostDetailUiState()
        val vote = snapshot.vote
        val read = snapshot.read
        val post = if (read?.error != null) {
            download?.takeIf { read.error != R.string.filtered_post && votes.permits(it) }
                ?: return@combine PostDetailUiState(error = read.error, vote = vote)
        } else read?.post ?: current.post ?: return@combine current.copy(vote = vote)
        if (!prefs.filterReady) return@combine PostDetailUiState(loading = prefs.loading, error = prefs.error)
        if (!votes.permits(post)) return@combine PostDetailUiState(error = R.string.filtered_post)
        val favorited = overrides[post.id] ?: post.favorited
        val score = vote.confirmed?.score ?: post.score
        val displayed = if (post.score == score && post.favorited == favorited) post
            else post.copy(score = score, favorited = favorited)
        current.copy(post = displayed, vote = vote, loading = false, error = null)
    }.stateIn(vmScope, SharingStarted.Eagerly, baseState.value)

    init {
        var epoch = siteSession.epoch.get()
        vmScope.launch {
            votes.state.map { it.read }.distinctUntilChanged().collect { read ->
                if (read == null || ownerAccount != siteSession.accountGeneration) return@collect
                if (read.post != null) onPostResolved(read.post)
                else {
                    comments?.reset()
                    baseState.value = PostDetailUiState(error = read.error)
                }
            }
        }
        hydrate(forceRemote = revalidateOnOpen && !fromDownload)
        vmScope.launch {
            combine(siteSession.safeOnly, siteSession.preferences.state) { safe, prefs -> safe to prefs.filterPolicy }
                .distinctUntilChanged().collect {
                    synchronized(siteSession) {
                        if (ownerAccount != siteSession.accountGeneration || !siteSession.isFilterPolicyReady()) return@collect
                        val post = votes.state.value.read?.post ?: baseState.value.post ?: return@collect
                        if (!votes.permits(post) && post.id !in siteSession.postCache.revokedIds.value) votes.withhold(post)
                    }
                }
        }
        if (comments != null) {
            vmScope.launch { siteSession.viewer.collect { comments.updateViewer() } }
            vmScope.launch {
                combine(baseState, siteSession.preferences.state, siteSession.sessionEpoch) { detail, prefs, session ->
                    // Preserve drafts during same-viewer renewal until preference loading settles.
                    if (detail.post == null || !prefs.filterReady && prefs.error == null) null
                    else session to (prefs.fullPreferences?.hideComments == false)
                }.distinctUntilChanged().collect { access ->
                    if (access == null) return@collect
                    synchronized(siteSession) {
                        if (ownerAccount != siteSession.accountGeneration || access.first != siteSession.epoch.get()) return@collect
                        if (!access.second) {
                            comments.reset()
                            return@collect
                        }
                        val post = baseState.value.post ?: return@collect
                        if (siteSession.preferences.state.value.fullPreferences?.hideComments != false || !votes.permits(post)) return@collect
                        if (comments.state.value.postId == postId) comments.reauthenticate() else comments.open(postId)
                    }
                }
            }
        }
        vmScope.launch {
            siteSession.sessionEpoch.collect { next ->
                if (next != epoch) {
                    epoch = next
                    if (ownerAccount == siteSession.accountGeneration) {
                        // Renewal keeps discussion drafts, but never presents the previous credentials' Post.
                        download = null
                        baseState.value = PostDetailUiState(loading = true)
                        hydrate(forceRemote = !fromDownload)
                    } else {
                        opening++
                        detailJob?.cancel()
                        baseState.value = PostDetailUiState()
                        comments?.reset()
                    }
                }
            }
        }
    }

    override fun onCleared() {
        comments?.reset()
        super.onCleared()
    }

    fun hydrate(forceRemote: Boolean = false) {
        if (ownerAccount != siteSession.accountGeneration) return
        val generation = ++opening
        detailJob?.cancel()
        val epoch = siteSession.epoch.get()
        val auth = siteSession.credentials.get()
        val voting = auth.isSignedIn && siteSession.site.capabilities.postVoting
        val isCurrent = { generation == opening && epoch == siteSession.epoch.get() }
        if (baseState.value.post == null) baseState.value = baseState.value.copy(loading = true, error = null)
        detailJob = vmScope.launch {
            var token: Long? = null
            try {
                siteSession.preferences.state.first { it.filterReady }
                if (!isCurrent()) return@launch
                val previous = votes.state.value.read
                val cached = if (forceRemote) baseState.value.post else siteSession.postCache.get(postId)
                val lookup = if (!forceRemote && (cached == null || fromDownload)) localPostLookup(postId) else null
                if (!isCurrent()) return@launch
                siteSession.cacheIfCurrent(epoch) {
                    if (fromDownload && lookup != null) download = lookup.takeIf(votes::permits)
                    if (previous === votes.state.value.read) {
                        val local = cached ?: lookup
                        if (local != null && !votes.permits(local)) {
                            votes.revoke(R.string.filtered_post, local)
                        } else if (local != null && previous?.error == null &&
                            (fromDownload || postId !in siteSession.postCache.revokedIds.value)) {
                            if (cached == null && !fromDownload) siteSession.postCache.put(local)
                            onPostResolved(previous?.post ?: local)
                        }
                    }
                }
                if (baseState.value.post != null && !forceRemote && !voting && !fromDownload) return@launch
                token = votes.beginRead() ?: run {
                    if (baseState.value.post == null) {
                        baseState.value = PostDetailUiState(error = votes.state.value.vote.problem?.message ?: R.string.download_details_failed)
                    }
                    return@launch
                }
                val detail = gateway.postDetail(postId, auth, isCurrent)
                if (!isCurrent()) return@launch
                siteSession.cacheIfCurrent(epoch) { votes.finishRead(token, detail.post, detail.vote) }
            } catch (ce: CancellationException) {
                synchronized(siteSession) { token?.let { votes.cancelRead(it) } }
                throw ce
            } catch (error: Exception) {
                if (!isCurrent()) return@launch
                siteSession.cacheIfCurrent(epoch) {
                    token?.let { votes.failRead(it, error) }
                    if (baseState.value.post == null) baseState.value = PostDetailUiState(error = userMessage(error))
                }
            }
        }
    }

    fun retry() {
        if (!votes.state.value.vote.waiting) hydrate(forceRemote = true)
    }

    fun retryVote() {
        val vote = votes.state.value.vote
        if (vote.direction == VoteDirection.Unknown && !vote.checking && !vote.waiting && !vote.pending) retry()
    }

    fun vote(direction: VoteDirection) {
        val post = state.value.post ?: return
        if (ownerAccount == siteSession.accountGeneration && post.id == postId && post.site == siteSession.site) votes.tap(direction, gateway)
    }

    fun toggleFavorite(onFailure: (Throwable) -> Unit = {}) {
        val post = state.value.post ?: return
        siteSession.toggleFavorite(post, onFailure = onFailure)
    }

    private fun onPostResolved(post: Post) {
        val opened = baseState.value.post != null
        baseState.value = baseState.value.copy(
            post = post,
            loading = false,
            error = null,
        )
        if (opened) return
        loadNotes(post)
        loadTagCounts(post)
    }

    private fun loadNotes(post: Post) {
        if (!post.supportsNotes) return
        baseState.value = baseState.value.copy(notesLoading = true)
        val requestSession = siteSession.epoch.get()
        val auth = siteSession.credentials.get()
        vmScope.launch {
            try {
                if (requestSession != siteSession.epoch.get()) return@launch
                val resolved = siteSession.notesCache.get(post) {
                    if (offlineNotesResolver != null) {
                        offlineNotesResolver.loadLive(post) {
                            gateway.notes(post.id, auth) { requestSession == siteSession.epoch.get() }
                        }
                    } else {
                        gateway.notes(post.id, auth) { requestSession == siteSession.epoch.get() }
                    }
                }
                if (requestSession != siteSession.epoch.get()) return@launch
                baseState.value = baseState.value.copy(notes = resolved, notesLoading = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (requestSession == siteSession.epoch.get()) {
                    baseState.value = baseState.value.copy(notesLoading = false)
                }
            }
        }
    }

    private fun loadTagCounts(post: Post) {
        val allTags = post.tags.ifEmpty { return }
        val requestSession = siteSession.epoch.get()
        vmScope.launch {
            val counts = siteSession.tagCounts(allTags)
            if (requestSession != siteSession.epoch.get()) return@launch
            baseState.value = baseState.value.copy(tagCounts = counts)
        }
    }
}
