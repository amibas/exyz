package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.VoteDirection
import net.exyz.app.model.supportsNotes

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
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val baseState = MutableStateFlow(PostDetailUiState())
    private val votes = siteSession.attachPostVote(postId, vmScope.coroutineContext.job)
    @Volatile private var opening = 0L
    private var detailJob: kotlinx.coroutines.Job? = null
    private val ownerAccount = siteSession.accountGeneration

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
    ) { current, overrides, vote ->
        val post = current.post ?: return@combine current
        val favorited = overrides[post.id] ?: post.favorited
        val score = vote.confirmed?.score ?: post.score
        val displayed = if (post.score == score && post.favorited == favorited) post
            else post.copy(score = score, favorited = favorited)
        current.copy(post = displayed, vote = vote)
    }.stateIn(vmScope, SharingStarted.Eagerly, baseState.value)

    init {
        var epoch = siteSession.epoch.get()
        hydrate()
        if (comments != null) vmScope.launch { siteSession.viewer.collect { comments.updateViewer() } }
        vmScope.launch {
            siteSession.sessionEpoch.collect { next ->
                if (next != epoch) {
                    epoch = next
                    if (ownerAccount == siteSession.accountGeneration) {
                        comments?.reauthenticate()
                        hydrate(forceRemote = true)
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
        val cached = if (forceRemote) baseState.value.post else siteSession.postCache.get(postId)
        if (cached != null && baseState.value.post == null) onPostResolved(cached)
        if (cached == null) baseState.value = baseState.value.copy(loading = true, error = null)
        detailJob = vmScope.launch {
            var token: Long? = null
            try {
                val local = cached ?: if (forceRemote) null else localPostLookup(postId)
                if (!isCurrent()) return@launch
                if (local != null && cached == null) {
                    siteSession.cacheIfCurrent(epoch) { siteSession.postCache.put(local) }
                    onPostResolved(local)
                }
                if (local != null && !forceRemote && !voting && !fromDownload) return@launch
                if (voting) {
                    token = votes.beginRead()
                    if (token == null && local != null) return@launch
                }
                val detail = gateway.postDetail(postId, auth, isCurrent)
                if (!isCurrent()) return@launch
                var accepted = token != null || !voting
                siteSession.cacheIfCurrent(epoch) {
                    if (token != null) accepted = votes.finishRead(token, detail.post, detail.vote)
                    if (accepted) siteSession.postCache.put(detail.post)
                }
                if (local == null) onPostResolved(detail.post)
                else if (accepted) baseState.value = baseState.value.copy(post = detail.post)
            } catch (ce: CancellationException) {
                synchronized(siteSession) { token?.let { votes.cancelRead(it) } }
                throw ce
            } catch (error: Exception) {
                if (!isCurrent()) return@launch
                siteSession.cacheIfCurrent(epoch) { token?.let { votes.failRead(it, error) } }
                if (baseState.value.post == null || (error is net.exyz.app.data.BridgeException.Denied && !fromDownload)) {
                    if (error is net.exyz.app.data.BridgeException.Denied && !fromDownload) {
                        siteSession.postCache.remove(postId)
                        comments?.reset()
                    }
                    baseState.value = baseState.value.copy(post = null, loading = false, error = userMessage(error))
                }
            }
        }
    }

    fun retry() = hydrate(forceRemote = true)

    fun retryVote() {
        val vote = votes.state.value
        if (vote.direction == VoteDirection.Unknown && !vote.checking && !vote.waiting && !vote.pending) retry()
    }

    fun vote(direction: VoteDirection) {
        val post = baseState.value.post ?: return
        if (post.id == postId && post.site == siteSession.site) votes.tap(direction, gateway)
    }

    fun toggleFavorite(onFailure: (Throwable) -> Unit = {}) {
        val post = state.value.post ?: return
        siteSession.toggleFavorite(post, onFailure = onFailure)
    }

    private fun onPostResolved(post: Post) {
        baseState.value = baseState.value.copy(
            post = post,
            loading = false,
            error = null,
        )
        comments?.open(post.id)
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
