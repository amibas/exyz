package net.exyz.app.ui.gallery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
        ToggleButtonGroup(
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
            ToggleButtonGroup(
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
