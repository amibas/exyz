package net.exyz.app.ui.gallery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.theme.ExyzMotion

@Composable
internal fun DiscoveryFilters(
    sort: SortMode,
    period: RankingPeriod,
    selectSort: (SortMode) -> Unit,
    selectPeriod: (RankingPeriod) -> Unit,
) {
    Column {
        DiscoveryChoices(
            options = listOf(
                SortMode.NEWEST to stringResource(R.string.newest),
                SortMode.HOT to stringResource(R.string.hot),
                SortMode.TOP_SCORE to stringResource(R.string.ranking),
                SortMode.FAVORITES to stringResource(R.string.most_saved),
            ),
            selected = sort,
            onSelect = selectSort,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        AnimatedVisibility(
            visible = sort == SortMode.TOP_SCORE,
            enter = expandVertically(tween(180, easing = ExyzMotion.EmphasizedDecelerate), expandFrom = Alignment.Top) +
                fadeIn(tween(180, easing = ExyzMotion.EmphasizedDecelerate)),
            exit = shrinkVertically(tween(140, easing = ExyzMotion.EmphasizedAccelerate), shrinkTowards = Alignment.Top) +
                fadeOut(tween(140, easing = ExyzMotion.EmphasizedAccelerate)),
        ) {
            DiscoveryChoices(
                options = listOf(
                    RankingPeriod.DAY to stringResource(R.string.rank_day),
                    RankingPeriod.WEEK to stringResource(R.string.rank_week),
                    RankingPeriod.MONTH to stringResource(R.string.rank_month),
                    RankingPeriod.ALL_TIME to stringResource(R.string.rank_all_time),
                ),
                selected = period,
                onSelect = selectPeriod,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun <T> DiscoveryChoices(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier) {
        val style = MaterialTheme.typography.labelMedium
        val measurer = rememberTextMeasurer()
        val widest = options.maxOf { (_, label) -> measurer.measure(label, style, softWrap = false).size.width }
        // Reserve both 6 dp insets, the 18 dp check and its 8 dp gap for every selection.
        val groupWidth = maxWidth.coerceAtMost((options.size * 116).dp)
        val split = with(LocalDensity.current) {
            widest + 38.dp.roundToPx() > groupWidth.roundToPx() / options.size
        }
        val rows = if (split) options.chunked(2) else listOf(options)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in rows) {
                ToggleButtonGroup(row, selected, onSelect, maxGroupWidth = groupWidth, wrapLabels = true)
            }
        }
    }
}
