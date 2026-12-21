package net.exyz.app.ui.navigation

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import net.exyz.app.R
import net.exyz.app.model.PopularScale
import net.exyz.app.state.SortMode
import net.exyz.app.ui.theme.ExyzMotion

internal fun Destination.hint(sort: SortMode, scale: PopularScale): Int = when (this) {
    Destination.Browse -> when (sort) {
        SortMode.NEWEST -> R.string.hint_latest
        SortMode.HOT -> R.string.hint_trending
        SortMode.TOP_SCORE -> R.string.hint_rank
        SortMode.FAVORITES -> R.string.hint_most_saved
    }
    Destination.Popular -> when (scale) {
        PopularScale.DAY -> R.string.hint_daily
        PopularScale.WEEK -> R.string.hint_weekly
        PopularScale.MONTH -> R.string.hint_monthly
    }
    Destination.Search -> R.string.hint
    Destination.Bookmarks -> R.string.hint_local
    Destination.History -> R.string.hint_history
    Destination.Favorites -> R.string.hint_remote
    Destination.Pools -> R.string.hint_pools
    Destination.Subscriptions -> R.string.hint_subscriptions
    Destination.Downloads -> R.string.hint_downloads
    Destination.Account -> R.string.hint_settings
    Destination.Login -> R.string.hint_login
}

@Composable
internal fun PageTitle(title: String, hint: Int) {
    Column {
        Crossfade(title, animationSpec = tween(200, easing = ExyzMotion.Emphasized), label = "page title") {
            Text(it, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Crossfade(hint, animationSpec = tween(160, easing = ExyzMotion.Emphasized), label = "page explanation") {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
