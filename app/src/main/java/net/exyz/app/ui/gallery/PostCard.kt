package net.exyz.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.exyz.app.R
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.CardActions
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.Post
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.media.ArtworkImage

@Composable
internal fun PostCard(
    post: Post,
    saved: Boolean,
    rank: Int?,
    actions: CardActions,
    display: GalleryDisplaySettings,
    previewSize: DpSize?,
    favoritePending: Boolean,
    showStats: Boolean,
    open: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
) {
    val title = thumbnailTitle(post, display.titleMode)
    Card(
        onClick = open,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cellWidth = previewSize?.width ?: maxWidth
            val compact = cellWidth < 164.dp
            val narrow = cellWidth < 116.dp
            val bookmarkOnImage = !compact && actions.bookmark == ActionPlacement.IMAGE
            val favoriteOnImage = !compact && actions.favorite == ActionPlacement.IMAGE
            val bookmarkInFooter = !bookmarkOnImage && actions.bookmark != ActionPlacement.HIDDEN
            val favoriteInFooter = !favoriteOnImage && actions.favorite != ActionPlacement.HIDDEN
            val actionsInFooter = bookmarkInFooter || favoriteInFooter
            val footerPadding = when {
                narrow -> 4.dp
                compact -> 6.dp
                else -> 10.dp
            }
            val footerWidth = cellWidth - footerPadding * 2
            val bothActions = bookmarkInFooter && favoriteInFooter
            val scoreWidth = if (showStats) 16.dp + with(LocalDensity.current) { 16.sp.toDp() } else 0.dp
            val useActionsMenu = bothActions && footerWidth < ShortcutSize * 2 + scoreWidth
            val actionsWidth = if (bothActions && !useActionsMenu) ShortcutSize * 2 else ShortcutSize
            val scoreOnOwnLine = showStats && actionsInFooter && footerWidth - actionsWidth < scoreWidth
            val frame = if (previewSize != null) Modifier.height(previewSize.height) else {
                val ratio = if (display.uniformImageHeight) 100f / display.imageHeightPercent
                else if (post.width > 0 && post.height > 0) (post.width.toFloat() / post.height).coerceIn(.56f, 1.65f)
                else 1f
                Modifier.aspectRatio(ratio)
            }

            Column {
                Box(Modifier.fillMaxWidth().then(frame).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    PostThumbnail(post, display.animateGifs)
                    if (!narrow && (post.video.isNotEmpty() || post.ext == "gif")) {
                        Surface(
                            modifier = Modifier.padding(8.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(post.ext.uppercase(), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (rank != null) RankBadge(rank, Modifier.align(Alignment.BottomStart).padding(8.dp))
                    if (bookmarkOnImage || favoriteOnImage) {
                        Row(Modifier.align(Alignment.TopEnd)) {
                            Shortcuts(bookmarkOnImage, favoriteOnImage, saved, post.favorited,
                                favoritePending, true, bookmark, favorite)
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = footerPadding, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (compact && title != null) CardTitle(title)
                    if (scoreOnOwnLine) Row(verticalAlignment = Alignment.CenterVertically) { Score(post.score) }
                    val inlineTitle = title?.takeUnless { compact }
                    if (inlineTitle != null || showStats || actionsInFooter) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                if (inlineTitle != null) CardTitle(inlineTitle, Modifier.weight(1f))
                                if (showStats && !scoreOnOwnLine) Score(post.score)
                            }
                            if (useActionsMenu) {
                                ThumbnailActionsMenu(saved, post.favorited, favoritePending, bookmark, favorite)
                            } else if (actionsInFooter) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Shortcuts(bookmarkInFooter, favoriteInFooter, saved, post.favorited,
                                        favoritePending, false, bookmark, favorite)
                                }
                            }
                        }
                    }
                    ThumbnailMetadata(post, display, tagLimit = 4, alignRows = previewSize != null)
                }
            }
        }
    }
}

@Composable
private fun CardTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun RankBadge(rank: Int, modifier: Modifier) {
    val description = stringResource(R.string.rank_position, rank)
    Surface(
        modifier.clearAndSetSemantics { contentDescription = description },
        color = MaterialTheme.colorScheme.primary,
        shape = MaterialTheme.shapes.small,
    ) {
        Text("#$rank", Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            maxLines = 1, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun PostListRow(
    post: Post,
    saved: Boolean,
    rank: Int?,
    actions: CardActions,
    display: GalleryDisplaySettings,
    favoritePending: Boolean,
    showStats: Boolean,
    open: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
) {
    val title = thumbnailTitle(post, display.titleMode)
    val bookmarkOnImage = actions.bookmark == ActionPlacement.IMAGE
    val favoriteOnImage = actions.favorite == ActionPlacement.IMAGE
    Card(onClick = open, modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(112.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                PostThumbnail(post, display.animateGifs)
                if (rank != null) RankBadge(rank, Modifier.align(Alignment.BottomStart).padding(6.dp))
                if (bookmarkOnImage || favoriteOnImage) {
                    Row(Modifier.align(Alignment.TopEnd)) {
                        Shortcuts(bookmarkOnImage, favoriteOnImage, saved, post.favorited,
                            favoritePending, true, bookmark, favorite)
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (title != null || showStats) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (title != null) {
                        Text(title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                    }
                    if (showStats) Score(post.score)
                }
                ThumbnailMetadata(post, display, tagLimit = 10)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Shortcuts(actions.bookmark == ActionPlacement.TITLE, actions.favorite == ActionPlacement.TITLE,
                        saved, post.favorited, favoritePending, false, bookmark, favorite)
                }
            }
        }
    }
}

@Composable
private fun ThumbnailMetadata(post: Post, display: GalleryDisplaySettings, tagLimit: Int, alignRows: Boolean = false) {
    if (display.showArtist && display.titleMode == ThumbnailTitleMode.ID) {
        ThumbnailDetail(post.artists.joinToString(", "), 1, alignRows)
    }
    if (display.showUploader) ThumbnailDetail(post.uploaderName, 1, alignRows)
    if (display.showTags) ThumbnailDetail(post.tags.joinToString(", ", limit = tagLimit), 2, alignRows, emphasize = true)
}

@Composable
private fun ThumbnailDetail(text: String, lines: Int, alignRows: Boolean, emphasize: Boolean = false) {
    if (text.isBlank() && !alignRows) return
    Text(
        text,
        minLines = if (alignRows) lines else 1,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (emphasize) FontWeight.Medium else null,
        color = if (emphasize) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun thumbnailTitle(post: Post, mode: ThumbnailTitleMode): String? = when (mode) {
    ThumbnailTitleMode.ID -> "#${post.id}"
    ThumbnailTitleMode.ARTIST -> post.artists.joinToString(", ").ifBlank { "#${post.id}" }
    ThumbnailTitleMode.HIDDEN -> null
}

@Composable
private fun PostThumbnail(post: Post, animateGifs: Boolean) {
    val isGif = post.ext.equals("gif", ignoreCase = true)
    val thumbnail = post.preview.ifBlank { post.sample }.ifBlank { if (isGif) post.original else "" }
    val animate = isGif && animateGifs && post.original.isNotBlank()
    ArtworkImage(
        url = if (animate) post.original else thumbnail,
        id = post.id,
        modifier = Modifier.fillMaxSize(),
        scale = ContentScale.Crop,
        preview = thumbnail.takeIf { animate },
        staticFrame = isGif && !animateGifs,
    )
}

@Composable
private fun Score(score: Int) {
    Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
    Text(score.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

private val ShortcutSize = 36.dp

@Composable
private fun ThumbnailActionsMenu(
    saved: Boolean,
    favorited: Boolean,
    pending: Boolean,
    bookmark: () -> Unit,
    favorite: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton({ expanded = true }, Modifier.size(ShortcutSize)) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.more_actions), Modifier.size(18.dp).rotate(90f))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (saved) R.string.unsave else R.string.save)) },
                onClick = { expanded = false; bookmark() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (favorited) R.string.unfavorite else R.string.favorite)) },
                enabled = !pending,
                onClick = { expanded = false; favorite() },
            )
        }
    }
}

@Composable
private fun Shortcuts(
    showBookmark: Boolean, showFavorite: Boolean, saved: Boolean, favorited: Boolean,
    pending: Boolean, onMedia: Boolean, bookmark: () -> Unit, favorite: () -> Unit,
) {
    if (showBookmark) {
        IconActionToggle(saved, bookmark, SavedStarColor, onMedia = onMedia,
            visualSize = 26.dp, iconSize = 16.dp, touchSize = ShortcutSize) { checked, tint, modifier ->
            BookmarkIcon(checked, modifier, tint)
        }
    }
    if (showFavorite) {
        IconActionToggle(favorited, favorite, FavoriteHeartColor, pending = pending, onMedia = onMedia,
            visualSize = 26.dp, iconSize = 16.dp, touchSize = ShortcutSize) { checked, tint, modifier ->
            FavoriteIcon(checked, modifier, tint)
        }
    }
}
