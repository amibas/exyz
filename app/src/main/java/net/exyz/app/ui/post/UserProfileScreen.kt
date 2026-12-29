package net.exyz.app.ui.post

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.state.UserProfileState
import net.exyz.app.ui.navigation.ProfileTab
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle

@Composable
internal fun ProfileLink(
    @StringRes label: Int,
    id: Long?,
    name: String?,
    openProfile: ((Long, String) -> Unit)?,
) {
    val display = name?.takeIf(String::isNotBlank) ?: id?.takeIf { it > 0 }?.let { "#$it" } ?: return
    val text = stringResource(label, display)
    if (id == null || id <= 0 || openProfile == null) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    } else {
        TextButton(onClick = { openProfile(id, display) }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Text(text)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun UserProfileScreen(
    state: UserProfileState,
    placeholder: String?,
    site: Site,
    back: () -> Unit,
    retry: () -> Unit,
    login: () -> Unit,
    uploads: @Composable () -> Unit = {},
    tab: ProfileTab = ProfileTab.UPLOADS,
    selectTab: (ProfileTab) -> Unit = {},
    favorites: @Composable () -> Unit = {},
) {
    Scaffold(topBar = {
        TopAppBar(
            title = {
                val title = placeholder?.takeIf { state.loading && it.isNotBlank() } ?: stringResource(R.string.user_profile)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            },
        )
    }) { padding ->
        val content = Modifier.fillMaxSize().padding(padding)
        val profile = state.profile
        when {
            state.loading -> Box(content, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            profile == null -> Column(
                content.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (state.retryAfterMs > 0) stringResource(R.string.vote_wait, 1 + (state.retryAfterMs - 1) / 1000)
                    else stringResource(state.error ?: R.string.user_profile_unavailable),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (state.error == R.string.auth_error) {
                    Button(onClick = login) { Text(stringResource(R.string.sign_in)) }
                }
                Button(onClick = retry, enabled = !state.retryBlocked) { Text(stringResource(R.string.retry)) }
            }
            else -> Column(content) {
                Column(
                    Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CommentAvatar(state.avatarUrl, profile.name, 64.dp)
                    Column {
                        Text(profile.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.user_profile_id, profile.id), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (profile.isBanned) Text(stringResource(R.string.user_profile_banned), color = MaterialTheme.colorScheme.error)
                val locale = LocalResources.current.configuration.locales[0]
                val joined = remember(profile.createdAt, locale) {
                    profile.createdAt?.let {
                        try {
                            LocalDate.parse(it.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                        } catch (_: DateTimeParseException) { null }
                    }
                }
                if (joined != null) Text(stringResource(R.string.user_profile_joined, joined))
                if (profile.uploadCount != null || profile.commentCount != null || profile.favoriteCount != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        profile.uploadCount?.let { Text(stringResource(R.string.user_profile_upload_count, it)) }
                        profile.commentCount?.let { Text(stringResource(R.string.user_profile_comment_count, it)) }
                        profile.favoriteCount?.let { Text(stringResource(R.string.user_profile_favorite_count, it)) }
                    }
                }
                if (profile.about.isNotBlank()) {
                    Text(stringResource(R.string.user_profile_about), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    RichText(profile.about, site)
                }
                if (profile.artInfo.isNotBlank()) {
                    Text(stringResource(R.string.user_profile_art_info), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    RichText(profile.artInfo, site)
                }
                }
                if (site.capabilities.publicFavorites) {
                    PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                        Tab(selected = tab == ProfileTab.UPLOADS, onClick = { selectTab(ProfileTab.UPLOADS) }, text = { Text(stringResource(R.string.user_profile_uploads)) })
                        Tab(selected = tab == ProfileTab.FAVORITES, onClick = { selectTab(ProfileTab.FAVORITES) }, text = { Text(stringResource(R.string.user_profile_public_favorites)) })
                    }
                } else {
                    Text(stringResource(R.string.user_profile_uploads), Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                }
                Box(Modifier.weight(1f)) { if (tab == ProfileTab.FAVORITES && site.capabilities.publicFavorites) favorites() else uploads() }
            }
        }
    }
}
