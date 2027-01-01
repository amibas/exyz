package net.exyz.app.ui.post

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.isEligibleArtistTag
import net.exyz.app.model.normalizeArtistTag
import net.exyz.app.ui.account.TagDisplayDialog
import net.exyz.app.ui.theme.ExyzMotion
import java.util.Locale

private val order = listOf("artist", "copyright", "character", "species", "general", "meta", "lore", "contributor", "invalid")
private const val TAG_PREVIEW_LIMIT = 12

internal data class TagSection(val category: String, val tags: List<String>)

internal class PostTags(
    val sections: List<TagSection>,
    val expanded: MutableState<Boolean>,
    val folded: MutableState<List<String>>,
    val revealed: MutableState<List<String>>,
    val counts: Map<String, Long>,
    val site: Site,
)

@Composable
internal fun rememberPostTags(post: Post, display: TagDisplay, load: suspend (List<String>) -> Map<String, Long>): PostTags {
    val expanded = rememberSaveable(post.site, post.id, display.expanded) { mutableStateOf(display.expanded) }
    val folded = rememberSaveable(post.site, post.id) { mutableStateOf(emptyList<String>()) }
    val revealed = rememberSaveable(post.site, post.id) { mutableStateOf(emptyList<String>()) }
    val counts = remember(post.site, post.id) { mutableStateMapOf<String, Long>() }
    val sections = remember(post.tags, post.tagGroups) {
        if (post.tagGroups.isEmpty()) listOf(TagSection("", post.tags))
        else {
            var offset = 0
            post.tagGroups.map { (key, size) ->
                val section = TagSection(key, post.tags.subList(offset, offset + size))
                offset += size
                section
            }.sortedBy { order.indexOf(it.category).let { rank -> if (rank < 0) order.size else rank } }
        }
    }
    if (expanded.value && display.counts) {
        LaunchedEffect(sections) {
            val tags = sections.flatMap { it.tags }.filterNot { counts.containsKey(it) }
            for (batch in tags.chunked(60)) counts.putAll(load(batch))
        }
    }
    return PostTags(sections, expanded, folded, revealed, counts, post.site)
}

internal fun LazyListScope.postTags(
    state: PostTags,
    query: String,
    display: TagDisplay,
    update: (TagDisplay) -> Unit,
    search: (String) -> Unit,
    subscribedArtists: Set<String> = emptySet(),
    onToggleArtistSubscription: (String) -> Unit = {},
) {
    val total = state.sections.sumOf { it.tags.size }
    if (total == 0) return
    item(key = "tags") {
        var settings by rememberSaveable { mutableStateOf(false) }
        DetailCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FoldHeader(stringResource(R.string.tags), total, state.expanded.value, Modifier.weight(1f)) {
                    state.expanded.value = !state.expanded.value
                }
                IconButton({ settings = true }) { Icon(Icons.Default.Settings, stringResource(R.string.tag_settings)) }
            }
            if (state.expanded.value && display.actions) {
                Text(stringResource(R.string.tag_long_press_hint),
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (settings) TagDisplayDialog(display, update) { settings = false }
    }
    if (!state.expanded.value) return
    for ((category, tags) in state.sections) {
        val grouped = display.grouped && category.isNotBlank()
        if (grouped) {
            val folded = category in state.folded.value
            item(key = "group:$category") {
                DetailCard {
                    FoldHeader(categoryLabel(category), tags.size, !folded, Modifier.fillMaxWidth()) {
                        state.folded.value = if (folded) state.folded.value - category else state.folded.value + category
                    }
                    if (!folded) {
                        TagSectionContent(
                            tags, category, state, display, query, search,
                            subscribedArtists, onToggleArtistSubscription,
                        )
                    }
                }
            }
        } else {
            item(key = "section:${category}") {
                DetailCard {
                    TagSectionContent(
                        tags, category, state, display, query, search,
                        subscribedArtists, onToggleArtistSubscription,
                    )
                }
            }
        }
    }
}

@Composable
private fun TagSectionContent(
    tags: List<String>,
    category: String,
    state: PostTags,
    display: TagDisplay,
    query: String,
    search: (String) -> Unit,
    subscribedArtists: Set<String>,
    onToggleArtistSubscription: (String) -> Unit,
) {
    val key = category.ifBlank { "" }
    val showAll = key in state.revealed.value
    AnimatedContent(
        targetState = showAll,
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = {
            val expanding = targetState
            (fadeIn(tween(220, easing = ExyzMotion.EmphasizedDecelerate)) togetherWith
                fadeOut(tween(160, easing = ExyzMotion.EmphasizedAccelerate))).using(
                SizeTransform(
                    clip = true,
                    sizeAnimationSpec = { _, _ ->
                        tween(
                            durationMillis = if (expanding) 340 else 260,
                            easing = if (expanding) ExyzMotion.EmphasizedDecelerate else ExyzMotion.EmphasizedAccelerate,
                        )
                    },
                ),
            )
        },
        label = "tag section",
    ) { expanded ->
        val visible = if (expanded) tags else tags.take(TAG_PREVIEW_LIMIT)
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(
                start = 12.dp,
                end = 12.dp,
                top = 8.dp,
                bottom = if (tags.size > TAG_PREVIEW_LIMIT) 2.dp else 14.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tag in visible) {
                TagChip(
                    tag, category, state.site, display, if (display.counts) state.counts[tag] else null, query, search,
                    subscribedArtists, onToggleArtistSubscription,
                )
            }
        }
    }
    if (tags.size > TAG_PREVIEW_LIMIT) {
        TextButton(
            onClick = {
                state.revealed.value = if (showAll) state.revealed.value - key else state.revealed.value + key
            },
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
        ) {
            Text(stringResource(
                if (showAll) R.string.tag_show_less else R.string.tag_show_more,
                tags.size - TAG_PREVIEW_LIMIT,
            ))
        }
    }
}

@Composable
private fun FoldHeader(label: String, size: Int, expanded: Boolean, modifier: Modifier, toggle: () -> Unit) {
    Row(modifier.clickable(onClick = toggle).heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(size.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            stringResource(if (expanded) R.string.tag_collapse else R.string.tag_expand))
    }
}

@Composable
private fun TagChip(
    tag: String,
    category: String,
    site: Site,
    display: TagDisplay,
    count: Long?,
    query: String,
    search: (String) -> Unit,
    subscribedArtists: Set<String>,
    onToggleArtistSubscription: (String) -> Unit,
) {
    val uri = LocalUriHandler.current
    val name = tag.replace('_', ' ')
    val categoryName = if (!display.grouped && category in order) categoryLabel(category) else null
    val color = if (display.colors) categoryColor(category) else MaterialTheme.colorScheme.onSurface
    var menuOpen by remember { mutableStateOf(false) }
    val eligibleArtist = category == "artist" && isEligibleArtistTag(tag)
    val artistSubscribed = eligibleArtist && normalizeArtistTag(tag) in subscribedArtists
    Box {
        Box(
            Modifier.clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .semantics {
                    if (categoryName != null) {
                        contentDescription = listOfNotNull(name, categoryName, count?.toString()).joinToString(", ")
                    }
                }
                .combinedClickable(
                    onClick = { search(tag) },
                    onLongClick = if (display.actions) ({ menuOpen = true }) else null,
                ),
        ) {
            Row(
                Modifier.heightIn(min = 36.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(name, color = color, style = MaterialTheme.typography.labelLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (count != null) Text(compact(count), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (display.actions) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TagAction("?", stringResource(R.string.tag_wiki, name), color) {
                        menuOpen = false
                        uri.openUri("${site.origin}/wiki_pages/show_or_new?title=${Uri.encode(tag)}")
                    }
                    TagAction("+", stringResource(R.string.tag_plus, name), color) {
                        menuOpen = false
                        search(combine(query, tag, false))
                    }
                    TagAction("−", stringResource(R.string.tag_minus, name), color) {
                        menuOpen = false
                        search(combine(query, tag, true))
                    }
                }
                if (eligibleArtist) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(
                                if (artistSubscribed) R.string.artist_unsubscribe else R.string.artist_subscribe_tag,
                            ))
                        },
                        onClick = {
                            menuOpen = false
                            onToggleArtistSubscription(tag)
                        },
                    )
                }
            }
        }
    }
}

private fun combine(query: String, tag: String, exclude: Boolean): String {
    val terms = query.split(Regex("\\s+")).filterNot { it.isBlank() || it.trimStart('-', '~').equals(tag, true) }
    return (terms + if (exclude) "-$tag" else tag).joinToString(" ")
}

private fun compact(count: Long): String {
    if (count < 1000) return count.toString()
    val (divisor, suffix) = if (count >= 1_000_000) 1_000_000.0 to "m" else 1000.0 to "k"
    return String.format(Locale.ROOT, "%.1f", count / divisor).removeSuffix(".0") + suffix
}

@Composable
private fun TagAction(symbol: String, description: String, color: Color, action: () -> Unit) {
    IconButton(action) {
        Text(symbol, Modifier.clearAndSetSemantics { contentDescription = description }, color = color,
            style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun categoryLabel(category: String): String = when (category) {
    "artist" -> stringResource(R.string.tag_artist)
    "copyright" -> stringResource(R.string.tag_copyright)
    "character" -> stringResource(R.string.tag_character)
    "species" -> stringResource(R.string.tag_species)
    "general" -> stringResource(R.string.tag_general)
    "meta" -> stringResource(R.string.tag_meta)
    "lore" -> stringResource(R.string.tag_lore)
    "invalid" -> stringResource(R.string.tag_invalid)
    "contributor" -> stringResource(R.string.tag_contributor)
    else -> category.replace('_', ' ')
}

@Composable
private fun categoryColor(category: String): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (category) {
        "artist" -> if (dark) Color(0xFFFFC742) else Color(0xFF845400)
        "copyright" -> if (dark) Color(0xFFFF84EE) else Color(0xFF9B167F)
        "character" -> if (dark) Color(0xFF75EB91) else Color(0xFF096933)
        "species" -> if (dark) Color(0xFFFF9866) else Color(0xFFA73800)
        "general" -> if (dark) Color(0xFFA9CFFD) else Color(0xFF255B90)
        "invalid" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
}
