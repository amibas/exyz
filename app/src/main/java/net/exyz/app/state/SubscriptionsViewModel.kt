package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import net.exyz.app.data.ArtistSubscriptionRepository
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post
import net.exyz.app.model.baselineSeedsForLoadedFeed
import net.exyz.app.model.validateArtistTag
import net.exyz.app.model.watermarksForArtistsRead
import net.exyz.app.model.watermarksForOpenedPost

/**
 * Pure Navigation 3 entry-scoped [ViewModel] wrapping [SubscriptionsFeed],
 * [ArtistSuggestionController], and unread watermark tracking.
 */
internal class SubscriptionsViewModel(
    val siteSession: SiteSession,
    private val settingsRepository: SettingsRepository,
    private val subscriptionRepository: ArtistSubscriptionRepository,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    autoLoad: Boolean = false,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private var active = initialActive
    val subscriptions: StateFlow<List<ArtistSubscription>> = subscriptionRepository.subscriptions
    val subscribedArtistTags: StateFlow<Set<String>> = subscriptionRepository.subscribedArtistTags

    private val _observedPosts = MutableStateFlow<Map<Long, Post>>(emptyMap())
    val observedPosts: StateFlow<Map<Long, Post>> = _observedPosts
    private val _sessionSeenPosts = MutableStateFlow<Set<Long>>(emptySet())
    val sessionSeenPosts: StateFlow<Set<Long>> = _sessionSeenPosts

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
        vmScope.launch { subscriptionRepository.load() }
        vmScope.launch {
            subscriptions.collect { items ->
                feed.onSubscriptionsChanged(items.map { it.artistTag })
            }
        }
        var epoch = siteSession.epoch.get()
        var initial = true
        vmScope.launch {
            siteSession.queryPolicy.collect { policy ->
                if (epoch != policy.epoch) {
                    epoch = policy.epoch
                    suggestionController.clear()
                    _observedPosts.value = emptyMap()
                    _sessionSeenPosts.value = emptySet()
                    feed.reset()
                    if (active && policy.safe != null) feed.refresh(keepContent = false)
                } else if (policy.safe != null) {
                    if (!initial) {
                        if (active) feed.refresh(keepContent = true)
                        else feed.markDirty(keepContent = true)
                    }
                } else if (!initial) {
                    feed.markDirty(keepContent = true)
                }
                initial = false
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

    fun toggleFavorite(post: Post) = siteSession.toggleFavorite(post)

    fun selectArtist(artistTag: String?) {
        val current = feed.state.value
        val normalizedNext = artistTag?.let { raw ->
            (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag
        }
        if (normalizedNext == current.selectedArtist) return
        val previousArtist = current.selectedArtist
        if (previousArtist != null && current.hasLoaded && !current.loading) {
            markArtistsRead(listOf(previousArtist))
        }
        feed.selectArtist(artistTag)
    }

    fun onLeave() {
        val current = feed.state.value
        val activeArtist = current.selectedArtist
        if (activeArtist != null && current.hasLoaded && !current.loading) {
            markArtistsRead(listOf(activeArtist))
        }
    }

    fun markPostOpened(post: Post) {
        val nextSeen = _sessionSeenPosts.updateAndGet { it + post.id }
        val updates = watermarksForOpenedPost(
            post = post,
            subscriptions = subscriptions.value,
            loadedPosts = _observedPosts.value.values.toList(),
            seenPostIds = nextSeen,
        )
        if (updates.isNotEmpty()) {
            vmScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
    }

    fun markAllRead() {
        val subs = subscriptions.value
        val updates = watermarksForArtistsRead(
            artists = subs.map { it.artistTag },
            subscriptions = subs,
            loadedPosts = _observedPosts.value.values.toList(),
        )
        _sessionSeenPosts.value = emptySet()
        if (updates.isNotEmpty()) {
            vmScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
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
        val byId = posts.associateBy { it.id }
        _observedPosts.update { current ->
            if (feedState.page == 1 && feedState.selectedArtist == null) byId else current + byId
        }
        val seeds = baselineSeedsForLoadedFeed(
            subscriptions = subscriptions.value,
            loadedPosts = posts,
            selectedArtist = feedState.selectedArtist,
        )
        if (seeds.isNotEmpty()) {
            vmScope.launch { subscriptionRepository.updateLastSeen(seeds) }
        }
    }

    private fun markArtistsRead(artists: Collection<String>) {
        val updates = watermarksForArtistsRead(
            artists = artists,
            subscriptions = subscriptions.value,
            loadedPosts = _observedPosts.value.values.toList(),
        )
        if (updates.isNotEmpty()) {
            vmScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
    }
}
