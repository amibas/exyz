package net.exyz.app.ui.post

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Site

@Composable
internal fun RichText(body: String, site: Site = Site.DEFAULT) {
    val link = MaterialTheme.colorScheme.primary
    val blocks = remember(body, link, site) { parseDText(body, link, site) }
    DTextBlocks(blocks, MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun DTextBlocks(
    blocks: List<DTextBlock>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is DTextBlock.Paragraph -> Text(
                    block.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = color,
                )
                is DTextBlock.Quote -> QuoteBlock(block)
                is DTextBlock.Section -> SectionBlock(block)
            }
        }
    }
}

@Composable
private fun QuoteBlock(block: DTextBlock.Quote) {
    val surface = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = surface.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(surface.primary.copy(alpha = 0.8f)),
            )
            DTextBlocks(
                blocks = block.blocks,
                color = surface.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SectionBlock(section: DTextBlock.Section) {
    var expanded by rememberSaveable(section.title) { mutableStateOf(section.expanded) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(section.title.ifBlank { stringResource(R.string.description_section) },
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    stringResource(if (expanded) R.string.tag_collapse else R.string.tag_expand))
            }
            if (expanded) DTextBlocks(section.blocks, MaterialTheme.colorScheme.onSurface,
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
        }
    }
}

private sealed interface DTextBlock {
    data class Section(val title: String, val expanded: Boolean, val blocks: List<DTextBlock>) : DTextBlock
    data class Paragraph(val text: AnnotatedString) : DTextBlock
    data class Quote(val blocks: List<DTextBlock>) : DTextBlock
}


private val userMentionPattern =
    Regex("@[A-Za-z0-9_](?:[A-Za-z0-9_.-]*[A-Za-z0-9_])?")
private fun quotedUserPattern(site: Site) =
    Regex("\"([^\"\\n]{1,80})\"\\s*:\\s*(?:https?://(?:www\\.)?${Regex.escape(site.host)})?/users/(?:show/)?\\d+",
        RegexOption.IGNORE_CASE)

private fun parseDText(body: String, linkColor: Color, site: Site): List<DTextBlock> {
    if (body.isBlank()) return emptyList()
    val linkStyle = SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold)
    return parseBlocks(body, 0, linkStyle, quotedUserPattern(site))
}

private val blockTag = Regex("""\[(/?)(quote|section|spoiler)(,expanded)?(?:=([^\]]*))?\]""", RegexOption.IGNORE_CASE)
private val externalLink = Regex("""(?:"([^"\n]+)":)?(https?://[^\s<>\[\]]+)""")

private fun parseBlocks(
    text: String,
    depth: Int,
    linkStyle: SpanStyle,
    quotedUser: Regex,
): List<DTextBlock> {
    val blocks = mutableListOf<DTextBlock>()
    fun plain(value: String) {
        if (value.isNotBlank()) blocks += DTextBlock.Paragraph(buildInline(value.trim(), linkStyle, quotedUser))
    }
    var start = 0
    var opened: MatchResult? = null
    var nesting = 0
    fun finish(end: Int) {
        val tag = opened ?: return
        val inner = text.substring(tag.range.last + 1, end)
        if (depth >= 5) {
            plain(inner)
        } else {
            val nested = parseBlocks(inner, depth + 1, linkStyle, quotedUser)
            val kind = tag.groupValues[2].lowercase()
            blocks += if (kind == "quote") DTextBlock.Quote(nested)
            else DTextBlock.Section(tag.groupValues[4].trim(), tag.groupValues[3].isNotEmpty(), nested)
        }
        opened = null
    }
    for (match in blockTag.findAll(text)) {
        if (match.groupValues[1].isEmpty()) {
            if (nesting++ == 0) {
                plain(text.substring(start, match.range.first))
                opened = match
            }
        } else if (nesting > 0 && --nesting == 0) {
            finish(match.range.first)
            start = match.range.last + 1
        }
    }
    if (opened != null) finish(text.length) else plain(text.substring(start))
    return blocks
}

private data class OpenStyle(val name: String, val start: Int, val style: SpanStyle)

private fun buildInline(text: String, linkStyle: SpanStyle, quotedUser: Regex): AnnotatedString = buildAnnotatedString {
    val open = mutableListOf<OpenStyle>()
    fun close(name: String) {
        val position = open.indexOfLast { it.name == name }
        if (position < 0) return
        while (open.size > position) {
            val tag = open.removeAt(open.lastIndex)
            addStyle(tag.style, tag.start, length)
        }
    }

    var index = 0
    while (index < text.length) {
        val char = text[index]
        when {
            char == '[' -> {
                val close = text.indexOf(']', index + 1)
                if (close > index && close - index <= 6) {
                    val raw = text.substring(index + 1, close).trim()
                    when (raw.lowercase()) {
                        "u", "s" -> {
                            val decoration = if (raw.equals("u", true)) TextDecoration.Underline else TextDecoration.LineThrough
                            open += OpenStyle(raw.lowercase(), length, SpanStyle(textDecoration = decoration))
                            index = close + 1
                        }
                        "/u", "/s" -> {
                            close(raw.drop(1).lowercase())
                            index = close + 1
                        }
                        "b" -> {
                            open += OpenStyle("b", length, SpanStyle(fontWeight = FontWeight.Bold))
                            index = close + 1
                        }
                        "i" -> {
                            open += OpenStyle("i", length, SpanStyle(fontStyle = FontStyle.Italic))
                            index = close + 1
                        }
                        "/b" -> {
                            close("b")
                            index = close + 1
                        }
                        "/i" -> {
                            close("i")
                            index = close + 1
                        }
                        else -> {
                            append(text, index, close + 1)
                            index = close + 1
                        }
                    }
                } else {
                    append(char)
                    index++
                }
            }
            (char == '"' || char == 'h') && externalLink.matchesAt(text, index) -> {
                val link = externalLink.matchAt(text, index)!!
                val url = link.groupValues[2]
                withLink(LinkAnnotation.Url(url, TextLinkStyles(style = linkStyle))) {
                    append(link.groupValues[1].ifBlank { url })
                }
                index = link.range.last + 1
            }
            char == '@' && isMentionBoundary(text, index) -> {
                val match = userMentionPattern.find(text, index)
                if (match != null && match.range.first == index) {
                    val start = length
                    append(match.value)
                    addStyle(linkStyle, start, length)
                    index = match.range.last + 1
                } else {
                    append(char)
                    index++
                }
            }
            char == '"' -> {
                val match = quotedUser.find(text, index)
                if (match != null && match.range.first == index) {
                    val label = match.groupValues[1]
                    val start = length
                    append(label)
                    addStyle(linkStyle, start, length)
                    index = match.range.last + 1
                } else {
                    append(char)
                    index++
                }
            }
            else -> {
                append(char)
                index++
            }
        }
    }
    while (open.isNotEmpty()) {
        val tag = open.removeAt(open.lastIndex)
        addStyle(tag.style, tag.start, length)
    }
}

private fun isMentionBoundary(text: String, index: Int): Boolean {
    if (index == 0) return true
    val previous = text[index - 1]
    return !(previous.isLetterOrDigit() || previous == '_' || previous == '@')
}
