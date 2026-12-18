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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.BookmarkRepository
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.normalizeCornerRadiusScale
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.Post
import net.exyz.app.model.PopularPeriod
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val credentialStore = CredentialStore(application)
    private val settingsStore = SettingsRepository.get(application)
    private val initialSettings = settingsStore.settings.value
    private val _galleryDisplays = MutableStateFlow(
        GalleryDisplayState(initialSettings.galleryDisplay, initialSettings.galleryPageDisplays),
    )
    internal val galleryDisplays = _galleryDisplays.asStateFlow()
    private val bookmarkRepository = BookmarkRepository(application)
    private val gateway = GalleryGateway()
    internal val popular = PopularBoard(viewModelScope, gateway)

    private val credentials = AtomicReference(Credentials.ANONYMOUS)
    internal val comments = CommentThread(viewModelScope, credentials::get) { effectiveSafe() }
    private val sessionEpoch = AtomicLong(0)
    private val loginEpoch = AtomicLong(0)
    private val suggestionEpoch = AtomicLong(0)

    private var suggestionsJob: Job? = null

    private val favoritesPager = Paginator<Post>(viewModelScope) { it.id }
    private val _safeOnly = MutableStateFlow(initialSettings.safeOnly)
    internal val safeOnly = _safeOnly.asStateFlow()
    internal val discovery = createFeed(GalleryPage.BROWSE, queryRequired = false)
    internal val searchResults = createFeed(GalleryPage.SEARCH, queryRequired = true)
    private val _tagDisplay = MutableStateFlow(initialSettings.tagDisplay)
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

    internal fun setTagDisplay(display: TagDisplay) {
        _tagDisplay.value = display
        settingsStore.edit { it.copy(tagDisplay = display) }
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
        if (GalleryPage.FAVORITES in changed && credentials.get().isSignedIn &&
            preferences.state.value.value.id > 0L) {
            loadFavorites(reset = true)
        }
    }

    internal suspend fun tagCounts(tags: List<String>): Map<String, Long> {
        val missing = tags.filter { counts.get(it) == null }
        if (missing.isNotEmpty()) {
            try {
                gateway.tagCounts(missing).forEach { (tag, count) -> counts.put(tag, count) }
            } catch (_: java.io.IOException) {
                // Retain the cached subset offline.
            }
        }
        return buildMap { tags.forEach { tag -> counts.get(tag)?.let { put(tag, it) } } }
    }

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Post>>(emptyList())
    val bookmarks: StateFlow<List<Post>> = _bookmarks.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()
    private val _savedSearches = MutableStateFlow(initialSettings.savedSearches)
    internal val savedSearches = _savedSearches.asStateFlow()

    private val _account = MutableStateFlow(AccountUiState())
    val account: StateFlow<AccountUiState> = _account.asStateFlow()
    internal val preferences = PreferenceController(viewModelScope, PreferencesGateway(application), credentials::get) {
        _account.update { account -> account.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        if (credentials.get().isSignedIn) {
            refreshFeeds()
            loadFavorites(reset = true)
        }
    }

    private fun effectiveSafe(): Boolean = _safeOnly.value || preferences.state.value.value.safe

    private fun createFeed(page: GalleryPage, queryRequired: Boolean) = GalleryFeed(
        scope = viewModelScope,
        gateway = gateway,
        credentials = credentials::get,
        pageSize = { _galleryDisplays.value.forPage(page).pageSize },
        paginated = { _galleryDisplays.value.forPage(page).paginated },
        session = sessionEpoch::get,
        safeOnly = ::effectiveSafe,
        ready = { !credentials.get().isSignedIn || preferences.state.value.value.id > 0L },
        onLoaded = { posts -> syncBookmarkFavorites(posts.associate { it.id to it.favorited }) },
        queryRequired = queryRequired,
    )

    private fun refreshFeeds() {
        discovery.refresh()
        searchResults.refresh()
    }

    init {
        _recentSearches.value = initialSettings.recentSearches
        viewModelScope.launch { _bookmarks.value = bookmarkRepository.load() }
        val stored = credentialStore.load()
        if (stored != null && stored.isSignedIn) {
            credentials.set(stored)
            _account.value = AccountUiState(username = stored.username, signedIn = true)
        }
        if (stored != null && stored.isSignedIn) preferences.switchAccount() else discovery.refresh()
    }

    fun onQueryChange(text: String) {
        val prefix = currentTagToken(text)
        suggestionsJob?.cancel()
        val epoch = suggestionEpoch.incrementAndGet()
        val local = metatagSuggestions(prefix, effectiveSafe())
        _suggestions.value = local
        if (prefix.isEmpty() || ':' in prefix) return
        suggestionsJob = viewModelScope.launch {
            delay(SUGGEST_DEBOUNCE_MS)
            try {
                val tags = gateway.suggestions(prefix)
                if (epoch == suggestionEpoch.get()) {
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
        settingsStore.edit { it.copy(safeOnly = enabled) }
        _account.update { it.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        _safeOnly.value = enabled
        dismissSuggestions()
        refreshFeeds()
        if (_account.value.signedIn) loadFavorites(reset = true)
    }

    internal suspend fun loadDrawerAvatar() {
        val auth = credentials.get()
        if (!auth.isSignedIn || _account.value.avatarUrl != null) return
        val safe = effectiveSafe()
        val avatar = try {
            gateway.accountAvatar(auth, safe)
        } catch (_: java.io.IOException) {
            return // The drawer remains usable offline with the account initial.
        }
        if (credentials.get() === auth && safe == effectiveSafe()) {
            _account.update { it.copy(avatarUrl = avatar) }
        }
    }

    fun clearAccountError() {
        _account.update { if (it.error == null) it else it.copy(error = null) }
    }

    internal suspend fun artworkPool(id: Long) = gateway.pool(id, credentials.get())

    internal suspend fun artworkSuggestions(query: String): List<Post> {
        val auth = credentials.get()
        val safe = effectiveSafe()
        val tags = if (safe) "$query rating:s" else query
        val posts = gateway.search(tags, 1, GalleryDisplaySettings.DEFAULT_PAGE_SIZE, auth)
        return if (credentials.get() === auth && safe == effectiveSafe()) posts else emptyList()
    }

    internal suspend fun artworkDetails(id: Long): Post? {
        val auth = credentials.get()
        val safe = effectiveSafe()
        return try {
            val post = gateway.post(id, auth)
            if (credentials.get() === auth && safe == effectiveSafe() && (!safe || post.rating == "s")) post else null
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            null
        }
    }

    internal suspend fun restoreTagGroups(id: Long) {
        val auth = credentials.get()
        val fresh = try {
            gateway.post(id, auth)
        } catch (_: java.io.IOException) {
            return // Local tags remain searchable when the post is unavailable.
        }
        if (credentials.get() !== auth || (effectiveSafe() && fresh.rating != "s")) return
        updateBookmarks(_bookmarks.value.map {
            if (it.id != id) it else it.copy(
                tags = if (fresh.tagGroups.isEmpty()) it.tags else fresh.tags,
                tagGroups = fresh.tagGroups.ifEmpty { it.tagGroups },
                uploaderId = fresh.uploaderId,
                uploaderName = fresh.uploaderName,
                poolIds = fresh.poolIds,
                parentId = fresh.parentId,
                childIds = fresh.childIds,
                relationshipsKnown = fresh.relationshipsKnown,
            )
        })
    }

    fun toggleBookmark(post: Post) {
        val current = _bookmarks.value
        val next = if (current.any { it.id == post.id }) {
            current.filterNot { it.id == post.id }
        } else {
            listOf(post) + current
        }
        updateBookmarks(next)
    }

    fun removeRecentSearch(query: String) {
        val current = _recentSearches.value
        val next = current.filterNot { it == query }
        if (next.size == current.size) return
        _recentSearches.value = next
        settingsStore.edit { it.copy(recentSearches = next) }
    }

    fun clearRecentSearches() {
        if (_recentSearches.value.isEmpty()) return
        _recentSearches.value = emptyList()
        settingsStore.edit { it.copy(recentSearches = emptyList()) }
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
        settingsStore.edit { it.copy(savedSearches = queries) }
        _savedSearches.value = queries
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
                gateway.verify(username, key)
                if (attempt != loginEpoch.get()) return@launch
                val newCredentials = Credentials(username, key)
                credentialStore.save(newCredentials)
                sessionEpoch.incrementAndGet()
                credentials.set(newCredentials)
                comments.reset()
                popular.invalidate()
                _account.value = AccountUiState(username = username, signedIn = true)
                clearBookmarkedFavoriteFlags()
                preferences.switchAccount()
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
        sessionEpoch.incrementAndGet()
        credentials.set(Credentials.ANONYMOUS)
        comments.reset()
        popular.invalidate()
        credentialStore.clear()
        favoritesPager.invalidate()
        _account.value = AccountUiState()
        preferences.switchAccount()
        clearBookmarkedFavoriteFlags()
        refreshFeeds()
    }

    fun toggleFavorite(post: Post) {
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
        popular.load(period, effectiveSafe(), credentials.get())
    }

    private fun loadFavorites(reset: Boolean, step: Int = 1, targetPage: Int? = null) {
        val creds = credentials.get()
        if (!creds.isSignedIn) return
        val session = sessionEpoch.get()
        val safeOnly = effectiveSafe()
        val current = _account.value
        val page = when {
            reset -> 1
            targetPage != null -> targetPage
            else -> current.favoritesPage + step
        }
        val tags = buildString {
            append("fav:").append(creds.username)
            if (safeOnly) append(" rating:s")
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
                        if (acc.favorites.isNotEmpty()) acc.copy(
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
            fetch = { gateway.search(tags, page, limit, creds) },
            onSuccess = { loaded, endReached, wasReset ->
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else if (display.paginated && !wasReset && targetPage == null && step > 0 && loaded.isEmpty()) {
                        acc.copy(favoritesEndReached = true, favoritesLoadingMore = false)
                    } else acc.copy(
                        favorites = if (wasReset || display.paginated) loaded else favoritesPager.merge(acc.favorites, loaded),
                        favoritesPage = page,
                        favoritesEndReached = endReached,
                        favoritesLoading = false,
                        favoritesLoadingMore = false,
                    )
                }
                syncBookmarkFavorites(loaded.associate { it.id to true })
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
        val marks = _bookmarks.value
        if (marks.any { it.id == id && it.favorited != favorited }) {
            updateBookmarks(marks.map { if (it.id == id) it.copy(favorited = favorited) else it })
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
        if (changed) updateBookmarks(updated)
    }

    private fun clearBookmarkedFavoriteFlags() {
        val current = _bookmarks.value
        if (current.none { it.favorited }) return
        updateBookmarks(current.map { if (it.favorited) it.copy(favorited = false) else it })
    }

    private fun updateBookmarks(posts: List<Post>) {
        _bookmarks.value = posts
        viewModelScope.launch { bookmarkRepository.replaceAll(posts) }
    }

    private fun addRecentSearch(query: String) {
        val next = (listOf(query) + _recentSearches.value.filterNot {
            normalizeSearchQuery(it).equals(query, ignoreCase = true)
        })
            .take(MAX_RECENT_SEARCHES)
        _recentSearches.value = next
        settingsStore.edit { it.copy(recentSearches = next) }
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
