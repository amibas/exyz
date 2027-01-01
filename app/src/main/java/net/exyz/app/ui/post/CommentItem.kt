package net.exyz.app.ui.post

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import net.exyz.app.R
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import net.exyz.app.model.VoteDirection
import net.exyz.app.state.VoteState
import net.exyz.app.ui.account.retryWaitText
import net.exyz.app.ui.media.LocalMediaCacheScope
import net.exyz.app.ui.media.scopedMedia
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun CommentItem(
    comment: Comment, site: Site, openProfile: (Long, String) -> Unit, quoteEnabled: Boolean, quote: ((Long) -> Unit)?,
    viewerId: Long? = null, vote: VoteState? = null, onVote: ((Long, VoteDirection) -> Unit)? = null,
    retryVote: ((Long) -> Unit)? = null,
    edit: ((Long) -> Unit)? = null, editEnabled: Boolean = true,
    hide: ((Long) -> Unit)? = null, hideEnabled: Boolean = true,
) {
    val author = comment.author.ifBlank { stringResource(R.string.comment_unknown_author) }
    val linked = !comment.hidden && site.capabilities.userProfiles && comment.authorId > 0
    val action = stringResource(R.string.user_profile_open, author)
    val link = if (linked) Modifier.clickable(onClickLabel = action) { openProfile(comment.authorId, comment.author) }
        else Modifier
    val scoreLabel = stringResource(R.string.comment_score, vote?.score ?: comment.score)
    val locale = LocalConfiguration.current.locales[0]
    val time = remember(comment.createdAt, locale) { formatCommentTime(comment.createdAt, locale) }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(48.dp).then(link).semantics { if (linked) contentDescription = action },
                contentAlignment = Alignment.Center,
            ) { CommentAvatar(avatarUrl = comment.avatarUrl.takeIf { site.capabilities.avatars }, author = author) }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.weight(1f).then(link).sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.CenterStart) {
                        Text(
                            author,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (linked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            scoreLabel,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                .clearAndSetSemantics { contentDescription = scoreLabel },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!comment.updatedAt.isNullOrBlank() && comment.updatedAt != comment.createdAt) {
                    Text(stringResource(R.string.comment_updated, formatCommentTime(comment.updatedAt, locale)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (site.capabilities.commentVoting && comment.canVote(viewerId) && vote != null && onVote != null && retryVote != null) {
                    CommentVoteControls(comment.id, comment.isSticky, vote, { onVote(comment.id, it) }, { retryVote(comment.id) })
                }
                Spacer(Modifier.height(6.dp))
                if (comment.hidden) {
                    HiddenCommentNotice()
                } else {
                    RichText(comment.body, site)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (quote != null && comment.canQuote) {
                            val label = stringResource(R.string.comment_quote_author, author)
                            TextButton(
                                onClick = { quote(comment.id) },
                                enabled = quoteEnabled,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = label },
                            ) {
                                Text(stringResource(R.string.comment_quote))
                            }
                        }
                        if (edit != null && site.capabilities.commentEditing && comment.id > 0 && comment.canEditOrHide(viewerId)) {
                            val label = stringResource(R.string.comment_edit_action, comment.id)
                            TextButton(
                                onClick = { edit(comment.id) }, enabled = editEnabled,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = label },
                            ) { Text(stringResource(R.string.comment_edit)) }
                        }
                        if (hide != null && comment.id > 0 && site.capabilities.commentHiding && comment.canEditOrHide(viewerId)) {
                            val label = stringResource(R.string.comment_hide_author, author)
                            TextButton(onClick = { hide(comment.id) }, enabled = hideEnabled,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = label }) {
                                Text(stringResource(R.string.comment_hide))
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(top = 14.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun CommentVoteControls(id: Long, undoOnly: Boolean, vote: VoteState, onVote: (VoteDirection) -> Unit, retry: () -> Unit) {
    val status = stringResource(when {
        vote.pending -> R.string.vote_pending
        vote.checking -> R.string.vote_checking
        vote.direction == VoteDirection.Up -> R.string.vote_up
        vote.direction == VoteDirection.Down -> R.string.vote_down
        vote.direction == VoteDirection.None -> R.string.vote_neutral
        else -> R.string.vote_unknown
    })
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (direction in listOf(VoteDirection.Up, VoteDirection.Down)) {
            val up = direction == VoteDirection.Up
            val checked = vote.direction == direction
            if (undoOnly && direction != vote.confirmed?.direction) continue
            val label = when {
                up && checked -> R.string.comment_undo_upvote
                checked -> R.string.comment_undo_downvote
                up -> R.string.comment_upvote
                else -> R.string.comment_downvote
            }
            FilledTonalIconToggleButton(checked = checked, onCheckedChange = { onVote(direction) }, enabled = vote.enabled,
                modifier = Modifier.size(48.dp).semantics { selected = checked; stateDescription = status }) {
                Icon(if (up) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, stringResource(label, id))
            }
        }
        if (vote.waiting && vote.problem != null) {
            Text(retryWaitText(vote.problem.retryAfterMs), style = MaterialTheme.typography.labelSmall)
        }
        if (vote.direction == VoteDirection.Unknown && !vote.checking) {
            TextButton(onClick = retry, enabled = !vote.waiting, modifier = Modifier.sizeIn(minHeight = 48.dp)) {
                Text(stringResource(R.string.vote_retry))
            }
        } else if (vote.pending || vote.checking) {
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun CommentAvatar(avatarUrl: String?, author: String, size: Dp = 40.dp) {
    val colors = MaterialTheme.colorScheme
    val slot = (author.hashCode() and Int.MAX_VALUE) % 3
    val container = when (slot) {
        0 -> colors.primaryContainer
        1 -> colors.secondaryContainer
        else -> colors.tertiaryContainer
    }
    val content = when (slot) {
        0 -> colors.onPrimaryContainer
        1 -> colors.onSecondaryContainer
        else -> colors.onTertiaryContainer
    }
    val initial = remember(author) {
        val trimmed = author.trim()
        val first = trimmed.firstOrNull { it.isLetterOrDigit() } ?: trimmed.firstOrNull()
        first?.uppercaseChar()?.toString() ?: "?"
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(container)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initial,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = content,
        )
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .scopedMedia(avatarUrl, LocalMediaCacheScope.current)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().clip(CircleShape),
            )
        }
    }
}

@Composable
private fun HiddenCommentNotice() {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            stringResource(R.string.comment_hidden),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
        )
    }
}

private val commentTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatCommentTime(createdAt: String, locale: Locale): String = try {
    val instant = try {
        OffsetDateTime.parse(createdAt).toInstant()
    } catch (ignored: DateTimeException) {
        Instant.parse(createdAt)
    }
    val formatter = if (locale.language == "zh") {
        DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", locale)
    } else {
        commentTimeFormatter.withLocale(locale)
    }
    formatter.withZone(ZoneId.systemDefault()).format(instant)
} catch (ignored: DateTimeException) {
    createdAt
}
