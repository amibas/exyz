package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.accountScope
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.Post
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure Navigation 3 entry-scoped [ViewModel] backing `Browse` and `Search(query)` destinations.
 * Reuses [GalleryFeed] and autonomously reacts to [SiteSession.favoriteOverrides],
 * [SiteSession.sessionEpoch], safe/`Blacklist` policy, and per-page display settings.
 */
internal class FeedViewModel(
    val siteSession: SiteSession,
    private val settingsRepository: SettingsRepository,
    private val gateway: GalleryGateway = siteSession.galleryGateway,
    val page: GalleryPage,
    private val queryRequired: Boolean = page == GalleryPage.SEARCH,
    private val suggestDebounceMs: Long = SUGGEST_DEBOUNCE_MS,
    initialActive: Boolean = true,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val vmScope: CoroutineScope = coroutineScope ?: viewModelScope
    private val site = siteSession.site
    private val suggestionEpoch = AtomicLong(0)
    private val recentLoadEpoch = AtomicLong(0)
    private val savedLoadEpoch = AtomicLong(0)
    private var suggestionsJob: Job? = null
    private var draft = ""
    private var active = initialActive
    private var dirty = false

    private fun currentDisplay() = GalleryDisplayState(
        settingsRepository.settings.value.galleryDisplay,
        settingsRepository.settings.value.galleryPageDisplays,
    ).forPage(page)

    private val feed = GalleryFeed(
        scope = vmScope,
        gateway = gateway,
        site = site,
        credentials = siteSession.credentials::get,
        pageSize = { currentDisplay().pageSize },
        paginated = { currentDisplay().paginated },
        session = siteSession.epoch::get,
        safeOnly = siteSession::isEffectiveSafe,
        ready = siteSession::isFilterPolicyReady,
        cacheVersion = siteSession.postCache::revocationVersion,
        onLoaded = { epoch, version, posts -> siteSession.cacheIfCurrent(epoch) { siteSession.postCache.putAll(posts, version) } },
        queryRequired = queryRequired,
    )

    val state: StateFlow<GalleryUiState> = combine(
        feed.state,
        siteSession.favoriteOverrides,
    ) { current, overrides ->
        val overlaid = current.posts.withFavoriteOverrides(overrides)
        if (overlaid === current.posts) current else current.copy(posts = overlaid)
    }.stateIn(vmScope, SharingStarted.Eagerly, feed.state.value)

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private val _savedSearches = MutableStateFlow<List<String>>(emptyList())
    val savedSearches: StateFlow<List<String>> = _savedSearches.asStateFlow()

    init {
        var epoch = siteSession.epoch.get()
        val savedVersion = siteSession.savedSearchesEpoch.value
        loadScopedSearches()
        vmScope.launch {
            siteSession.savedSearchesEpoch.collect { if (it != savedVersion) loadScopedSearches() }
        }
        vmScope.launch {
            var initial = true
            siteSession.queryPolicy.collect { policy ->
                if (epoch != policy.epoch) {
                    epoch = policy.epoch
                    dismissSuggestions()
                    resetSearchesForAccount()
                    feed.setQuery(draft)
                    dirty = true
                } else if (policy.safe != null) {
                    if (!initial) {
                        if (policy.safe) feed.retainSafe()
                        dirty = true
                    } else if (!queryRequired && feed.state.value.page == 0 && !feed.state.value.loading) {
                        dirty = true
                    }
                } else {
                    feed.cancelInFlight()
                    dirty = true
                }
                initial = false
                if (policy.safe != null) {
                    if (queryRequired && !feed.state.value.hasSearch) {
                        dirty = false
                    } else if (dirty && active) {
                        dirty = false
                        feed.refresh()
                    } else if (dirty && !active) {
                        feed.cancelInFlight()
                    }
                }
            }
        }
        vmScope.launch {
            settingsRepository.settings
                .map { GalleryDisplayState(it.galleryDisplay, it.galleryPageDisplays).forPage(page) }
                .map { it.pageSize to it.paginated }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    if (queryRequired && !feed.state.value.hasSearch) return@collect
                    dirty = true
                    if (active && siteSession.isFilterPolicyReady()) {
                        dirty = false
                        feed.refresh()
                    } else if (!active) {
                        feed.cancelInFlight()
                    }
                }
        }
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active && dirty && siteSession.isFilterPolicyReady()) {
            if (queryRequired && !feed.state.value.hasSearch) {
                dirty = false
                return
            }
            dirty = false
            feed.refresh()
        }
    }

    fun submit(query: String, filters: Map<String, String> = feed.state.value.filters) {
        val normalized = normalizeSearchQuery(query)
        if (normalized.isNotEmpty()) addRecentSearch(normalized)
        dismissSuggestions()
        draft = normalized
        feed.setQuery(normalized, filters)
        if (siteSession.isFilterPolicyReady()) {
            dirty = false
            feed.refresh()
        } else {
            dirty = feed.state.value.hasSearch
        }
    }

    fun refresh() {
        if (siteSession.isFilterPolicyReady()) {
            dirty = false
            feed.refresh()
        } else if (!queryRequired || feed.state.value.hasSearch) {
            dirty = true
        }
    }

    fun loadMore() = feed.loadMore()

    fun previousPage() = feed.previousPage()

    fun goToPage(target: Int) = feed.goToPage(target)

    fun setSort(sort: SortMode) {
        dirty = false
        feed.setSort(sort)
    }

    fun setRankingPeriod(period: RankingPeriod) {
        dirty = false
        feed.setRankingPeriod(period)
    }

    fun toggleFavorite(post: Post) = siteSession.toggleFavorite(post)

    fun onQueryChange(text: String) {
        draft = normalizeSearchQuery(text)
        if (!siteSession.isFilterPolicyReady()) {
            dismissSuggestions()
            feed.setQuery(draft)
            return
        }
        val prefix = currentTagToken(text)
        suggestionsJob?.cancel()
        val epoch = suggestionEpoch.incrementAndGet()
        val requestSession = siteSession.epoch.get()
        val local = metatagSuggestions(prefix, siteSession.isEffectiveSafe(), site)
        _suggestions.value = local
        if (prefix.isEmpty() || ':' in prefix) return
        suggestionsJob = vmScope.launch {
            try {
                delay(suggestDebounceMs)
                if (requestSession != siteSession.epoch.get()) return@launch
                val tags = gateway.suggestions(prefix)
                if (epoch == suggestionEpoch.get() && requestSession == siteSession.epoch.get()) {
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
        suggestionEpoch.incrementAndGet()
        suggestionsJob?.cancel()
        _suggestions.value = emptyList()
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

    fun saveSearch(query: String) {
        val normalized = normalizeSearchQuery(query)
        val current = _savedSearches.value
        if (normalized.isEmpty() || current.any { it.equals(normalized, ignoreCase = true) }) return
        updateSavedSearches(listOf(normalized) + current)
    }

    fun removeSavedSearch(query: String) {
        val current = _savedSearches.value
        val next = current.filterNot { it == query }
        if (next.size != current.size) updateSavedSearches(next)
    }

    private fun updateSavedSearches(queries: List<String>) {
        savedLoadEpoch.incrementAndGet()
        _savedSearches.value = queries
        persistSavedSearches(queries)
    }

    private fun addRecentSearch(query: String) {
        val next = (listOf(query) + _recentSearches.value.filterNot {
            normalizeSearchQuery(it).equals(query, ignoreCase = true)
        }).take(MAX_RECENT_SEARCHES)
        recentLoadEpoch.incrementAndGet()
        _recentSearches.value = next
        persistRecentSearches(next)
    }

    private fun resetSearchesForAccount() {
        _recentSearches.value = emptyList()
        _savedSearches.value = emptyList()
        loadScopedSearches()
    }

    private fun loadScopedSearches() {
        val account = siteSession.credentials.get().accountScope()
        val requestSession = siteSession.epoch.get()
        val requestRecentEpoch = recentLoadEpoch.incrementAndGet()
        val requestSavedEpoch = savedLoadEpoch.incrementAndGet()
        vmScope.launch {
            val recent = try {
                settingsRepository.recentSearches(site, account)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            val saved = try {
                settingsRepository.savedSearches(site, account)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            if (requestSession != siteSession.epoch.get()) return@launch
            if (requestRecentEpoch == recentLoadEpoch.get()) _recentSearches.value = recent
            if (requestSavedEpoch == savedLoadEpoch.get()) _savedSearches.value = saved
        }
    }

    private fun persistRecentSearches(queries: List<String>) {
        val requestSession = siteSession.epoch.get()
        val account = siteSession.credentials.get().accountScope()
        vmScope.launch {
            if (requestSession != siteSession.epoch.get()) return@launch
            try {
                settingsRepository.setRecentSearches(site, account, queries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Keep in-memory state if persistence fails.
            }
        }
    }

    private fun persistSavedSearches(queries: List<String>) {
        val requestSession = siteSession.epoch.get()
        val account = siteSession.credentials.get().accountScope()
        vmScope.launch {
            if (requestSession != siteSession.epoch.get()) return@launch
            try {
                settingsRepository.setSavedSearches(site, account, queries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Keep in-memory state if persistence fails.
            }
        }
    }

    private companion object {
        const val MAX_RECENT_SEARCHES = 20
        const val SUGGEST_DEBOUNCE_MS = 280L
    }
}
