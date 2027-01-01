package net.exyz.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt
import net.exyz.app.R
import net.exyz.app.ui.GalleryChrome
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.displayArtists
import net.exyz.app.model.Post
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.media.ArtworkImage
import net.exyz.app.ui.media.artworkThumbnail

private class PostAction(val modifier: Modifier, val open: () -> Unit)

@Composable
private fun rememberPostAction(
    id: Long, enabled: Boolean, focus: GalleryChrome?, restoreFocus: Boolean, open: () -> Unit,
): PostAction {
    if (focus == null) return PostAction(Modifier, open)
    val input = LocalInputModeManager.current
    val requester = remember(id) { FocusRequester() }
    var focused by remember(id) { mutableStateOf(false) }
    if (restoreFocus && enabled) {
        LaunchedEffect(id) {
            // Let the returning scene finish placing its card before requesting keyboard focus.
            withFrameNanos { }
            if (focus.keyboardPost != id) return@LaunchedEffect
            if (input.inputMode == InputMode.Keyboard && requester.requestFocus()) {
                // Keep the anchor policy active through the focus system's relocation request.
                withFrameNanos { }
            }
            if (focus.keyboardPost == id) focus.rememberKeyboardPost(null)
        }
    }
    return PostAction(Modifier.focusRequester(requester).onFocusChanged { focused = it.isFocused }) {
        val keyboard = focused && input.inputMode == InputMode.Keyboard
        open()
        focus.rememberKeyboardPost(id.takeIf { keyboard })
    }
}

@Composable
internal fun PostCard(
    post: Post,
    saved: Boolean,
    rank: Int?,
    display: GalleryDisplaySettings,
    previewSize: DpSize?,
    favoritePending: Boolean,
    showStats: Boolean,
    enabled: Boolean,
    open: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
    isNew: Boolean = false,
    chooseBookmarkFolder: (() -> Unit)? = null,
    moveBookmark: (() -> Unit)? = null,
    selection: Boolean? = null,
    onRemoveHistory: (() -> Unit)? = null,
    focus: GalleryChrome? = null,
    restoreFocus: Boolean = false,
) {
    val title = thumbnailTitle(post, display.titleMode)
    val action = rememberPostAction(post.id, enabled, focus, restoreFocus, open)
    val cardShape = MaterialTheme.shapes.large
    Card(
        modifier = action.modifier,
        onClick = action.open,
        enabled = enabled,
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cellWidth = maxWidth
            val compact = cellWidth < 164.dp
            val narrow = cellWidth < 116.dp
            val bookmarkPlacement = display.bookmarkPlacement.outsideSelection(selection)
            val favoritePlacement = display.favoritePlacement.outsideSelection(selection)
            val imagePairFits = cellWidth >= 120.dp
            val bottomAction = moveBookmark != null || onRemoveHistory != null
            val imageSpace = cellWidth >= 80.dp && (!bottomAction || cellWidth >= 172.dp)
            val bookmarkOnImage = bookmarkPlacement == ActionPlacement.IMAGE &&
                imageSpace && (favoritePlacement != ActionPlacement.IMAGE || imagePairFits)
            val favoriteOnImage = favoritePlacement == ActionPlacement.IMAGE &&
                imageSpace && (bookmarkPlacement != ActionPlacement.IMAGE || imagePairFits)
            val bookmarkInFooter = !bookmarkOnImage && bookmarkPlacement != ActionPlacement.HIDDEN
            val favoriteInFooter = !favoriteOnImage && favoritePlacement != ActionPlacement.HIDDEN
            val actionsInFooter = bookmarkInFooter || favoriteInFooter
            val footerPadding = 8.dp
            val footerWidth = cellWidth - footerPadding * 2
            val bottomPadding = when {
                !actionsInFooter -> 4.dp
                narrow -> 24.dp
                else -> with(LocalDensity.current) {
                    // A square as wide as the card bounds percentage corners even for short cards.
                    val size = Size(cellWidth.toPx(), cellWidth.toPx())
                    val radius = maxOf(cardShape.bottomStart.toPx(size, this), cardShape.bottomEnd.toPx(size, this))
                    // Fit the outer corner of the square target inside the arc, allowing for rounding.
                    val dx = (radius - footerPadding.roundToPx()).coerceAtLeast(0f)
                    val inset = radius - sqrt(radius * radius - dx * dx)
                    maxOf(4.dp, (inset + 1f).toDp())
                }
            }
            val bothActions = bookmarkInFooter && favoriteInFooter
            val scoreWidth = if (showStats) 16.dp + with(LocalDensity.current) { 16.sp.toDp() } else 0.dp
            val useActionsMenu = bothActions && footerWidth < ShortcutSize * 2 + 8.dp
            val actionsWidth = if (bothActions && !useActionsMenu) ShortcutSize * 2 + 8.dp else ShortcutSize
            val compactId = title?.takeIf {
                compact && !narrow && display.titleMode == ThumbnailTitleMode.ID && actionsInFooter && showStats
            }
            val compactHeader = if (compactId != null) {
                val measurer = rememberTextMeasurer()
                val typography = MaterialTheme.typography
                val titlePx = measurer.measure(compactId, typography.labelLarge, softWrap = false).size.width
                val scorePx = measurer.measure(post.score.toString(), typography.labelMedium, softWrap = false).size.width
                with(LocalDensity.current) {
                    val available = cellWidth.roundToPx() - 2 * footerPadding.roundToPx()
                    titlePx + 16.dp.roundToPx() + scorePx <= available
                }
            } else false
            val scoreOnOwnLine = showStats && actionsInFooter && !compactHeader &&
                (compactId != null || footerWidth - actionsWidth < scoreWidth)
            val frame = if (previewSize != null) Modifier.height(previewSize.height) else {
                val ratio = if (display.uniformImageHeight) 100f / display.imageHeightPercent
                else if (post.width > 0 && post.height > 0) (post.width.toFloat() / post.height).coerceIn(.56f, 1.65f)
                else 1f
                Modifier.aspectRatio(ratio)
            }
            val inlineTitle = title?.takeUnless { compact }
            val showArtist = display.showArtist && display.titleMode == ThumbnailTitleMode.ID
            val inlineArtist = showArtist && !compact && actionsInFooter && !scoreOnOwnLine &&
                footerWidth - actionsWidth >= 56.dp
            val hasMetadata = showArtist ||
                display.showUploader || display.showTags
            val hasFooter = title != null || showStats || actionsInFooter || hasMetadata

            Column {
                val minimumHeight = when {
                    bottomAction && (bookmarkOnImage || favoriteOnImage) -> 152.dp
                    bottomAction -> 80.dp
                    bookmarkOnImage || favoriteOnImage -> 72.dp
                    else -> 0.dp
                }
                Box(Modifier.fillMaxWidth().heightIn(min = minimumHeight).then(frame)
                    .background(MaterialTheme.colorScheme.surfaceVariant)) {
                    PostThumbnail(post, display.animateGifs)
                    ThumbnailBottomActions(post, moveBookmark, selection, open, onRemoveHistory)
                    val showFormat = !narrow && (post.video.isNotEmpty() || post.ext == "gif")
                    if (isNew || showFormat) {
                        Row(
                            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isNew) NewBadge(Modifier.testTag("post_new_badge_${post.id}"))
                            if (showFormat) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = MaterialTheme.shapes.small,
                                ) {
                                    Text(post.ext.uppercase(), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    if (rank != null) RankBadge(rank, Modifier.align(Alignment.BottomStart).padding(8.dp))
                    if (bookmarkOnImage || favoriteOnImage) {
                        Row(
                            Modifier.align(Alignment.TopEnd).padding(start = 8.dp, end = 8.dp, top = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Shortcuts(bookmarkOnImage, favoriteOnImage, saved, post.favorited,
                                favoritePending, true, enabled, bookmark, favorite, chooseBookmarkFolder)
                        }
                    }
                }
                if (hasFooter) Column(
                    Modifier.fillMaxWidth().padding(
                        horizontal = footerPadding,
                    ).padding(top = 4.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (compact && title != null) {
                        if (compactHeader) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CardTitle(title, Modifier.weight(1f))
                                Score(post.score)
                            }
                        } else CardTitle(title, Modifier.fillMaxWidth())
                    }
                    if (scoreOnOwnLine) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Score(post.score, Modifier.weight(1f))
                        }
                    }
                    if (inlineTitle != null || showStats || actionsInFooter) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (inlineTitle != null) CardTitle(inlineTitle, Modifier.weight(1f))
                                    if (showStats && !scoreOnOwnLine && !compactHeader) Score(post.score)
                                }
                                if (inlineArtist) {
                                    ThumbnailDetail(displayArtists(post.artists).joinToString(", "), 1, previewSize != null)
                                }
                            }
                            if (useActionsMenu) {
                                ThumbnailActionsMenu(saved, post.favorited, favoritePending, enabled, bookmark, favorite, chooseBookmarkFolder)
                            } else if (actionsInFooter) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Shortcuts(bookmarkInFooter, favoriteInFooter, saved, post.favorited,
                                        favoritePending, false, enabled, bookmark, favorite, chooseBookmarkFolder)
                                }
                            }
                        }
                    }
                    ThumbnailMetadata(post, display, tagLimit = 4, alignRows = previewSize != null,
                        showArtist = showArtist && !inlineArtist)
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
private fun NewBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            stringResource(R.string.subscriptions_new_badge),
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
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
    display: GalleryDisplaySettings,
    favoritePending: Boolean,
    showStats: Boolean,
    enabled: Boolean,
    open: () -> Unit,
    bookmark: () -> Unit,
    favorite: () -> Unit,
    isNew: Boolean = false,
    chooseBookmarkFolder: (() -> Unit)? = null,
    moveBookmark: (() -> Unit)? = null,
    selection: Boolean? = null,
    onRemoveHistory: (() -> Unit)? = null,
    focus: GalleryChrome? = null,
    restoreFocus: Boolean = false,
) {
    val title = thumbnailTitle(post, display.titleMode)
    val bookmarkPlacement = display.bookmarkPlacement.outsideSelection(selection)
    val favoritePlacement = display.favoritePlacement.outsideSelection(selection)
    val bookmarkOnImage = bookmarkPlacement == ActionPlacement.IMAGE && moveBookmark == null
    val favoriteOnImage = favoritePlacement == ActionPlacement.IMAGE && moveBookmark == null
    val action = rememberPostAction(post.id, enabled, focus, restoreFocus, open)
    Card(onClick = action.open, enabled = enabled, modifier = action.modifier.widthIn(max = 800.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(if (bookmarkOnImage && favoriteOnImage) 120.dp else 112.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                PostThumbnail(post, display.animateGifs)
                ThumbnailBottomActions(post, moveBookmark, selection, open, onRemoveHistory)
                if (isNew) NewBadge(Modifier.align(Alignment.TopStart).padding(6.dp).testTag("post_new_badge_${post.id}"))
                if (rank != null) RankBadge(rank, Modifier.align(Alignment.BottomStart).padding(6.dp))
                if (bookmarkOnImage || favoriteOnImage) {
                    Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Shortcuts(bookmarkOnImage, favoriteOnImage, saved, post.favorited,
                            favoritePending, true, enabled, bookmark, favorite, chooseBookmarkFolder)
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
                val showBookmarkTitle = bookmarkPlacement != ActionPlacement.HIDDEN && !bookmarkOnImage
                val showFavoriteTitle = favoritePlacement != ActionPlacement.HIDDEN && !favoriteOnImage
                if (showBookmarkTitle || showFavoriteTitle) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (showBookmarkTitle && showFavoriteTitle && maxWidth < 104.dp) {
                            ThumbnailActionsMenu(saved, post.favorited, favoritePending, enabled, bookmark, favorite, chooseBookmarkFolder)
                        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Shortcuts(showBookmarkTitle, showFavoriteTitle,
                                saved, post.favorited, favoritePending, false, enabled, bookmark, favorite, chooseBookmarkFolder)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRemoveButton(postId: Long, remove: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.padding(8.dp).size(ShortcutSize)
        .clickable(role = Role.Button, onClick = remove), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Close, stringResource(R.string.history_remove_entry, postId),
            Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(8.dp))
    }
}

@Composable
private fun ThumbnailMetadata(
    post: Post, display: GalleryDisplaySettings, tagLimit: Int, alignRows: Boolean = false,
    showArtist: Boolean = display.showArtist && display.titleMode == ThumbnailTitleMode.ID,
) {
    if (showArtist) {
        ThumbnailDetail(displayArtists(post.artists).joinToString(", "), 1, alignRows)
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
    ThumbnailTitleMode.ARTIST -> displayArtists(post.artists).joinToString(", ").ifBlank { "#${post.id}" }
    ThumbnailTitleMode.HIDDEN -> null
}

@Composable
private fun PostThumbnail(post: Post, animateGifs: Boolean) {
    val thumbnail = post.artworkThumbnail(animateGifs)
    ArtworkImage(
        urls = thumbnail.urls,
        id = post.id,
        modifier = Modifier.fillMaxSize(),
        scale = ContentScale.Crop,
        preview = thumbnail.preview,
        staticFrame = thumbnail.staticFrame,
    )
}

@Composable
private fun Score(score: Int, modifier: Modifier = Modifier) {
    Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
    Text(score.toString(), modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

private val ShortcutSize = 48.dp

private fun ActionPlacement.outsideSelection(selected: Boolean?): ActionPlacement =
    if (selected == null) this else ActionPlacement.HIDDEN

@Composable
private fun BoxScope.ThumbnailBottomActions(
    post: Post,
    move: (() -> Unit)?,
    selected: Boolean?,
    toggleSelection: () -> Unit,
    removeHistory: (() -> Unit)?,
) {
    val modifier = Modifier.align(Alignment.BottomEnd)
    if (selected != null) {
        val description = stringResource(R.string.post, post.id)
        Checkbox(
            checked = selected,
            onCheckedChange = { toggleSelection() },
            modifier = modifier.testTag("bookmark_select_${post.id}").semantics { contentDescription = description },
        )
    } else if (move != null) {
        Box(modifier.padding(start = 8.dp, end = 8.dp, bottom = 24.dp).size(ShortcutSize).testTag("bookmark_move_${post.id}")
            .clickable(role = Role.Button, onClick = move), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Edit, stringResource(R.string.bookmark_move_to_folder),
                Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(10.dp))
        }
    }
    if (removeHistory != null) HistoryRemoveButton(post.id, removeHistory, modifier)
}

@Composable
private fun ThumbnailActionsMenu(
    saved: Boolean,
    favorited: Boolean,
    pending: Boolean,
    enabled: Boolean,
    bookmark: () -> Unit,
    favorite: () -> Unit,
    chooseBookmarkFolder: (() -> Unit)?,
) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    Box {
        Box(Modifier.size(ShortcutSize).clickable(enabled = enabled, role = Role.Button) { expanded = true },
            contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.more_actions), Modifier.size(18.dp).rotate(90f))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (saved) R.string.unsave else R.string.save)) },
                enabled = enabled,
                onClick = { expanded = false; bookmark() },
            )
            if (chooseBookmarkFolder != null) DropdownMenuItem(
                text = { Text(stringResource(R.string.bookmark_choose_folder)) },
                enabled = enabled,
                onClick = { expanded = false; chooseBookmarkFolder() },
            )
            DropdownMenuItem(
                text = {
                    val action = stringResource(if (favorited) R.string.unfavorite else R.string.favorite)
                    Text(if (pending) stringResource(R.string.card_favorite_pending, action) else action)
                },
                enabled = enabled && !pending,
                onClick = { expanded = false; favorite() },
            )
        }
    }
}

@Composable
private fun Shortcuts(
    showBookmark: Boolean, showFavorite: Boolean, saved: Boolean, favorited: Boolean,
    pending: Boolean, onMedia: Boolean, enabled: Boolean, bookmark: () -> Unit, favorite: () -> Unit,
    chooseBookmarkFolder: (() -> Unit)?,
) {
    if (showBookmark) {
        IconActionToggle(saved, bookmark, SavedStarColor, onMedia = onMedia, enabled = enabled,
            visualSize = 26.dp, iconSize = 16.dp, touchSize = ShortcutSize, onLongClick = chooseBookmarkFolder,
            onLongClickLabel = stringResource(R.string.bookmark_choose_folder)) { checked, tint, modifier ->
            BookmarkIcon(checked, modifier, tint)
        }
    }
    if (showFavorite) {
        IconActionToggle(favorited, favorite, FavoriteHeartColor, pending = pending, onMedia = onMedia, enabled = enabled,
            visualSize = 26.dp, iconSize = 16.dp, touchSize = ShortcutSize) { checked, tint, modifier ->
            FavoriteIcon(checked, modifier, tint)
        }
    }
}
