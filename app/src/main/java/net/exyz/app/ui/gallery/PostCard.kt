package net.exyz.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.CardActions
import net.exyz.app.model.Post
import net.exyz.app.ui.media.ArtworkImage

@Composable
internal fun PostCard(
    post: Post,
    saved: Boolean,
    rank: Int?,
    actions: CardActions,
    favoritePending: Boolean,
    showStats: Boolean,
    open: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
) {
    Card(
        onClick = open,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        val ratio = if (post.height > 0 && post.width > 0) post.width.toFloat() / post.height else 1f
        val bookmarkOnImage = actions.bookmark == ActionPlacement.IMAGE
        val favoriteOnImage = actions.favorite == ActionPlacement.IMAGE
        val bookmarkOnTitle = actions.bookmark == ActionPlacement.TITLE
        val favoriteOnTitle = actions.favorite == ActionPlacement.TITLE
        Box(Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(.56f, 1.65f))
            .background(MaterialTheme.colorScheme.surfaceVariant)) {
            ArtworkImage(post.preview.ifBlank { post.sample }, post.id, Modifier.fillMaxSize(), ContentScale.Crop)
            if (post.video.isNotEmpty() || post.ext == "gif") {
                Surface(
                    modifier = Modifier.padding(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(post.ext.uppercase(), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            if (rank != null) {
                val description = stringResource(R.string.rank_position, rank)
                Surface(
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .clearAndSetSemantics { contentDescription = description },
                    color = MaterialTheme.colorScheme.primary,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text("#$rank", Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            if (bookmarkOnImage || favoriteOnImage) {
                Row(Modifier.align(Alignment.TopEnd)) {
                    Shortcuts(bookmarkOnImage, favoriteOnImage, saved, post.favorited, favoritePending, true, bookmark, favorite)
                }
            }
        }
        val title = post.artists.firstOrNull() ?: "#${post.id}"
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (bookmarkOnTitle || favoriteOnTitle) {
                Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) { if (showStats) Score(post.score) }
                }
                Shortcuts(bookmarkOnTitle, favoriteOnTitle, saved, post.favorited, favoritePending, false, bookmark, favorite)
            } else {
                Text(title, Modifier.weight(1f).padding(vertical = 6.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                if (showStats) Score(post.score)
                Spacer(Modifier.width(8.dp))
            }
        }
    }
}

@Composable
private fun Score(score: Int) {
    Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
    Text(score.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Shortcuts(
    showBookmark: Boolean, showFavorite: Boolean, saved: Boolean, favorited: Boolean,
    pending: Boolean, onMedia: Boolean, bookmark: () -> Unit, favorite: () -> Unit,
) {
    if (showBookmark) {
        IconActionToggle(saved, bookmark, SavedStarColor, onMedia = onMedia) { checked, tint, modifier ->
            BookmarkIcon(checked, modifier, tint)
        }
    }
    if (showFavorite) {
        IconActionToggle(favorited, favorite, FavoriteHeartColor, pending = pending, onMedia = onMedia) { checked, tint, modifier ->
            FavoriteIcon(checked, modifier, tint)
        }
    }
}
