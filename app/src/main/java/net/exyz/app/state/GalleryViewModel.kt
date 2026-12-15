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
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.LocalStore
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.model.CardActions
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.Post
import net.exyz.app.model.PopularPeriod
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val credentialStore = CredentialStore(application)
    private val localStore = LocalStore(application)
    private val gateway = GalleryGateway()
    internal val popular = PopularBoard(viewModelScope, gateway)

    private val credentials = AtomicReference(Credentials.ANONYMOUS)
    internal val comments = CommentThread(viewModelScope, credentials::get) { effectiveSafe() }
    private val sessionEpoch = AtomicLong(0)
    private val loginEpoch = AtomicLong(0)
    private val suggestionEpoch = AtomicLong(0)

    private var suggestionsJob: Job? = null

    private val feedPager = Paginator<Post>(viewModelScope, PAGE_SIZE) { it.id }
    private val favoritesPager = Paginator<Post>(viewModelScope, PAGE_SIZE) { it.id }

    private val _uiState = MutableStateFlow(GalleryUiState(safeOnly = localStore.loadSafeOnly()))
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()
    private val _cardActions = MutableStateFlow(localStore.loadCardActions())
    internal val cardActions = _cardActions.asStateFlow()
    private val _tagDisplay = MutableStateFlow(localStore.loadTagDisplay())
    private val _mediaPreferences = MutableStateFlow(localStore.loadMediaPreferences())
    internal val mediaPreferences = _mediaPreferences.asStateFlow()
    internal val tagDisplay = _tagDisplay.asStateFlow()
    private val counts = android.util.LruCache<String, Long>(1500)

    internal fun setMediaPreferences(preferences: MediaPreferences) {
        _mediaPreferences.value = preferences
        localStore.saveMediaPreferences(preferences)
    }

    internal fun setTagDisplay(display: TagDisplay) {
        _tagDisplay.value = display
        localStore.saveTagDisplay(display)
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

    internal fun setCardActions(value: CardActions) {
        localStore.saveCardActions(value)
        _cardActions.value = value
    }

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Post>>(emptyList())
    val bookmarks: StateFlow<List<Post>> = _bookmarks.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private val _account = MutableStateFlow(AccountUiState())
    val account: StateFlow<AccountUiState> = _account.asStateFlow()
    internal val preferences = PreferenceController(viewModelScope, PreferencesGateway(application), credentials::get) {
        _account.update { account -> account.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        if (credentials.get().isSignedIn) {
            startSearch(reset = true)
            loadFavorites(reset = true)
        }
    }

    private fun effectiveSafe(): Boolean = _uiState.value.safeOnly || preferences.state.value.value.safe

    init {
        _bookmarks.value = localStore.loadBookmarks()
        _recentSearches.value = localStore.loadRecentSearches()
        val stored = credentialStore.load()
        if (stored != null && stored.isSignedIn) {
            credentials.set(stored)
            _account.value = AccountUiState(username = stored.username, signedIn = true)
        }
        if (stored != null && stored.isSignedIn) preferences.switchAccount() else startSearch(reset = true)
    }

    fun onQueryChange(text: String) {
        _suggestions.value = emptyList()
        val prefix = currentTagPrefix(text)
        suggestionsJob?.cancel()
        val epoch = suggestionEpoch.incrementAndGet()
        if (prefix.isEmpty()) {
            _suggestions.value = emptyList()
            return
        }
        suggestionsJob = viewModelScope.launch {
            delay(SUGGEST_DEBOUNCE_MS)
            try {
                val tags = gateway.suggestions(prefix)
                if (epoch == suggestionEpoch.get()) {
                    _suggestions.value = tags
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (epoch == suggestionEpoch.get()) _suggestions.value = emptyList()
            }
        }
    }

    fun dismissSuggestions() {
        suggestionsJob?.cancel()
        suggestionEpoch.incrementAndGet()
        _suggestions.value = emptyList()
    }

    fun submitSearch(query: String = _uiState.value.query) {
        val trimmed = query.trim()
        _uiState.update { it.copy(query = query) }
        dismissSuggestions()
        if (trimmed.isNotEmpty()) addRecentSearch(trimmed)
        startSearch(reset = true)
    }

    fun refresh() {
        dismissSuggestions()
        startSearch(reset = true)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.loading || state.loadingMore || state.endReached || state.page <= 0) return
        startSearch(reset = false)
    }

    fun setSort(sort: SortMode) {
        if (_uiState.value.sort == sort) return
        _uiState.update { it.copy(sort = sort) }
        dismissSuggestions()
        startSearch(reset = true)
    }

    fun setRankingPeriod(period: RankingPeriod) {
        val state = _uiState.value
        if (state.sort != SortMode.TOP_SCORE || state.rankingPeriod == period) return
        _uiState.update { it.copy(rankingPeriod = period) }
        startSearch(reset = true)
    }

    fun setSafeOnly(enabled: Boolean) {
        if (_uiState.value.safeOnly == enabled) return
        localStore.saveSafeOnly(enabled)
        _account.update { it.copy(avatarUrl = null) }
        comments.reset()
        popular.invalidate()
        _uiState.update { it.copy(safeOnly = enabled) }
        dismissSuggestions()
        startSearch(reset = true)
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

    internal suspend fun restoreTagGroups(id: Long) {
        val fresh = try {
            gateway.post(id, credentials.get())
        } catch (_: java.io.IOException) {
            return // Local tags remain searchable when the post is unavailable.
        }
        if (fresh.tagGroups.isEmpty() || (_uiState.value.safeOnly && fresh.rating != "s")) return
        updateBookmarks(_bookmarks.value.map {
            if (it.id == id) it.copy(tags = fresh.tags, tagGroups = fresh.tagGroups,
                uploaderId = fresh.uploaderId, uploaderName = fresh.uploaderName) else it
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
        localStore.saveRecentSearches(next)
    }

    fun clearRecentSearches() {
        if (_recentSearches.value.isEmpty()) return
        _recentSearches.value = emptyList()
        localStore.saveRecentSearches(emptyList())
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
        startSearch(reset = true)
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

    internal fun loadPopular(period: PopularPeriod) {
        popular.load(period, effectiveSafe(), credentials.get())
    }

    private fun startSearch(reset: Boolean) {
        val state = _uiState.value
        val page = if (reset) 1 else state.page + 1
        val tags = buildSearchTags(state.query, effectiveSafe(), state.sort, state.rankingPeriod)
        val creds = credentials.get()
        val session = sessionEpoch.get()
        feedPager.load(
            reset = reset,
            isCurrent = { session == sessionEpoch.get() },
            onStart = {
                _uiState.update {
                    if (reset) {
                        it.copy(
                            posts = emptyList(),
                            page = 0,
                            endReached = false,
                            loading = true,
                            loadingMore = false,
                            error = null,
                        )
                    } else {
                        it.copy(loadingMore = true, error = null)
                    }
                }
            },
            fetch = { gateway.search(tags, page, creds) },
            onSuccess = { loaded, endReached, wasReset ->
                _uiState.update { current ->
                    if (wasReset) {
                        current.copy(
                            posts = loaded,
                            page = page,
                            endReached = endReached,
                            loading = false,
                            loadingMore = false,
                        )
                    } else {
                        current.copy(
                            posts = feedPager.merge(current.posts, loaded),
                            page = page,
                            endReached = endReached,
                            loadingMore = false,
                        )
                    }
                }
                syncBookmarkFavorites(loaded.associate { it.id to it.favorited })
            },
            onFailure = { e ->
                _uiState.update {
                    it.copy(loading = false, loadingMore = false, error = userMessage(e))
                }
            },
        )
    }

    private fun loadFavorites(reset: Boolean) {
        val creds = credentials.get()
        if (!creds.isSignedIn) return
        val session = sessionEpoch.get()
        val safeOnly = effectiveSafe()
        val current = _account.value
        val page = if (reset) 1 else current.favoritesPage + 1
        val tags = buildString {
            append("fav:").append(creds.username)
            if (safeOnly) append(" rating:s")
        }
        favoritesPager.load(
            reset = reset,
            isCurrent = { session == sessionEpoch.get() },
            onStart = {
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else if (reset) acc.copy(
                        favorites = emptyList(),
                        favoritesPage = 0,
                        favoritesEndReached = false,
                        favoritesLoading = true,
                        favoritesLoadingMore = false,
                        error = null,
                    ) else acc.copy(favoritesLoadingMore = true, error = null)
                }
            },
            fetch = { gateway.search(tags, page, creds) },
            onSuccess = { loaded, endReached, wasReset ->
                _account.update { acc ->
                    if (!acc.signedIn) acc
                    else if (wasReset) acc.copy(
                        favorites = loaded,
                        favoritesPage = page,
                        favoritesEndReached = endReached,
                        favoritesLoading = false,
                        favoritesLoadingMore = false,
                    ) else acc.copy(
                        favorites = favoritesPager.merge(acc.favorites, loaded),
                        favoritesPage = page,
                        favoritesEndReached = endReached,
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
        _uiState.update { state ->
            if (state.posts.none { it.id == id }) state
            else state.copy(posts = state.posts.map { if (it.id == id) it.copy(favorited = favorited) else it })
        }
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
        localStore.saveBookmarks(posts)
    }

    private fun addRecentSearch(query: String) {
        val next = (listOf(query) + _recentSearches.value.filterNot { it.equals(query, ignoreCase = true) })
            .take(MAX_RECENT_SEARCHES)
        _recentSearches.value = next
        localStore.saveRecentSearches(next)
    }

    private companion object {
        const val PAGE_SIZE = 40
        const val MAX_RECENT_SEARCHES = 20
        const val SUGGEST_DEBOUNCE_MS = 280L
    }
}
