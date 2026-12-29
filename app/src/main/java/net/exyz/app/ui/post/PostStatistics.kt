package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.VoteDirection
import net.exyz.app.state.VoteProblem
import net.exyz.app.state.VoteState

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PostStatistics(
    postId: Long,
    score: Int,
    favorites: Int,
    visible: Boolean,
    voting: Boolean,
    vote: VoteState,
    onVote: (VoteDirection) -> Unit,
    onRetry: () -> Unit,
) {
    if (!visible) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.score, if (voting) vote.score ?: score else score))
        if (voting) {
            val status = stringResource(when {
                vote.pending -> R.string.vote_pending
                vote.checking -> R.string.vote_checking
                vote.direction == VoteDirection.Up -> R.string.vote_up
                vote.direction == VoteDirection.Down -> R.string.vote_down
                vote.direction == VoteDirection.None -> R.string.vote_neutral
                else -> R.string.vote_unknown
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PostVoteButton(postId, VoteDirection.Up, vote, status, onVote)
                PostVoteButton(postId, VoteDirection.Down, vote, status, onVote)
            }
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium)
            if (vote.waiting && vote.problem != null) {
                Text(stringResource(R.string.vote_wait, 1 + (vote.problem.retryAfterMs - 1) / 1000), style = MaterialTheme.typography.labelMedium)
            }
            if (vote.direction == VoteDirection.Unknown && !vote.checking) {
                TextButton(onClick = onRetry, enabled = !vote.waiting) { Text(stringResource(R.string.vote_retry)) }
            }
        }
        Text(pluralStringResource(R.plurals.fav_count, favorites, favorites))
    }
}

@Composable
private fun PostVoteButton(
    postId: Long,
    direction: VoteDirection,
    vote: VoteState,
    status: String,
    onVote: (VoteDirection) -> Unit,
) {
    val up = direction == VoteDirection.Up
    val checked = vote.direction == direction
    val label = when {
        up && checked -> R.string.post_undo_upvote
        checked -> R.string.post_undo_downvote
        up -> R.string.post_upvote
        else -> R.string.post_downvote
    }
    FilledTonalIconToggleButton(
        checked = checked,
        onCheckedChange = { onVote(direction) },
        enabled = vote.enabled,
        modifier = Modifier.size(48.dp).semantics {
            selected = checked
            stateDescription = status
        },
    ) {
        Icon(if (up) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, stringResource(label, postId))
    }
}

@Composable
internal fun VoteSnackbar(problem: VoteProblem?, snacks: SnackbarHostState, login: () -> Unit) {
    if (problem == null) return
    val message = if (problem.retryAfterMs > 0) {
        stringResource(R.string.vote_wait, 1 + (problem.retryAfterMs - 1) / 1000)
    } else stringResource(problem.message)
    val action = if (problem.signIn) stringResource(R.string.sign_in) else null
    LaunchedEffect(problem.message, problem.signIn) {
        if (snacks.showSnackbar(message, action) == SnackbarResult.ActionPerformed) login()
    }
}
