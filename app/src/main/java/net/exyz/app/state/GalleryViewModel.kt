package net.exyz.app.state

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.exyz.app.R
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.BackupRestoreResult
import net.exyz.app.data.BrowsingHistoryRecorder
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.DownloadKey
import net.exyz.app.data.DownloadPoolKey
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.Downloads
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.NotesCache
import net.exyz.app.data.OfflineNotesCoordinator
import net.exyz.app.data.OfflineNotesRefreshResult
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.OfflineNotesResolver
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.data.accountScope
import net.exyz.app.data.toArtworkPool
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.Blacklist
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.baselineSeedsForLoadedFeed
import net.exyz.app.model.validateArtistTag
import net.exyz.app.model.watermarksForArtistsRead
import net.exyz.app.model.watermarksForOpenedPost
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.Note
import net.exyz.app.model.PoolSummary
import net.exyz.app.model.PoolPageSettlement
import net.exyz.app.model.poolCoverFilterKey
import net.exyz.app.model.PopularPeriod
import net.exyz.app.model.Post
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.supportsNotes
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.normalizeCornerRadiusScale
import java.util.concurrent.atomic.AtomicLong

class GalleryViewModel(application: Application, val site: Site) : AndroidViewModel(application) {
    private val credentialStore = CredentialStore(application, site)
    private val settingsStore = SettingsRepository.get(application)
    private val initialSettings = settingsStore.settings.value
    private val _galleryDisplays = MutableStateFlow(
        GalleryDisplayState(initialSettings.galleryDisplay, initialSettings.galleryPageDisplays),
    )
    internal val galleryDisplays = _galleryDisplays.asStateFlow()
    private val libraryRepositories = SiteLibraryRepositories.get(application, site)
    private val bookmarkRepository = libraryRepositories.bookmarks
    private val subscriptionRepository = libraryRepositories.artistSubscriptions
    private val poolBookmarkRepository = libraryRepositories.poolBookmarks
    private val readingProgressRepository = libraryRepositories.readingProgress
    private val browsingHistoryRepository = libraryRepositories.browsingHistory
    private val browsingHistoryRecorder = BrowsingHistoryRecorder(
        browsingHistoryRepository,
        site,
    ) { settingsStore.settings.value.recordBrowsingHistory }
    internal val browsingHistory: StateFlow<List<BrowsingHistoryEntry>> = browsingHistoryRepository.history
    private val _historyFavoriteChanges = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    internal val historyFavoriteChanges = _historyFavoriteChanges.asStateFlow()
    internal val readingProgress: StateFlow<List<ReadingProgress>> = readingProgressRepository.progress
    internal val poolBookmarks = poolBookmarkRepository.bookmarks
    internal val bookmarkedPoolIds = poolBookmarkRepository.bookmarkedIds
    internal val bookmarkFolders = bookmarkRepository.folders
    internal val bookmarkFolderByPostId: StateFlow<Map<Long, String?>> = bookmarkRepository.folderByPostId
    val subscriptions: StateFlow<List<ArtistSubscription>> = subscriptionRepository.subscriptions
    val subscribedArtistTags: StateFlow<Set<String>> = subscriptionRepository.subscribedArtistTags
    private val _observedSubscriptionPosts = MutableStateFlow<Map<Long, Post>>(emptyMap())
    internal val observedSubscriptionPosts: StateFlow<Map<Long, Post>> = _observedSubscriptionPosts.asStateFlow()
    private val _sessionSeenSubscriptionPosts = MutableStateFlow<Set<Long>>(emptySet())
    internal val sessionSeenSubscriptionPosts: StateFlow<Set<Long>> = _sessionSeenSubscriptionPosts.asStateFlow()
    private val gateway = GalleryGateway(site)
    internal val notesCache = NotesCache()
    private val offlineNotesRepository = OfflineNotesRepository(
        RoomOfflineNotesStore(AppDatabase.get(application).offlineNoteDao()),
        site,
    )
    private val offlineNotesResolver = OfflineNotesResolver(
        repository = offlineNotesRepository,
        site = site,
        shouldPersist = { post ->
            val record = Downloads.records.value[Downloads.key(post)]
            record?.isCompletedImage == true && (
                settingsStore.settings.value.downloadPreferences.saveNotes ||
                    offlineNotesRepository.load(post.id) != null
            )
        },
    )
    private val offlineNotesCoordinator = OfflineNotesCoordinator(
        site = site,
        repository = offlineNotesRepository,
        scope = viewModelScope,
        loadNotes = { post -> artworkNotes(post) },
        loadPostMetadata = { postId -> artworkPostMetadata(postId) },
        records = { Downloads.records.value.values.filter { it.site == site.id } },
        updateRecordMetadata = { postId, metadata ->
            Downloads.updatePostMetadata(getApplication(), DownloadKey(site.id, postId), metadata)
        },
        saveNotesEnabled = { settingsStore.settings.value.downloadPreferences.saveNotes },
        cache = notesCache,
    )
    private val accountSession = GalleryAccountSession()
    private val credentials = accountSession.credentials
    private val sessionEpoch = accountSession.epoch
    private val loginEpoch = AtomicLong(0)
    private val suggestionEpoch = AtomicLong(0)
    private val recentLoadEpoch = AtomicLong(0)
    private val savedLoadEpoch = AtomicLong(0)
    private val commentGateway = CommentGateway(site)
    internal val comments = CommentThread(
        viewModelScope,
        commentGateway,
        credentials::get,
        { effectiveSafe() },
        sessionEpoch::get,
    )
    internal val popular = PopularBoard(viewModelScope, gateway, sessionEpoch::get)
    private val poolCovers = PoolCoverResolver { query ->
        sessionScoped { auth, current ->
            gateway.search(query, 1, PoolCoverResolver.BATCH_SIZE, auth, isCurrent = current)
        }.filter { it.site == site }
    }
    internal val pools = PoolBrowserController(
        viewModelScope,
        loadPools = { query, page, limit ->
            sessionScoped { auth, current ->
                gateway.pools(query, page, limit, auth, isCurrent = current)
            }
        },
        coverResolver = poolCovers,
        resolveBookmarkCovers = { loaded, safe, rules ->
            val before = poolBookmarks.value.associateBy { it.poolId }
            val covers = poolCovers.resolve(loaded, safe, rules)
            val filterKey = poolCoverFilterKey(safe, rules)
            for (pool in loaded) {
                val bookmark = before[pool.id] ?: continue
                val cover = covers[pool.id]
                poolBookmarkRepository.refresh(
                    pool, cover, filterKey.takeIf { cover != null },
                    updateCover = covers.containsKey(pool.id) && filterKey == currentPoolCoverFilter(),
                    expected = bookmark,
                )
            }
            covers
        },
    )

    private var suggestionsJob: Job? = null
    private val artistSuggestionController = ArtistSuggestionController(
        scope = viewModelScope,
        load = { prefix, current ->
            sessionScoped { auth, sessionCurrent ->
                if (!current()) {
                    emptyList()
                } else {
                    gateway.artistSuggestions(prefix, auth) { current() && sessionCurrent() }
                }
            }
        },
        subscribed = { subscribedArtistTags.value },
    )
    val artistSuggestions: StateFlow<List<String>> = artistSuggestionController.suggestions
    val artistSuggestionsLoading: StateFlow<Boolean> = artistSuggestionController.loading

    private val favoritesPager = Paginator<Post>(viewModelScope) { it.id }
    private val initialContent = initialSettings.contentFor(site)
    private val _safeOnly = MutableStateFlow(initialContent.safeOnly)
    internal val safeOnly = _safeOnly.asStateFlow()
    internal val discovery = createFeed(GalleryPage.BROWSE, queryRequired = false)
    internal val searchResults = createFeed(GalleryPage.SEARCH, queryRequired = true)
    private val _tagDisplay = MutableStateFlow(initialContent.tagDisplay)
    private val _mediaPreferences = MutableStateFlow(initialSettings.mediaPreferences)
    internal val mediaPreferences = _mediaPreferences.asStateFlow()
    internal val tagDisplay = _tagDisplay.asStateFlow()
    private val _cornerRadiusScale = MutableStateFlow(initialSettings.cornerRadiusScale)
    internal val cornerRadiusScale = _cornerRadiusScale.asStateFlow()
    private val counts = android.util.LruCache<String, Long>(1500)

    internal fun previewCornerRadiusScale(scale: Float) {
        _cornerRadiusScale.value = normalizeCornerRadiusScale(scale)
    }

    internal fun persistCornerRadiusScale() {
        val scale = _cornerRadiusScale.value
        settingsStore.edit { it.copy(cornerRadiusScale = scale) }
    }

    internal fun setMediaPreferences(preferences: MediaPreferences) {
        _mediaPreferences.value = preferences
        settingsStore.edit { it.copy(mediaPreferences = preferences) }
    }

    internal fun setShowNotes(enabled: Boolean) {
        settingsStore.setShowNotes(enabled)
    }

    internal fun setTagDisplay(display: TagDisplay) {
        _tagDisplay.value = display
        settingsStore.edit { settings -> settings.updateContent(site) { it.copy(tagDisplay = display) } }
    }

    internal fun setGlobalGalleryDisplay(display: GalleryDisplaySettings) {
        val previous = _galleryDisplays.value
        val next = previous.copy(global = display.normalized())
        commitGalleryDisplays(previous, next)
    }

    internal fun setGalleryPageUsesGlobal(page: GalleryPage, useGlobal: Boolean) {
        val previous = _galleryDisplays.value
        val current = previous.entry(page)
        val target = if (useGlobal) {
            current.copy(useGlobal = true)
        } else {
            current.copy(useGlobal = false, custom = current.custom ?: previous.forPage(page))
        }
        val next = previous.copy(pages = previous.pages.withPage(page, target))
        commitGalleryDisplays(previous, next)
    }

    internal fun setGalleryPageDisplay(page: GalleryPage, display: GalleryDisplaySettings) {
        val previous = _galleryDisplays.value
        val target = GalleryPageDisplay(useGlobal = false, custom = display.normalized())
        val next = previous.copy(pages = previous.pages.withPage(page, target))
        commitGalleryDisplays(previous, next)
    }

    internal fun saveGalleryPageDisplay(
        page: GalleryPage,
        global: GalleryDisplaySettings,
        entry: GalleryPageDisplay,
    ) {
        val normalizedGlobal = global.normalized()
        val normalizedEntry = entry.copy(custom = entry.custom?.normalized()).let {
            if (!it.useGlobal && it.custom == null) it.copy(custom = normalizedGlobal) else it
        }
        val previous = _galleryDisplays.value
        val next = previous.copy(
            global = normalizedGlobal,
            pages = previous.pages.withPage(page, normalizedEntry),
        )
        commitGalleryDisplays(previous, next)
    }

    private fun commitGalleryDisplays(previous: GalleryDisplayState, next: GalleryDisplayState) {
        if (previous == next) return
        _galleryDisplays.value = next
        settingsStore.edit {
            it.copy(
                galleryDisplay = next.global,
                galleryPageDisplays = next.pages,
            )
        }
        val changed = GalleryPage.entries.filter { page ->
            val before = previous.forPage(page)
            val after = next.forPage(page)
            before.pageSize != after.pageSize || before.paginated != after.paginated
        }
        if (GalleryPage.BROWSE in changed) discovery.refresh()
        if (GalleryPage.SEARCH in changed) searchResults.refresh()
        if (previous.forPage(GalleryPage.SUBSCRIPTIONS).pageSize !=
            next.forPage(GalleryPage.SUBSCRIPTIONS).pageSize
        ) {
            subscriptionsFeed.refresh(keepContent = true)
        }
        if (GalleryPage.FAVORITES in changed && credentials.get().isSignedIn &&
            preferences.state.value.ready) {
            loadFavorites(reset = true)
        }
    }

    internal suspend fun tagCounts(tags: List<String>): Map<String, Long> {
        val missing = tags.filter { counts.get(it) == null }
        if (missing.isNotEmpty()) {
            try {
                gateway.tagCounts(missing).forEach { (tag, count) -> counts.put(tag, count) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: java.io.IOException) {
                // Retain the cached subset offline.
            }
        }
        return buildMap { tags.forEach { tag -> counts.get(tag)?.let { put(tag, it) } } }
    }

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Post>>(emptyList())
    private var bookmarkEditsDuringLoad: LinkedHashMap<Long, Post?>? = linkedMapOf()
    val bookmarks: StateFlow<List<Post>> = _bookmarks.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()
    private val _savedSearches = MutableStateFlow<List<String>>(emptyList())
    internal val savedSearches = _savedSearches.asStateFlow()

    private val _favoriteFilter = MutableStateFlow(FavoriteFilter())
    internal val favoriteFilter = _favoriteFilter.asStateFlow()
    private val _account = accountSession.account
    val account: StateFlow<AccountUiState> = _account.asStateFlow()

    private val preferenceGateway = PreferencesGateway(application, site)
    internal val preferences = PreferenceController(
        scope = viewModelScope,
        fetch = preferenceGateway::fetch,
        savePreferences = preferenceGateway::save,
        credentials = credentials::get,
        session = sessionEpoch::get,
    ) {
        onPreferencesApplied()
    }

    internal val subscriptionsFeed = SubscriptionsFeed(
        scope = viewModelScope,
        site = site,
        searchPosts = { tags, page, limit ->
            sessionScoped { auth, current ->
                gateway.search(tags, page, limit, auth, isCurrent = current)
            }
        },
        pageSize = { _galleryDisplays.value.forPage(GalleryPage.SUBSCRIPTIONS).pageSize },
        safeOnly = ::effectiveSafe,
        ready = ::preferencesReady,
        autoLoad = false,
        onLoaded = ::onSubscriptionsPageLoaded,
    )

    private fun onSubscriptionsPageLoaded(posts: List<Post>) {
        syncBookmarkFavorites(posts.associate { it.id to it.favorited })
        val feedState = subscriptionsFeed.state.value
        val byId = posts.associateBy { it.id }
        _observedSubscriptionPosts.update { current ->
            if (feedState.page == 1 && feedState.selectedArtist == null) byId else current + byId
        }
        val seeds = baselineSeedsForLoadedFeed(
            subscriptions = subscriptions.value,
            loadedPosts = posts,
            selectedArtist = feedState.selectedArtist,
        )
        if (seeds.isNotEmpty()) {
            viewModelScope.launch { subscriptionRepository.updateLastSeen(seeds) }
        }
    }

    private fun onPreferencesApplied() {
        _account.update { account -> account.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        refreshFeeds()
        if (credentials.get().isSignedIn) loadFavorites(reset = true)
    }

    private fun effectiveSafe(): Boolean {
        val prefs = preferences.state.value
        return _safeOnly.value || prefs.value.safe || !prefs.ready
    }

    private fun preferencesReady(): Boolean = preferences.state.value.ready

    private fun createFeed(page: GalleryPage, queryRequired: Boolean) = GalleryFeed(
        scope = viewModelScope,
        gateway = gateway,
        site = site,
        credentials = credentials::get,
        pageSize = { _galleryDisplays.value.forPage(page).pageSize },
        paginated = { _galleryDisplays.value.forPage(page).paginated },
        session = sessionEpoch::get,
        safeOnly = ::effectiveSafe,
        ready = ::preferencesReady,
        onLoaded = { posts -> syncBookmarkFavorites(posts.associate { it.id to it.favorited }) },
        queryRequired = queryRequired,
    )

    private fun refreshFeeds() {
        discovery.refresh()
        searchResults.refresh()
        subscriptionsFeed.refresh()
    }

    init {
        viewModelScope.launch {
            val loaded = bookmarkRepository.load()
            val edits = bookmarkEditsDuringLoad ?: return@launch
            _bookmarks.value = if (edits.isEmpty()) loaded else {
                edits.values.toList().asReversed().filterNotNull() + loaded.filterNot { it.id in edits }
            }
            bookmarkEditsDuringLoad = null
        }
        viewModelScope.launch { browsingHistoryRepository.load() }
        viewModelScope.launch { readingProgressRepository.load() }
        viewModelScope.launch { poolBookmarkRepository.load() }
        viewModelScope.launch { subscriptionRepository.load() }
        viewModelScope.launch {
            subscriptions.collect { items ->
                subscriptionsFeed.onSubscriptionsChanged(items.map { it.artistTag })
            }
        }
        accountSession.switchAccount(credentialStore.load() ?: Credentials.ANONYMOUS, preferences, ::loadScopedSearches)
    }

    private fun loadScopedSearches() {
        val account = credentials.get().accountScope()
        val requestSession = sessionEpoch.get()
        val requestRecentEpoch = recentLoadEpoch.get()
        val requestSavedEpoch = savedLoadEpoch.get()
        viewModelScope.launch {
            val recent = try {
                settingsStore.recentSearches(site, account)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            val saved = try {
                settingsStore.savedSearches(site, account)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            if (requestSession != sessionEpoch.get()) return@launch
            if (requestRecentEpoch == recentLoadEpoch.get()) _recentSearches.value = recent
            if (requestSavedEpoch == savedLoadEpoch.get()) _savedSearches.value = saved
        }
    }

    private fun resetSearchesForAccount(restoredSearches: List<String> = emptyList()) {
        _favoriteFilter.value = FavoriteFilter()
        recentLoadEpoch.incrementAndGet()
        savedLoadEpoch.incrementAndGet()
        _recentSearches.value = emptyList()
        _savedSearches.value = restoredSearches
        loadScopedSearches()
    }

    private fun persistRecentSearches(queries: List<String>) {
        val requestSession = sessionEpoch.get()
        val account = credentials.get().accountScope()
        viewModelScope.launch {
            if (requestSession != sessionEpoch.get()) return@launch
            try {
                settingsStore.setRecentSearches(site, account, queries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Search history stays usable in memory if persistence fails.
            }
        }
    }

    private fun persistSavedSearches(queries: List<String>) {
        val requestSession = sessionEpoch.get()
        val account = credentials.get().accountScope()
        viewModelScope.launch {
            if (requestSession != sessionEpoch.get()) return@launch
            try {
                settingsStore.setSavedSearches(site, account, queries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Saved queries stay usable in memory if persistence fails.
            }
        }
    }

    fun onQueryChange(text: String) {
        val prefix = currentTagToken(text)
        suggestionsJob?.cancel()
        val epoch = suggestionEpoch.incrementAndGet()
        val requestSession = sessionEpoch.get()
        val local = metatagSuggestions(prefix, effectiveSafe(), site)
        _suggestions.value = local
        if (prefix.isEmpty() || ':' in prefix) return
        suggestionsJob = viewModelScope.launch {
            try {
                delay(SUGGEST_DEBOUNCE_MS)
                if (requestSession != sessionEpoch.get()) return@launch
                val tags = gateway.suggestions(prefix)
                if (epoch == suggestionEpoch.get() && requestSession == sessionEpoch.get()) {
                    _suggestions.value = if (local.isEmpty()) tags else local + tags.filterNot { it in local }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: java.io.IOException) {
                // Keep local completions when the tag endpoint is unavailable.
            } catch (_: org.json.JSONException) {
                // Keep local completions when the tag response cannot be read.
            }
        }
    }

    fun dismissSuggestions() {
        suggestionsJob?.cancel()
        suggestionEpoch.incrementAndGet()
        _suggestions.value = emptyList()
    }

    fun suggestArtists(prefix: String) = artistSuggestionController.suggest(prefix)

    fun clearArtistSuggestions() = artistSuggestionController.clear()

    internal fun snapshotSearch(): GalleryUiState = searchResults.snapshot()

    internal fun restoreSearch(state: GalleryUiState) {
        dismissSuggestions()
        searchResults.restore(state)
    }

    internal fun submitSearch(query: String) {
        val normalized = normalizeSearchQuery(query)
        dismissSuggestions()
        if (normalized.isNotEmpty()) addRecentSearch(normalized)
        searchResults.submit(normalized)
    }

    internal fun applySearchFilters(query: String, filters: Map<String, String>) {
        val normalized = normalizeSearchQuery(query)
        dismissSuggestions()
        if (normalized.isNotEmpty()) addRecentSearch(normalized)
        searchResults.submit(normalized, filters)
    }

    fun setSafeOnly(enabled: Boolean) {
        if (_safeOnly.value == enabled) return
        settingsStore.edit { settings -> settings.updateContent(site) { it.copy(safeOnly = enabled) } }
        _account.update { it.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        _safeOnly.value = enabled
        dismissSuggestions()
        refreshFeeds()
        if (_account.value.signedIn) loadFavorites(reset = true)
    }

    internal suspend fun loadDrawerAvatar() {
        if (!site.supportsAvatars) return
        val auth = credentials.get()
        if (!auth.isSignedIn || _account.value.avatarUrl != null) return
        val safe = effectiveSafe()
        val requestSession = sessionEpoch.get()
        val avatar = try {
            gateway.accountAvatar(auth, safe)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: java.io.IOException) {
            return // The drawer remains usable offline with the account initial.
        }
        if (requestSession == sessionEpoch.get() && credentials.get() === auth && safe == effectiveSafe()) {
            _account.update { if (it.signedIn) it.copy(avatarUrl = avatar) else it }
        }
    }

    fun clearAccountError() {
        _account.update { if (it.error == null) it else it.copy(error = null) }
    }

    internal suspend fun artworkPool(id: Long) = poolSummary(id).also(::refreshPoolBookmark).toArtworkPool()

    private suspend fun poolSummary(id: Long) =
        sessionScoped { auth, current -> gateway.poolSummary(id, auth, current) }

    internal suspend fun loadBookmarkedPool(id: Long): PoolSummary? = try {
        poolSummary(id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // The saved summary and any downloaded pages remain available offline.
    }

    internal fun togglePoolBookmark(pool: PoolSummary, coverUrl: String? = null, coverFilterKey: String? = null) {
        viewModelScope.launch {
            val selectedCover = coverUrl.takeIf { coverFilterKey == currentPoolCoverFilter() }
            val added = poolBookmarkRepository.toggle(pool, selectedCover, coverFilterKey.takeIf { selectedCover != null })
            if (added && selectedCover == null && pool.postIds.isNotEmpty()) refreshPoolBookmark(pool)
        }
    }

    private fun currentPoolCoverFilter(): String? {
        val prefs = preferences.state.value
        return if (prefs.ready) poolCoverFilterKey(effectiveSafe(), Blacklist(prefs.value.blocked)) else null
    }

    internal fun refreshPoolBookmark(pool: PoolSummary) {
        viewModelScope.launch {
            val bookmark = poolBookmarks.value.firstOrNull { it.poolId == pool.id } ?: return@launch
            val prefs = preferences.state.value
            val safe = effectiveSafe()
            val rules = Blacklist(prefs.value.blocked)
            val covers = if (prefs.ready) poolCovers.resolve(listOf(pool), safe, rules) else emptyMap()
            val cover = covers[pool.id]
            val filterKey = poolCoverFilterKey(safe, rules)
            poolBookmarkRepository.refresh(
                pool, cover, filterKey.takeIf { cover != null },
                updateCover = covers.containsKey(pool.id) && filterKey == currentPoolCoverFilter(),
                expected = bookmark,
            )
        }
    }

    internal suspend fun artworkNotes(post: Post): List<Note> {
        if (post.site != site || !post.supportsNotes) return emptyList()
        return sessionScoped { auth, current ->
            gateway.notes(post.id, auth, current)
        }
    }

    /** Live Notes for viewers, refreshing stored offline Notes when the Post is downloaded. */
    internal suspend fun artworkNotesForViewer(post: Post): List<Note> =
        offlineNotesResolver.loadLive(post) { artworkNotes(post) }

    /** Saved Room offline Notes for viewers, normalized to known Post dimensions. */
    internal suspend fun offlineNotesForPost(post: Post): List<Note>? =
        offlineNotesResolver.loadOffline(post)

    /** Raw stored offline Notes for a downloaded Post on this Site. */
    internal suspend fun storedOfflineNotes(postId: Long): List<Note>? =
        offlineNotesRepository.load(postId)?.notes

    internal fun scheduleOfflineNotes(posts: List<Post>) {
        offlineNotesCoordinator.scheduleDownload(posts)
    }

    internal suspend fun refreshOfflineNotes(record: DownloadRecord): OfflineNotesRefreshResult {
        if (record.site != site.id) return OfflineNotesRefreshResult(skipped = 1)
        return offlineNotesCoordinator.refreshSingle(record.postId)
    }

    internal suspend fun refreshOfflineNotesForPost(postId: Long): OfflineNotesRefreshResult =
        offlineNotesCoordinator.refreshSingle(postId)

    internal suspend fun refreshOfflinePoolNotes(pool: DownloadPoolKey): OfflineNotesRefreshResult {
        if (pool.site != site) return OfflineNotesRefreshResult(skipped = 1)
        return offlineNotesCoordinator.refreshPool(pool.poolId)
    }

    private suspend fun artworkPostMetadata(postId: Long): Post? = try {
        sessionScoped { auth, _ -> gateway.post(postId, auth) }.takeIf { it.site == site }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    internal suspend fun loadReadingProgress(poolId: Long): ReadingProgress? = readingProgressRepository.load(poolId)

    internal suspend fun poolPosts(query: String): List<Post> =
        sessionScoped { auth, current ->
            gateway.search(
                query,
                1,
                GalleryDisplaySettings.DEFAULT_PAGE_SIZE,
                auth,
                isCurrent = current,
            )
        }.filter { it.site == site }

    private suspend fun <T> sessionScoped(
        block: suspend (Credentials, () -> Boolean) -> T,
    ): T {
        val auth = credentials.get()
        val epoch = sessionEpoch.get()
        val current = { epoch == sessionEpoch.get() && credentials.get() === auth }
        val loaded = block(auth, current)
        if (!current()) throw CancellationException()
        return loaded
    }

    internal suspend fun artworkSuggestions(query: String): List<Post> {
        val safe = effectiveSafe()
        val tags = if (safe) "$query rating:s" else query
        return sessionScoped { auth, current ->
            val posts = gateway.search(tags, 1, GalleryDisplaySettings.DEFAULT_PAGE_SIZE, auth, isCurrent = current)
            if (safe != effectiveSafe()) throw CancellationException()
            posts.filter { it.site == site }
        }
    }

    internal suspend fun artworkDetails(id: Long): Post? {
        val auth = credentials.get()
        val safe = effectiveSafe()
        val requestSession = sessionEpoch.get()
        return try {
            val post = gateway.post(id, auth)
            if (requestSession == sessionEpoch.get() && credentials.get() === auth &&
                safe == effectiveSafe() && post.site == site && (!safe || post.rating == "s")
            ) {
                post
            } else {
                null
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
    }

    internal suspend fun restoreTagGroups(id: Long) {
        val auth = credentials.get()
        val requestSession = sessionEpoch.get()
        val fresh = try {
            gateway.post(id, auth)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: java.io.IOException) {
            return // Local tags remain searchable when the post is unavailable.
        }
        if (requestSession != sessionEpoch.get() || credentials.get() !== auth) return
        if (fresh.site != site || (effectiveSafe() && fresh.rating != "s")) return
        val existing = _bookmarks.value.firstOrNull { it.id == id } ?: return
        val updated = existing.copy(
            tags = if (fresh.tagGroups.isEmpty()) existing.tags else fresh.tags,
            tagGroups = fresh.tagGroups.ifEmpty { existing.tagGroups },
            uploaderId = fresh.uploaderId,
            uploaderName = fresh.uploaderName,
            poolIds = fresh.poolIds,
            parentId = fresh.parentId,
            childIds = fresh.childIds,
            relationshipsKnown = fresh.relationshipsKnown,
        )
        _bookmarks.value = _bookmarks.value.map { if (it.id == id) updated else it }
        bookmarkRepository.refreshBookmark(updated)
    }

    fun toggleBookmark(post: Post) {
        if (post.site != site) return
        val current = _bookmarks.value
        val saved = current.none { it.id == post.id }
        _bookmarks.value = if (saved) listOf(post) + current else current.filterNot { it.id == post.id }
        bookmarkEditsDuringLoad?.apply {
            remove(post.id)
            put(post.id, post.takeIf { saved })
        }
        bookmarkRepository.setBookmarked(post, saved)
    }

    internal suspend fun createBookmarkFolder(name: String) = bookmarkRepository.createFolder(name)

    internal suspend fun renameBookmarkFolder(folderId: String, name: String) =
        bookmarkRepository.renameFolder(folderId, name)

    internal suspend fun deleteBookmarkFolder(folderId: String) = bookmarkRepository.deleteFolder(folderId)

    internal suspend fun moveBookmarksToFolder(postIds: Set<Long>, folderId: String?) =
        bookmarkRepository.moveBookmarks(postIds, folderId)

    internal suspend fun assignBookmarkToFolder(post: Post, folderId: String?): Boolean {
        if (post.site != site) return false
        val saved = bookmarkRepository.bookmarkInFolder(post, folderId)
        if (saved) {
            val current = _bookmarks.value
            if (current.none { it.id == post.id }) {
                _bookmarks.value = listOf(post) + current
                bookmarkEditsDuringLoad?.apply { remove(post.id); put(post.id, post) }
            }
        }
        return saved
    }

    internal fun recordBrowsingHistory(post: Post) {
        viewModelScope.launch { browsingHistoryRecorder.postOpened(post) }
    }

    internal fun removeBrowsingHistory(postId: Long) {
        viewModelScope.launch { browsingHistoryRepository.remove(postId) }
    }

    internal fun clearBrowsingHistory() {
        viewModelScope.launch { browsingHistoryRepository.clear() }
    }

    internal fun setRecordBrowsingHistory(enabled: Boolean) {
        settingsStore.setRecordBrowsingHistory(enabled)
    }

    fun ensureSubscriptionsLoaded() = subscriptionsFeed.activate()

    fun selectSubscriptionArtist(artistTag: String?) {
        val current = subscriptionsFeed.state.value
        val normalizedNext = artistTag?.let { raw ->
            (validateArtistTag(raw) as? ArtistTagValidation.Valid)?.tag
        }
        if (normalizedNext == current.selectedArtist) return
        val previousArtist = current.selectedArtist
        if (previousArtist != null && current.hasLoaded && !current.loading) {
            markArtistsRead(listOf(previousArtist))
        }
        subscriptionsFeed.selectArtist(artistTag)
    }

    fun onLeaveSubscriptions() {
        val current = subscriptionsFeed.state.value
        val activeArtist = current.selectedArtist
        if (activeArtist != null && current.hasLoaded && !current.loading) {
            markArtistsRead(listOf(activeArtist))
        }
    }

    fun markSubscriptionPostOpened(post: Post) {
        val nextSeen = _sessionSeenSubscriptionPosts.updateAndGet { it + post.id }
        val updates = watermarksForOpenedPost(
            post = post,
            subscriptions = subscriptions.value,
            loadedPosts = _observedSubscriptionPosts.value.values.toList(),
            seenPostIds = nextSeen,
        )
        if (updates.isNotEmpty()) {
            viewModelScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
    }

    fun markAllSubscriptionsRead() {
        val subs = subscriptions.value
        val updates = watermarksForArtistsRead(
            artists = subs.map { it.artistTag },
            subscriptions = subs,
            loadedPosts = _observedSubscriptionPosts.value.values.toList(),
        )
        _sessionSeenSubscriptionPosts.value = emptySet()
        if (updates.isNotEmpty()) {
            viewModelScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
    }

    private fun markArtistsRead(artists: Collection<String>) {
        val updates = watermarksForArtistsRead(
            artists = artists,
            subscriptions = subscriptions.value,
            loadedPosts = _observedSubscriptionPosts.value.values.toList(),
        )
        if (updates.isNotEmpty()) {
            viewModelScope.launch { subscriptionRepository.updateLastSeen(updates) }
        }
    }

    fun subscribeArtist(tag: String) {
        viewModelScope.launch { subscriptionRepository.subscribe(tag) }
    }

    fun unsubscribeArtist(tag: String) {
        viewModelScope.launch { subscriptionRepository.unsubscribe(tag) }
    }

    fun toggleArtistSubscription(tag: String) {
        viewModelScope.launch { subscriptionRepository.toggle(tag) }
    }

    private val progressWrites = Mutex()

    internal fun recordPoolReadingProgress(poolId: Long, settlement: PoolPageSettlement) {
        viewModelScope.launch {
            progressWrites.withLock {
                readingProgressRepository.save(
                    poolId = poolId,
                    lastPostId = settlement.postId,
                    lastPageIndex = settlement.pageIndex,
                    totalPosts = settlement.totalPosts,
                    completed = settlement.completed,
                )
            }
        }
    }

    fun removeRecentSearch(query: String) {
        val current = _recentSearches.value
        val next = current.filterNot { it == query }
        if (next.size == current.size) return
        recentLoadEpoch.incrementAndGet()
        _recentSearches.value = next
        persistRecentSearches(next)
    }

    fun clearRecentSearches() {
        if (_recentSearches.value.isEmpty()) return
        recentLoadEpoch.incrementAndGet()
        _recentSearches.value = emptyList()
        persistRecentSearches(emptyList())
    }

    internal fun saveSearch(query: String) {
        val normalized = normalizeSearchQuery(query)
        val current = _savedSearches.value
        if (normalized.isEmpty() || current.any { it.equals(normalized, ignoreCase = true) }) return
        updateSavedSearches(listOf(normalized) + current)
    }

    internal fun removeSavedSearch(query: String) {
        val current = _savedSearches.value
        val next = current.filterNot { it == query }
        if (next.size != current.size) updateSavedSearches(next)
    }

    private fun updateSavedSearches(queries: List<String>) {
        savedLoadEpoch.incrementAndGet()
        _savedSearches.value = queries
        persistSavedSearches(queries)
    }

    fun login(rawUsername: String, rawKey: String) {
        val username = rawUsername.trim()
        val key = rawKey.trim()
        if (username.isEmpty() || key.isEmpty()) {
            _account.update { it.copy(error = R.string.missing_login) }
            return
        }
        val attempt = loginEpoch.incrementAndGet()
        _account.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                if (attempt != loginEpoch.get()) return@launch
                val identity = gateway.verify(username, key)
                if (attempt != loginEpoch.get()) return@launch
                val canonicalName = if (site == Site.E621) username else identity.name.ifBlank { username }
                val accountId = if (site == Site.E621) {
                    null
                } else {
                    identity.id.takeIf { it > 0L }?.toString()
                }
                val newCredentials = Credentials(canonicalName, key, accountId)
                credentialStore.save(newCredentials)
                if (attempt != loginEpoch.get()) return@launch
                activateAccount(newCredentials)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (attempt == loginEpoch.get()) {
                    _account.update { it.copy(busy = false, error = userMessage(e)) }
                }
            }
        }
    }

    fun logout() {
        loginEpoch.incrementAndGet()
        credentialStore.clear()
        activateAccount(Credentials.ANONYMOUS)
    }

    internal fun refreshAfterBackup(result: BackupRestoreResult) {
        val restored = result.sites.getValue(site)
        val auth = credentials.get()
        val restoredCredentials = restored.credentials
        val accountChanged = restoredCredentials != null && (auth.username != restoredCredentials.username ||
            auth.key != restoredCredentials.key || auth.accountId != restoredCredentials.accountId)
        bookmarkEditsDuringLoad = null
        val bookmarks = restored.bookmarks
        _bookmarks.value = if (accountChanged || _bookmarks.value.none { it.favorited }) bookmarks else {
            val favorites = _bookmarks.value.mapNotNullTo(HashSet()) { post -> if (post.favorited) post.id else null }
            bookmarks.map { post -> if (post.id in favorites) post.copy(favorited = true) else post }
        }
        val settings = result.settings
        if (settings != null) {
            _galleryDisplays.value = settings.galleryDisplays
            val content = settingsStore.settings.value.contentFor(site)
            _safeOnly.value = content.safeOnly
            _tagDisplay.value = content.tagDisplay
            _mediaPreferences.value = settings.media
            _cornerRadiusScale.value = settings.cornerRadiusScale
        }
        if (accountChanged && restoredCredentials != null) {
            loginEpoch.incrementAndGet()
            activateAccount(restoredCredentials, restored.savedSearches)
            return
        }
        savedLoadEpoch.incrementAndGet()
        _savedSearches.value = restored.savedSearches
        if (settings != null) {
            if (credentials.get().isSignedIn) {
                onPreferencesApplied()
                preferences.refresh()
            } else {
                preferences.restoreGuest(settings.guestPreferences[site] ?: SitePreferences())
            }
        }
    }

    private fun activateAccount(auth: Credentials, restoredSearches: List<String> = emptyList()) {
        accountSession.switchAccount(auth, preferences) {
            dismissSuggestions()
            clearArtistSuggestions()
            comments.reset()
            popular.invalidate()
            pools.resetForSite()
            subscriptionsFeed.reset()
            _observedSubscriptionPosts.value = emptyMap()
            _sessionSeenSubscriptionPosts.value = emptySet()
            favoritesPager.invalidate()
            clearBookmarkedFavoriteFlags()
            counts.evictAll()
            notesCache.clearAll()
            discovery.clearContent()
            searchResults.clearContent()
            resetSearchesForAccount(restoredSearches)
        }
    }

    fun toggleFavorite(post: Post) {
        if (post.site != site) return
        val creds = credentials.get()
        if (!_account.value.signedIn || !creds.isSignedIn) {
            _account.update { it.copy(error = R.string.sign_in_first) }
            return
        }
        val id = post.id
        if (id in _account.value.pendingFavoriteIds) return
        val target = !post.favorited
        val session = sessionEpoch.get()
        _account.update { it.copy(pendingFavoriteIds = it.pendingFavoriteIds + id, error = null) }
        viewModelScope.launch {
            try {
                val sent = gateway.setFavorite(id, target, creds) { session == sessionEpoch.get() }
                if (sent && session == sessionEpoch.get()) applyFavorite(post, target)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (session == sessionEpoch.get()) {
                    _account.update { it.copy(error = userMessage(e)) }
                }
            } finally {
                if (session == sessionEpoch.get()) {
                    _account.update { it.copy(pendingFavoriteIds = it.pendingFavoriteIds - id) }
                }
            }
        }
    }

    internal fun setFavoriteFilter(next: FavoriteFilter) {
        val previous = _favoriteFilter.value
        if (previous == next || !_account.value.signedIn) return
        _favoriteFilter.value = next
        loadFavorites(reset = true, changedFilter = true,
            debounce = previous.query != next.query && next.query.isNotBlank())
    }

    fun refreshFavorites() {
        if (!_account.value.signedIn) return
        loadFavorites(reset = true)
    }

    fun loadMoreFavorites() {
        val acc = _account.value
        if (!acc.signedIn || acc.favoritesLoading || acc.favoritesLoadingMore ||
            acc.favoritesEndReached || acc.favoritesPage <= 0
        ) {
            return
        }
        loadFavorites(reset = false)
    }

    internal fun previousFavoritesPage() {
        val acc = _account.value
        if (!_galleryDisplays.value.forPage(GalleryPage.FAVORITES).paginated || !acc.signedIn ||
            acc.favoritesLoading || acc.favoritesLoadingMore || acc.favoritesPage <= 1
        ) return
        loadFavorites(reset = false, step = -1)
    }

    internal fun goToFavoritesPage(target: Int) {
        val acc = _account.value
        if (!_galleryDisplays.value.forPage(GalleryPage.FAVORITES).paginated || !acc.signedIn ||
            acc.favoritesLoading || acc.favoritesLoadingMore || target < 1 || target == acc.favoritesPage
        ) return
        loadFavorites(reset = false, targetPage = target)
    }

    internal fun loadPopular(period: PopularPeriod) {
        if (!preferencesReady()) return
        popular.load(period, effectiveSafe(), credentials.get())
    }

    private fun loadFavorites(
        reset: Boolean,
        step: Int = 1,
        targetPage: Int? = null,
        changedFilter: Boolean = false,
        debounce: Boolean = false,
    ) {
        val creds = credentials.get()
        if (!creds.isSignedIn || !preferences.state.value.ready) return
        val session = sessionEpoch.get()
        val safeOnly = effectiveSafe()
        if (safeOnly && _favoriteFilter.value.rating.isNotEmpty()) {
            _favoriteFilter.value = _favoriteFilter.value.copy(rating = "")
        }
        val filter = _favoriteFilter.value
        val current = _account.value
        val page = when {
            reset -> 1
            targetPage != null -> targetPage
            else -> current.favoritesPage + step
        }
        val display = _galleryDisplays.value.forPage(GalleryPage.FAVORITES)
        val limit = display.pageSize
        favoritesPager.load(
            reset = reset,
            pageSize = limit,
            isCurrent = { session == sessionEpoch.get() },
            onStart = {
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else if (reset) {
                        if (!changedFilter && acc.favorites.isNotEmpty()) acc.copy(
                            favoritesLoading = true,
                            favoritesLoadingMore = false,
                            error = null,
                        ) else acc.copy(
                            favorites = emptyList(),
                            favoritesPage = 0,
                            favoritesEndReached = false,
                            favoritesLoading = true,
                            favoritesLoadingMore = false,
                            error = null,
                        )
                    } else acc.copy(favoritesLoadingMore = true, error = null)
                }
            },
            fetch = {
                if (debounce) delay(400L)
                if (session != sessionEpoch.get() || !preferences.state.value.ready) {
                    throw CancellationException()
                }
                if (filter.active) {
                    val tags = filter.searchTags(site, creds.username, creds.accountId, safeOnly)
                        ?: throw java.io.IOException("bad_request")
                    gateway.search(tags, page, limit, creds)
                } else gateway.favorites(page, limit, creds, safeOnly)
            },
            onSuccess = { loaded, endReached, wasReset ->
                val visible = if (safeOnly) loaded.filter { it.rating == "s" } else loaded
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else if (display.paginated && !wasReset && targetPage == null && step > 0 && loaded.isEmpty()) {
                        acc.copy(favoritesEndReached = true, favoritesLoadingMore = false)
                    } else acc.copy(
                        favorites = if (wasReset || display.paginated) visible else favoritesPager.merge(acc.favorites, visible),
                        favoritesPage = page,
                        favoritesEndReached = endReached,
                        favoritesLoading = false,
                        favoritesLoadingMore = false,
                    )
                }
                syncBookmarkFavorites(visible.associate { it.id to true })
            },
            onFailure = { e ->
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else acc.copy(
                        favoritesLoading = false,
                        favoritesLoadingMore = false,
                        error = userMessage(e),
                    )
                }
            },
        )
    }

    private fun applyFavorite(post: Post, favorited: Boolean) {
        val id = post.id
        popular.updateFavorite(id, favorited)
        discovery.updateFavorite(id, favorited)
        searchResults.updateFavorite(id, favorited)
        subscriptionsFeed.updateFavorite(id, favorited)
        if (browsingHistory.value.any { it.postId == id }) {
            _historyFavoriteChanges.update { it + (id to favorited) }
        }
        val marks = _bookmarks.value
        if (marks.any { it.id == id && it.favorited != favorited }) {
            _bookmarks.value = marks.map { if (it.id == id) it.copy(favorited = favorited) else it }
        }
        // Only the server knows whether a new favorite matches aliases and where it ranks.
        if (favorited && _favoriteFilter.value.active) {
            loadFavorites(reset = true)
            return
        }
        _account.update { acc ->
            if (!acc.signedIn) return@update acc
            if (favorited) {
                val safeOnly = effectiveSafe()
                val existing = acc.favorites.any { it.id == id }
                val next = when {
                    existing -> acc.favorites.map { if (it.id == id) it.copy(favorited = true) else it }
                    safeOnly && post.rating != "s" -> acc.favorites
                    else -> listOf(post.copy(favorited = true)) + acc.favorites
                }
                acc.copy(favorites = next)
            } else {
                acc.copy(favorites = acc.favorites.filterNot { it.id == id })
            }
        }
    }

    private fun syncBookmarkFavorites(flags: Map<Long, Boolean>) {
        if (flags.isEmpty()) return
        val marks = _bookmarks.value
        var changed = false
        val updated = marks.map { post ->
            val favorited = flags[post.id]
            if (favorited != null && favorited != post.favorited) {
                changed = true
                post.copy(favorited = favorited)
            } else {
                post
            }
        }
        if (changed) _bookmarks.value = updated
    }

    private fun clearBookmarkedFavoriteFlags() {
        _historyFavoriteChanges.value = emptyMap()
        val current = _bookmarks.value
        if (current.none { it.favorited }) return
        _bookmarks.value = current.map { if (it.favorited) it.copy(favorited = false) else it }
    }

    private fun addRecentSearch(query: String) {
        val next = (listOf(query) + _recentSearches.value.filterNot {
            normalizeSearchQuery(it).equals(query, ignoreCase = true)
        })
            .take(MAX_RECENT_SEARCHES)
        recentLoadEpoch.incrementAndGet()
        _recentSearches.value = next
        persistRecentSearches(next)
    }

    private companion object {
        const val MAX_RECENT_SEARCHES = 20
        const val SUGGEST_DEBOUNCE_MS = 280L
    }
}

private fun Map<GalleryPage, GalleryPageDisplay>.withPage(
    page: GalleryPage,
    entry: GalleryPageDisplay,
): Map<GalleryPage, GalleryPageDisplay> =
    if (entry == GalleryPageDisplay()) this - page else this + (page to entry)
