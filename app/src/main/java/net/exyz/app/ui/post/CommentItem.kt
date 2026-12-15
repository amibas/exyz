package net.exyz.app.ui.post

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import net.exyz.app.R
import net.exyz.app.model.Comment
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun CommentItem(comment: Comment) {
    val author = comment.author.ifBlank { stringResource(R.string.comment_unknown_author) }
    val scoreLabel = stringResource(R.string.comment_score, comment.score)
    val locale = LocalConfiguration.current.locales[0]
    val time = remember(comment.createdAt, locale) { formatCommentTime(comment.createdAt, locale) }
    val linkColor = MaterialTheme.colorScheme.primary
    val blocks = remember(comment.hidden, comment.body, linkColor) {
        if (comment.hidden) emptyList() else parseDText(comment.body, linkColor)
    }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CommentAvatar(avatarUrl = comment.avatarUrl, author = author)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        author,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                Spacer(Modifier.height(6.dp))
                if (comment.hidden) {
                    HiddenCommentNotice()
                } else {
                    DTextBlocks(
                        blocks = blocks,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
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
private fun CommentAvatar(avatarUrl: String?, author: String) {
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
            .size(40.dp)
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
                    .data(avatarUrl)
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
        )
    }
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

private sealed interface DTextBlock {
    data class Paragraph(val text: AnnotatedString) : DTextBlock
    data class Quote(val blocks: List<DTextBlock>) : DTextBlock
}

private const val MaxQuoteDepth = 4

private val userMentionPattern =
    Regex("@[A-Za-z0-9_](?:[A-Za-z0-9_.-]*[A-Za-z0-9_])?")
private val quotedUserPattern =
    Regex("\"([^\"\\n]{1,80})\"\\s*:\\s*(?:https?://e621\\.net)?/users/(?:show/)?\\d+")

private fun parseDText(body: String, linkColor: Color): List<DTextBlock> {
    if (body.isBlank()) return emptyList()
    val linkStyle = SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold)
    return parseBlocks(body, 0, linkStyle)
}

private fun parseBlocks(text: String, depth: Int, linkStyle: SpanStyle): List<DTextBlock> {
    val blocks = mutableListOf<DTextBlock>()
    val plain = StringBuilder()
    fun flush() {
        val paragraph = plain.toString().trim()
        if (paragraph.isNotEmpty()) {
            blocks += DTextBlock.Paragraph(buildInline(paragraph, linkStyle))
        }
        plain.clear()
    }

    var index = 0
    while (index < text.length) {
        if (text.regionMatches(index, "[quote]", 0, 7, ignoreCase = true)) {
            if (depth >= MaxQuoteDepth) {
                index += 7
                continue
            }
            var cursor = index + 7
            var nesting = 1
            var closeStart = -1
            while (cursor < text.length) {
                when {
                    text.regionMatches(cursor, "[quote]", 0, 7, ignoreCase = true) -> {
                        nesting++
                        cursor += 7
                    }
                    text.regionMatches(cursor, "[/quote]", 0, 8, ignoreCase = true) -> {
                        nesting--
                        if (nesting == 0) {
                            closeStart = cursor
                            break
                        }
                        cursor += 8
                    }
                    else -> cursor++
                }
            }
            flush()
            val inner = if (closeStart >= 0) {
                text.substring(index + 7, closeStart)
            } else {
                text.substring(index + 7)
            }
            val quoted = parseBlocks(inner, depth + 1, linkStyle)
            if (quoted.isNotEmpty()) blocks += DTextBlock.Quote(quoted)
            index = if (closeStart >= 0) closeStart + 8 else text.length
        } else if (text.regionMatches(index, "[/quote]", 0, 8, ignoreCase = true)) {
            index += 8
        } else {
            plain.append(text[index])
            index++
        }
    }
    flush()
    return blocks
}

private data class OpenStyle(val name: String, val start: Int, val style: SpanStyle)

private fun buildInline(text: String, linkStyle: SpanStyle): AnnotatedString = buildAnnotatedString {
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
                val match = quotedUserPattern.find(text, index)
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
