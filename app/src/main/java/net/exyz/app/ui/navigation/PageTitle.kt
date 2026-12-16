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
    Destination.Favorites -> R.string.hint_remote
    Destination.Account -> R.string.hint_settings
    Destination.Login -> R.string.hint_login
}

@Composable
internal fun PageTitle(title: String, hint: Int) {
    Column {
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Crossfade(hint, animationSpec = tween(140), label = "page explanation") {
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
