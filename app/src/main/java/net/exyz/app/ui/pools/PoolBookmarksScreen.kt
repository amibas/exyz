package net.exyz.app.ui.pools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.PoolBookmarkProgress
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.filteredCoverUrl
import net.exyz.app.model.readingStatus
import net.exyz.app.model.toPoolSummary
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.theme.appFullShape

@Composable
internal fun BookmarksSwitcher(pools: Boolean, select: (Boolean) -> Unit) {
    ToggleButtonGroup(
        options = listOf(false to stringResource(R.string.bookmarks_posts_tab), true to stringResource(R.string.pools)),
        selected = pools,
        onSelect = select,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
internal fun PoolBookmarksScreen(
    bookmarks: List<PoolBookmark>,
    progress: Map<Long, ReadingProgress>,
    coverFilterKey: String?,
    bottomPadding: PaddingValues,
    openingPool: Long?,
    onOpenPool: (PoolBookmark) -> Unit,
    onQuickRead: (PoolBookmark) -> Unit,
    recovery: Pair<Long, net.exyz.app.model.PoolReadingDecision>? = null,
    onOpenAlternative: (Long, Long) -> Unit = { _, _ -> },
) {
    if (bookmarks.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.pool_bookmarks_empty),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottomPadding.calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(bookmarks, key = { it.poolId }) { bookmark ->
            val summary = remember(bookmark) { bookmark.toPoolSummary() }
            val reading = bookmark.readingStatus(progress[bookmark.poolId])
            PoolCard(summary, bookmark.filteredCoverUrl(coverFilterKey), onOpenPool = { onOpenPool(bookmark) }) {
                val progressLabel = when (reading) {
                    PoolBookmarkProgress.NotStarted -> stringResource(R.string.pool_bookmarks_not_started)
                    PoolBookmarkProgress.Completed -> stringResource(R.string.pool_bookmarks_completed)
                    is PoolBookmarkProgress.InProgress -> stringResource(R.string.pool_bookmarks_progress, reading.page, reading.total)
                }
                Text(progressLabel, style = MaterialTheme.typography.labelLarge)
                val decision = recovery?.takeIf { it.first == bookmark.poolId }?.second
                val target = decision?.unresolvedTarget
                if (decision != null && target == null) {
                    Text(stringResource(R.string.artwork_connections_error))
                    TextButton(onClick = { onQuickRead(bookmark) }, enabled = openingPool == null) { Text(stringResource(R.string.retry)) }
                }
                if (target != null) {
                    val alternative = decision.alternative
                    val omitted = decision.decisionFor(target.postId)?.reason == net.exyz.app.model.PoolPageReason.OMITTED_IN_BATCH
                    PoolStartRecoveryCard(
                        message = stringResource(
                            if (omitted) R.string.pool_detail_target_inconclusive else R.string.pool_detail_target_failed,
                            target.slot + 1,
                        ),
                        retryEnabled = openingPool == null,
                        onRetry = { onQuickRead(bookmark) },
                        alternativeLabel = alternative?.let { stringResource(R.string.pool_detail_open_alternative, it.slot + 1) },
                        onOpenAlternative = alternative?.let { { onOpenAlternative(bookmark.poolId, it.postId) } },
                    )
                }
                Button(
                    onClick = { onQuickRead(bookmark) },
                    shape = appFullShape(),
                    enabled = openingPool == null,
                ) {
                    Text(stringResource(when {
                        openingPool == bookmark.poolId -> R.string.pool_bookmarks_opening
                        reading is PoolBookmarkProgress.InProgress -> R.string.pool_bookmarks_continue
                        else -> R.string.pool_detail_start_reading
                    }))
                }
            }
        }
    }
}
