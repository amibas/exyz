package net.exyz.app.state

import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.data.ArtistSubscriptionRepository
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post
import net.exyz.app.model.SubscriptionUnreadState
import net.exyz.app.model.computeSubscriptionUnread
import net.exyz.app.model.baselineSeedsForLoadedFeed
import net.exyz.app.model.validateArtistTag
import net.exyz.app.model.eligibleArtistTags
import net.exyz.app.model.passesContentFilter
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.navigation.SubscriptionScope
import java.io.IOException

/**
 * Site-scoped [ViewModel] for the subscriptions feed, artist suggestions and read actions.
 */
internal class SubscriptionsViewModel(
    val siteSession: SiteSession,
    private val settingsRepository: SettingsRepository,
    private val subscriptionRepository: ArtistSubscriptionRepository,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    autoLoad: Boolean = false,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
    initialSelectedArtist: String? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private var active = initialActive
    val subscriptions: StateFlow<List<ArtistSubscription>> = subscriptionRepository.subscriptions
    val subscribedArtistTags: StateFlow<Set<String>> = subscriptionRepository.subscribedArtistTags

    private val _readFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val readFailures = _readFailures.asSharedFlow()

    private val loadedPosts = MutableStateFlow<Map<String?, List<Post>>>(emptyMap())
    private var presentedArtist: String? = null
    private var presentedPosts: List<Post> = emptyList()
    val observedPosts: StateFlow<Map<Long, Post>> = loadedPosts
        .map { lists -> lists.values.asSequence().flatten().associateBy { it.id } }
        .stateIn(vmScope, SharingStarted.Eagerly, emptyMap())
    @Volatile private var resultEpoch = siteSession.epoch.get()

    private fun currentPageSize() = GalleryDisplayState(
        settingsRepository.settings.value.galleryDisplay,
        settingsRepository.settings.value.galleryPageDisplays,
    ).forPage(GalleryPage.SUBSCRIPTIONS).pageSize

    private val feed = SubscriptionsFeed(
        scope = vmScope,
        site = siteSession.site,
        searchPosts = { tags, page, limit ->
            val auth = siteSession.credentials.get()
            val epoch = siteSession.epoch.get()
            val current = { epoch == siteSession.epoch.get() && siteSession.credentials.get() === auth }
            val loaded = gateway.search(tags, page, limit, auth, isCurrent = current)
            if (!current()) throw CancellationException()
            loaded
        },
        pageSize = ::currentPageSize,
        safeOnly = siteSession::isEffectiveSafe,
        ready = siteSession::isFilterPolicyReady,
        autoLoad = autoLoad,
        initialActive = initialActive,
        initialSelectedArtist = initialSelectedArtist,
        onLoaded = ::onPageLoaded,
    )

    val state: StateFlow<SubscriptionsFeedUiState> = combine(
        feed.state,
        siteSession.favoriteOverrides,
    ) { current, overrides ->
        val overlaid = current.posts.withFavoriteOverrides(overrides)
        if (overlaid === current.posts) current else current.copy(posts = overlaid)
    }.stateIn(vmScope, SharingStarted.Eagerly, feed.state.value)

    private val suggestionController = ArtistSuggestionController(
        scope = vmScope,
        subscribed = { subscribedArtistTags.value },
        load = { prefix, isCurrent ->
            val epoch = siteSession.epoch.get()
            gateway.artistSuggestions(prefix, siteSession.credentials.get()) {
                isCurrent() && epoch == siteSession.epoch.get()
            }
        },
    )

    val artistSuggestions: StateFlow<List<String>> = suggestionController.suggestions
    val artistSuggestionsLoading: StateFlow<Boolean> = suggestionController.loading

    init {
        vmScope.launch {
            subscriptionRepository.load()
            subscriptions.collect { items ->
                val tags = items.map { it.artistTag }
                loadedPosts.update { current -> current.filterKeys { it == null || it in tags } }
                feed.onSubscriptionsChanged(tags)
            }
        }
        siteSession.observeQueryPolicy(vmScope) { change, safe ->
            if (change == QueryChange.SESSION) {
                suggestionController.clear()
                loadedPosts.value = emptyMap()
                presentedArtist = null
                presentedPosts = emptyList()
                resultEpoch = siteSession.epoch.get()
                feed.reset()
                if (active && safe != null) feed.refresh(keepContent = false)
            } else if (change == QueryChange.POLICY) {
                if (active && safe != null) feed.refresh(keepContent = true)
                else feed.markDirty(keepContent = true)
            }
        }
        vmScope.launch {
            settingsRepository.settings
                .map { GalleryDisplayState(it.galleryDisplay, it.galleryPageDisplays).forPage(GalleryPage.SUBSCRIPTIONS).pageSize }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    if (active && siteSession.isFilterPolicyReady()) feed.refresh(keepContent = true)
                    else feed.markDirty(keepContent = true)
                }
        }
    }

    fun setActive(active: Boolean) {
        this.active = active
        feed.setActive(active)
    }

    fun ensureLoaded() = feed.activate()

    fun refresh(keepContent: Boolean = feed.state.value.posts.isNotEmpty()) = feed.refresh(keepContent)

    fun retry() = feed.retry()

    fun loadMore(allowRetry: Boolean = false) = feed.loadMore(allowRetry)

    fun scopeFor(postId: Long): SubscriptionScope? {
        val current = state.value
        val artist = current.selectedArtist
        if ((artist != null && artist !in subscribedArtistTags.value) || current.posts.none { it.id == postId }) return null
        return SubscriptionScope(artist)
    }

    fun neighbors(postId: Long, scope: SubscriptionScope?): Pair<Post?, Post?> {
        val current = state.value
        if (scope == null || scope.artist != current.selectedArtist ||
            (scope.artist != null && scope.artist !in subscribedArtistTags.value)) return null to null
        return siteSession.listNeighbors(current.posts, postId)
    }

    fun toggleFavorite(post: Post) = siteSession.toggleFavorite(post)

    fun presented(artist: String?, posts: List<Post>) {
        presentedArtist = artist
        presentedPosts = posts
    }

    private fun recordPresented(artist: String?) {
        if (artist != null && artist == presentedArtist && resultEpoch == siteSession.epoch.get()) {
            recordReads(presentedPosts, listOf(artist))
        }
        presentedArtist = null
        presentedPosts = emptyList()
    }

    fun selectArtist(artistTag: String?) {
        val current = feed.state.value
        val normalizedNext = artistTag?.let { raw ->
            (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag
        }
        if (normalizedNext == current.selectedArtist) return
        recordPresented(current.selectedArtist)
        feed.selectArtist(artistTag)
    }

    fun onLeave() {
        recordPresented(feed.state.value.selectedArtist)
        feed.clearSelection()
    }

    fun onPostVisit(visit: PostVisit) {
        if (visit.origin == PostDetailSource.SUBSCRIPTIONS) {
            recordReads(listOf(visit.post), subscribedArtistTags.value)
        }
    }

    fun markAllRead() {
        if (resultEpoch != siteSession.epoch.get()) return
        val posts = loadedPosts.value.values.asSequence().flatten().associateBy { it.id }
        recordReads(posts.values, subscribedArtistTags.value)
    }

    fun unreadState(): SubscriptionUnreadState {
        if (resultEpoch != siteSession.epoch.get()) return SubscriptionUnreadState()
        val prefs = siteSession.preferences.state.value
        if (!prefs.filterReady) return SubscriptionUnreadState()
        val posts = loadedPosts.value.values.asSequence().flatten().associateBy { it.id }
        return computeSubscriptionUnread(subscriptions.value, posts.values.filter { post ->
            post.site == siteSession.site && post.id !in siteSession.postCache.revokedIds.value &&
                post.passesContentFilter(prefs.effectiveSafe(siteSession.safeOnly.value), prefs.value.rules, prefs.value.blockAuthors)
        })
    }

    fun subscribeArtist(tag: String) {
        vmScope.launch { subscriptionRepository.subscribe(tag) }
    }

    fun unsubscribeArtist(tag: String) {
        vmScope.launch { subscriptionRepository.unsubscribe(tag) }
    }

    fun toggleArtistSubscription(tag: String) {
        vmScope.launch { subscriptionRepository.toggle(tag) }
    }

    fun suggestArtists(prefix: String) = suggestionController.suggest(prefix)

    fun clearArtistSuggestions() = suggestionController.clear()

    private fun onPageLoaded(posts: List<Post>) {
        val feedState = feed.state.value
        loadedPosts.update { it - feedState.selectedArtist + (feedState.selectedArtist to feedState.posts) }
        val expected = subscriptionRepository.captureReadSubscriptions()
        val seeds = baselineSeedsForLoadedFeed(
            subscriptions = expected,
            loadedPosts = posts,
            selectedArtist = feedState.selectedArtist,
        )
        if (seeds.isNotEmpty()) {
            persist { subscriptionRepository.recordReads(expected, emptyMap(), seeds) }
        }
    }

    private fun recordReads(posts: Collection<Post>, artists: Collection<String>) {
        val expected = subscriptionRepository.captureReadSubscriptions()
        val prefs = siteSession.preferences.state.value
        if (!prefs.filterReady) return
        val updates = mutableMapOf<String, MutableSet<Long>>()
        for (post in posts) {
            if (post.site != siteSession.site || post.id in siteSession.postCache.revokedIds.value ||
                !post.passesContentFilter(prefs.effectiveSafe(siteSession.safeOnly.value), prefs.value.rules, prefs.value.blockAuthors)) continue
            for (artist in eligibleArtistTags(post.artists)) {
                if (artist in artists) updates.getOrPut(artist) { mutableSetOf() }.add(post.id)
            }
        }
        if (updates.isNotEmpty()) persist { subscriptionRepository.recordReads(expected, updates) }
    }

    private fun persist(write: suspend () -> Unit) {
        vmScope.launch {
            try {
                write()
            } catch (_: SQLiteException) {
                _readFailures.emit(Unit)
            } catch (_: IOException) {
                _readFailures.emit(Unit)
            }
        }
    }
}
