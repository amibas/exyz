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
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.supportsNotes

internal data class PostDetailUiState(
    val post: Post? = null,
    val loading: Boolean = false,
    val error: Int? = null,
    val notes: List<Note> = emptyList(),
    val notesLoading: Boolean = false,
    val tagCounts: Map<String, Long> = emptyMap(),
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
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val baseState = MutableStateFlow(PostDetailUiState())

    val comments: CommentThread? = commentGateway?.let { gw ->
        CommentThread(
            scope = vmScope,
            gateway = gw,
            credentials = siteSession.credentials::get,
            safeOnly = siteSession::isEffectiveSafe,
            session = siteSession.epoch::get,
        )
    }

    val state: StateFlow<PostDetailUiState> = combine(
        baseState,
        siteSession.favoriteOverrides,
    ) { current, overrides ->
        val post = current.post ?: return@combine current
        val override = overrides[post.id] ?: return@combine current
        if (override == post.favorited) current else current.copy(post = post.copy(favorited = override))
    }.stateIn(vmScope, SharingStarted.Eagerly, baseState.value)

    init {
        val initialEpoch = siteSession.epoch.get()
        hydrate()
        vmScope.launch {
            siteSession.sessionEpoch
                .dropWhile { it == initialEpoch }
                .collect {
                    baseState.value = PostDetailUiState()
                    comments?.reset()
                    hydrate(forceRemote = true)
                }
        }
    }

    override fun onCleared() {
        comments?.reset()
        super.onCleared()
    }

    fun hydrate(forceRemote: Boolean = false) {
        if (!forceRemote) {
            val hot = siteSession.postCache.get(postId)
            if (hot != null) {
                onPostResolved(hot)
                return
            }
        }
        baseState.value = baseState.value.copy(loading = true, error = null)
        val requestSession = siteSession.epoch.get()
        val auth = siteSession.credentials.get()
        vmScope.launch {
            try {
                val local = if (forceRemote) null else localPostLookup(postId)
                if (requestSession != siteSession.epoch.get()) return@launch
                val post = local ?: gateway.post(postId, auth)
                if (requestSession != siteSession.epoch.get()) return@launch
                siteSession.cacheIfCurrent(requestSession) { siteSession.postCache.put(post) }
                onPostResolved(post)
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                if (requestSession == siteSession.epoch.get()) {
                    baseState.value = baseState.value.copy(
                        loading = false,
                        error = userMessage(error),
                    )
                }
            }
        }
    }

    fun retry() = hydrate(forceRemote = true)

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
