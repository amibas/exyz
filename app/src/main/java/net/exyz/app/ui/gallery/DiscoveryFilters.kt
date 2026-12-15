package net.exyz.app.ui.gallery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoveryFilters(
    sort: SortMode,
    period: RankingPeriod,
    selectSort: (SortMode) -> Unit,
    selectPeriod: (RankingPeriod) -> Unit,
) {
    Column {
        PrimaryTabRow(selectedTabIndex = sort.ordinal) {
            for (option in SortMode.entries) {
                val label = when (option) {
                    SortMode.NEWEST -> R.string.newest
                    SortMode.HOT -> R.string.hot
                    SortMode.TOP_SCORE -> R.string.ranking
                    SortMode.FAVORITES -> R.string.most_saved
                }
                Tab(selected = sort == option, onClick = { selectSort(option) }, text = { Text(stringResource(label)) })
            }
        }
        AnimatedVisibility(
            visible = sort == SortMode.TOP_SCORE,
            enter = expandVertically(tween(160), expandFrom = Alignment.Top) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(120), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in RankingPeriod.entries) {
                    val label = when (option) {
                        RankingPeriod.DAY -> R.string.rank_day
                        RankingPeriod.WEEK -> R.string.rank_week
                        RankingPeriod.MONTH -> R.string.rank_month
                        RankingPeriod.ALL_TIME -> R.string.rank_all_time
                    }
                    FilterChip(
                        selected = period == option,
                        onClick = { selectPeriod(option) },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
        }
    }
}
