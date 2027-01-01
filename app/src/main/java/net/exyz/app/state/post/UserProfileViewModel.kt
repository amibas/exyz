package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.model.UserProfile
import net.exyz.app.model.passesContentFilter

internal data class UserProfileState(
    val profile: UserProfile? = null,
    val avatarUrl: String? = null,
    val loading: Boolean = true,
    val error: Int? = null,
    val retryBlocked: Boolean = false,
    val retryAfterMs: Long = 0,
)

internal class UserProfileViewModel(
    private val session: SiteSession,
    private val userId: Long,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = coroutineScope ?: viewModelScope
    private var epoch = session.epoch.get()
    private val accountGeneration = session.accountGeneration
    private val header = MutableStateFlow(UserProfileState())
    private var request: Job? = null

    // An account switch can finish before the queued epoch collector clears the header.
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    val state = object : StateFlow<UserProfileState> {
        override val value get() = visibleHeader()
        override val replayCache get() = listOf(value)
        override suspend fun collect(collector: FlowCollector<UserProfileState>): Nothing {
            combine(header, session.safeOnly, session.preferences.state, session.postCache.revokedIds) { _, _, _, _ ->
                visibleHeader()
            }.distinctUntilChanged().collect(collector)
            error("Profile state flows never complete")
        }
    }

    private fun visibleHeader(): UserProfileState {
        if (accountGeneration != session.accountGeneration) return UserProfileState()
        val current = header.value
        val prefs = session.preferences.state.value
        val user = current.profile
        // Only a Post already available in this session can establish avatar visibility.
        val post = user?.avatarId?.let(session.postCache::get)
        if (user == null || post == null || post.site != session.site || !prefs.filterReady ||
            !post.preview.startsWith("https://")
        ) {
            return current
        }
        val rules = prefs.value.rules
        if (!post.passesContentFilter(prefs.effectiveSafe(session.safeOnly.value), rules, prefs.value.blockAuthors) ||
            (prefs.value.blockAuthors && rules.hidesAuthor(user.id, user.name))
        ) {
            return current
        }
        return current.copy(avatarUrl = post.preview)
    }

    init {
        scope.launch {
            session.sessionEpoch.collect {
                if (epoch != session.epoch.get()) {
                    request?.cancel()
                    header.value = UserProfileState()
                    if (accountGeneration == session.accountGeneration) {
                        epoch = session.epoch.get()
                        reload()
                    }
                }
            }
        }
        reload()
    }

    fun reload() {
        if (epoch != session.epoch.get() || header.value.retryBlocked || (header.value.loading && request?.isActive == true)) return
        if (!session.site.capabilities.userProfiles || userId <= 0) {
            header.value = UserProfileState(loading = false, error = R.string.user_profile_unavailable)
            return
        }
        // Session changes clear the header before reload. Never retain a derived avatar URL.
        header.value = UserProfileState(profile = header.value.profile)
        val requestEpoch = epoch
        request = scope.launch {
            try {
                val profile = session.galleryGateway.userProfile(userId, session.credentials.get()) {
                    requestEpoch == session.epoch.get()
                }
                session.cacheIfCurrent(requestEpoch) { header.value = UserProfileState(profile, loading = false) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                val wait = (failure as? BridgeException.Limited)?.waitMs ?: 0L
                val message = if (failure is BridgeException.NotFound) R.string.user_profile_unavailable else userMessage(failure)
                session.cacheIfCurrent(requestEpoch) {
                    header.value = UserProfileState(loading = false, error = message, retryBlocked = wait > 0, retryAfterMs = wait)
                }
                if (wait > 0) {
                    retryCountdown(wait) { remaining ->
                        session.cacheIfCurrent(requestEpoch) {
                            header.value = header.value.copy(retryBlocked = remaining > 0, retryAfterMs = remaining)
                        }
                    }
                }
            }
        }
    }
}
