package net.exyz.app.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.data.BridgeException
import net.exyz.app.model.Blacklist
import net.exyz.app.model.UserProfile

internal data class UserProfileState(
    val profile: UserProfile? = null,
    val avatarUrl: String? = null,
    val loading: Boolean = true,
    val error: Int? = null,
    val retryBlocked: Boolean = false,
)

internal class UserProfileViewModel(
    private val session: SiteSession,
    private val userId: Long,
    coroutineScope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = coroutineScope ?: viewModelScope
    private val epoch = session.epoch.get()
    private val header = MutableStateFlow(UserProfileState())
    private var request: Job? = null

    val state = combine(header, session.safeOnly, session.preferences.state) { current, safe, prefs ->
        val user = current.profile
        // Only a Post already available in this session can establish avatar visibility.
        val post = user?.avatarId?.let(session.postCache::get)
        if (user == null || post == null || post.site != session.site || !prefs.ready ||
            ((safe || prefs.value.safe) && post.rating != "s") || !post.preview.startsWith("https://")
        ) return@combine current
        val rules = Blacklist(prefs.value.blocked)
        if (rules.hides(post) || (prefs.value.blockAuthors && rules.hidesAuthor(user.id, user.name))) current
        else current.copy(avatarUrl = post.preview)
    }.stateIn(scope, SharingStarted.Eagerly, header.value)

    init {
        scope.launch {
            session.sessionEpoch.collect {
                if (epoch != session.epoch.get()) {
                    request?.cancel()
                    header.value = UserProfileState()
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
        header.value = UserProfileState()
        request = scope.launch {
            try {
                val profile = session.galleryGateway.userProfile(userId, session.credentials.get()) {
                    epoch == session.epoch.get()
                }
                session.cacheIfCurrent(epoch) { header.value = UserProfileState(profile, loading = false) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                val wait = (failure as? BridgeException.Limited)?.retryAfterMs?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong() ?: 0L
                val message = if (failure is BridgeException.NotFound) R.string.user_profile_unavailable else userMessage(failure)
                session.cacheIfCurrent(epoch) {
                    header.value = UserProfileState(loading = false, error = message, retryBlocked = wait > 0)
                }
                if (wait > 0) {
                    delay(wait)
                    session.cacheIfCurrent(epoch) { header.value = header.value.copy(retryBlocked = false) }
                }
            }
        }
    }
}
