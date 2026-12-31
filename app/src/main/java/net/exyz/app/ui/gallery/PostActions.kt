package net.exyz.app.ui.gallery

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import androidx.compose.ui.unit.dp
import net.exyz.app.R

internal val SavedStarColor = Color(0xFFFFD400)
internal val FavoriteHeartColor = Color(0xFFFF4D7D)

/** Only online favorites have an in-flight state. Local bookmarks remain available independently. */
@Composable
internal fun IconActionToggle(
    checked: Boolean,
    onCheckedChange: () -> Unit,
    activeColor: Color,
    modifier: Modifier = Modifier,
    pending: Boolean = false,
    onMedia: Boolean = false,
    visualSize: Dp = if (onMedia) 29.dp else 32.dp,
    iconSize: Dp = if (onMedia) 18.dp else 19.dp,
    touchSize: Dp = 48.dp,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    icon: @Composable (checked: Boolean, tint: Color, modifier: Modifier) -> Unit,
) {
    val scale = animateFloatAsState(
        if (checked) 1f else 0.87f,
        spring(dampingRatio = 0.72f),
        label = "action scale",
    )
    // Keep contrast from the first frame, including when switching on over a white image.
    val plated = onMedia || checked || pending || !enabled
    val background = if (plated) Color.Black.copy(alpha = 0.82f) else Color.Transparent
    val inactive = if (plated) Color.White else LocalContentColor.current
    val tint = if (checked) activeColor else inactive
    val content: @Composable () -> Unit = {
        Box(
            Modifier.size(visualSize).background(background, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (pending) {
                val action = favoriteActionLabel(checked)
                val processing = stringResource(R.string.post_action_pending)
                ExpressiveLoadingIndicator(
                    modifier = Modifier.size(iconSize).clearAndSetSemantics {
                        contentDescription = action
                        stateDescription = processing
                    },
                    color = Color.White,
                )
            } else {
                icon(
                    checked,
                    if (enabled) tint else tint.copy(alpha = 0.5f),
                    Modifier.size(iconSize).graphicsLayer { scaleX = scale.value; scaleY = scale.value },
                )
                if (!enabled) {
                    Icon(
                        Icons.Filled.Lock, null,
                        Modifier.align(Alignment.BottomEnd).size(12.dp).background(Color.Black, CircleShape),
                        tint = Color.White,
                    )
                }
            }
        }
    }
    if (onLongClick == null) {
        IconToggleButton(checked, { onCheckedChange() }, modifier.size(touchSize), enabled && !pending) {
            content()
        }
    } else {
        Box(
            modifier.size(touchSize)
                .combinedClickable(
                    enabled = enabled && !pending,
                    role = Role.Checkbox,
                    onClick = onCheckedChange,
                    onLongClick = onLongClick,
                    onLongClickLabel = onLongClickLabel,
                )
                .semantics { toggleableState = ToggleableState(checked) },
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

@Composable
internal fun BookmarkIcon(
    saved: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    description: String = stringResource(if (saved) R.string.unsave else R.string.save),
) {
    if (saved) {
        Icon(Icons.Filled.Star, description, modifier, tint)
    } else {
        Icon(painterResource(R.drawable.bookmark_outline), description, modifier, tint)
    }
}

@Composable
private fun favoriteActionLabel(favorited: Boolean) =
    stringResource(if (favorited) R.string.unfavorite else R.string.favorite)

@Composable
internal fun FavoriteIcon(favorited: Boolean, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(
        if (favorited) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
        favoriteActionLabel(favorited),
        modifier = modifier,
        tint = tint,
    )
}
