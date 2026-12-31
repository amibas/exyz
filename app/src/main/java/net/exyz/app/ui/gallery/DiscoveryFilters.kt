package net.exyz.app.ui.gallery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.theme.ExyzMotion
import net.exyz.app.ui.theme.appFullCorner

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
        val groupWidth = maxWidth.coerceAtMost((options.size * 116).dp)
        val density = LocalDensity.current
        val overlap = 1.dp
        val available = with(density) { groupWidth.roundToPx() }
        val overlapPx = with(density) { overlap.roundToPx() }
        val widths = with(density) {
            // Keep each segment stable across selection changes, including the check and its gap.
            val insets = 2 * 6.dp.roundToPx() + 18.dp.roundToPx() + 8.dp.roundToPx()
            options.associate { (value, label) ->
                val textWidth = measurer.measure(label, style, softWrap = false).size.width
                value to (textWidth + insets).coerceAtLeast(48.dp.roundToPx())
            }
        }
        fun required(row: List<Pair<T, String>>) =
            row.sumOf { (value, _) -> widths.getValue(value) } - (row.size - 1) * overlapPx
        val rows = if (required(options) <= available) listOf(options) else options.chunked(2)
        val colors = SegmentedButtonDefaults.colors()
        val shape = appFullCorner()
        Column(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (row in rows) {
                val extra = (available - required(row)) / row.size.toFloat()
                Row(
                    Modifier.widthIn(max = groupWidth).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(-overlap),
                ) {
                    row.forEachIndexed { index, (value, label) ->
                        val checked = selected == value
                        val weight = if (extra >= 0f) widths.getValue(value) + extra else 1f
                        Surface(
                            selected = checked,
                            onClick = { onSelect(value) },
                            modifier = Modifier.weight(weight).semantics { role = Role.RadioButton },
                            shape = SegmentedButtonDefaults.itemShape(index, row.size, shape),
                            color = if (checked) colors.activeContainerColor else colors.inactiveContainerColor,
                            contentColor = if (checked) colors.activeContentColor else colors.inactiveContentColor,
                            border = SegmentedButtonDefaults.borderStroke(
                                if (checked) colors.activeBorderColor else colors.inactiveBorderColor,
                            ),
                        ) {
                            // Measure the label in the space left by the check, with no intrinsic height cap.
                            Row(
                                Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            ) {
                                if (checked) {
                                    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                        SegmentedButtonDefaults.Icon(active = true)
                                    }
                                }
                                Text(
                                    label,
                                    Modifier.weight(1f),
                                    style = style,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
