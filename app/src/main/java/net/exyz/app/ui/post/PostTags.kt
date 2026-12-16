package net.exyz.app.ui.post

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Post
import net.exyz.app.model.TagDisplay
import net.exyz.app.ui.account.TagDisplayDialog
import java.util.Locale

private val order = listOf("artist", "copyright", "character", "species", "general", "meta", "lore", "contributor", "invalid")

internal data class TagSection(val category: String, val tags: List<String>)

internal class PostTags(
    val sections: List<TagSection>,
    val expanded: MutableState<Boolean>,
    val folded: MutableState<List<String>>,
    val counts: Map<String, Long>,
)

@Composable
internal fun rememberPostTags(post: Post, display: TagDisplay, load: suspend (List<String>) -> Map<String, Long>): PostTags {
    val expanded = rememberSaveable(post.id, display.expanded) { mutableStateOf(display.expanded) }
    val folded = rememberSaveable(post.id) { mutableStateOf(emptyList<String>()) }
    val counts = remember(post.id) { mutableStateMapOf<String, Long>() }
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
    return PostTags(sections, expanded, folded, counts)
}

internal fun LazyListScope.postTags(
    state: PostTags,
    query: String,
    display: TagDisplay,
    update: (TagDisplay) -> Unit,
    search: (String) -> Unit,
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
        }
        if (settings) TagDisplayDialog(display, update) { settings = false }
    }
    if (!state.expanded.value) return
    for ((category, tags) in state.sections) {
        val grouped = display.grouped && category.isNotBlank()
        if (grouped) {
            val folded = category in state.folded.value
            item(key = "group:$category") {
                DetailCard(bottom = folded) {
                    FoldHeader(categoryLabel(category), tags.size, !folded, Modifier.fillMaxWidth()) {
                        state.folded.value = if (folded) state.folded.value - category else state.folded.value + category
                    }
                }
            }
            if (folded) continue
        }
        itemsIndexed(tags, contentType = { _, _ -> "tag" }) { index, tag ->
            val top = !grouped && index == 0 && category == state.sections.first().category
            val bottom = index == tags.lastIndex && (grouped || category == state.sections.last().category)
            DetailCard(top = top, bottom = bottom) {
                TagRow(tag, category, display, if (display.counts) state.counts[tag] else null, query, search)
            }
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
private fun TagRow(tag: String, category: String, display: TagDisplay, count: Long?, query: String, search: (String) -> Unit) {
    val uri = LocalUriHandler.current
    val name = tag.replace('_', ' ')
    val color = if (display.colors) categoryColor(category) else MaterialTheme.colorScheme.onSurface
    Row(Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(start = if (display.actions) 0.dp else 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (display.actions) {
            TagAction("?", stringResource(R.string.tag_wiki, name), color) {
                uri.openUri("https://e621.net/wiki_pages/show_or_new?title=${Uri.encode(tag)}")
            }
            TagAction("+", stringResource(R.string.tag_plus, name), color) { search(combine(query, tag, false)) }
            TagAction("−", stringResource(R.string.tag_minus, name), color) { search(combine(query, tag, true)) }
        }
        Row(Modifier.weight(1f).clickable { search(tag) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodyMedium)
            if (count != null) Text(compact(count), Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
