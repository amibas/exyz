package net.exyz.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.R
import net.exyz.app.model.PoolReadingPolicy
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.state.PreferenceState
import net.exyz.app.state.SiteSession
import net.exyz.app.ui.account.CachedFilterNotice
import net.exyz.app.ui.account.isActionableAccountError
import net.exyz.app.ui.account.retryWaitText
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun ReaderPreferenceGate(
    preferences: PreferenceState,
    retry: () -> Unit,
    offlineOnly: Boolean = false,
    login: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    when {
        preferences.filterReady -> content()
        preferences.loading -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        else -> Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(
                if (preferences.retryAfterMs > 0L) {
                    retryWaitText(preferences.retryAfterMs)
                } else {
                    stringResource(preferences.error ?: R.string.network_error)
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!offlineOnly) {
                Button(retry, enabled = preferences.retryAfterMs == 0L, shape = appFullShape()) {
                    Text(stringResource(R.string.retry))
                }
                if (preferences.error.isActionableAccountError() && login != null) {
                    OutlinedButton(login, shape = appFullShape()) { Text(stringResource(R.string.sign_in)) }
                }
            }
        }
    }
}

@Composable
internal fun cachedFilterNotice(prefState: PreferenceState, refresh: () -> Unit): (@Composable (Modifier) -> Unit)? {
    if (!prefState.isCachedFilter) return null
    return { modifier ->
        CachedFilterNotice(
            modifier = modifier,
            refreshing = prefState.loading,
            error = prefState.error,
            retryAfterMs = prefState.retryAfterMs,
            onRefresh = refresh,
        )
    }
}

@Composable
internal fun SiteSession.rememberPoolPolicy(): PoolReadingPolicy {
    val prefs by preferences.state.collectAsStateWithLifecycle()
    val localSafe by safeOnly.collectAsStateWithLifecycle()
    val revoked by postCache.revokedIds.collectAsStateWithLifecycle()
    val denied by poolCoordinator.deniedIds.collectAsStateWithLifecycle()
    return remember(prefs.filterPolicy, localSafe, revoked, denied) {
        prefs.poolReadingPolicy(localSafe, revoked, denied)
    }
}

@Composable
internal fun LibraryViewModel.savedPostIds(): Set<Long> {
    val posts by bookmarks.collectAsStateWithLifecycle()
    return remember(posts) { posts.mapTo(hashSetOf()) { it.id } }
}

@Composable
internal fun LibraryViewModel.savedPoolIds(): Set<Long> = bookmarkedPoolIds.collectAsStateWithLifecycle().value
