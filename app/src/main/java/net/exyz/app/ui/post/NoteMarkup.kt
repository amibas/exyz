package net.exyz.app.ui.post

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

internal data class FormattedNote(
    val text: AnnotatedString,
    val plainText: String,
)

private val HTML_ENTITY_REGEX = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp|#39);")

private data class NoteOpenStyle(val name: String, val style: SpanStyle)

/** Converts the small markup vocabulary used by site Notes into display and clipboard text. */
internal fun formatNoteBody(source: String, translatorColor: Color = Color.Unspecified): FormattedNote {
    val plain = StringBuilder()
    val result = buildAnnotatedString {
        val styles = ArrayDeque<NoteOpenStyle>()
        var index = 0

        fun currentStyle(): SpanStyle = styles.fold(SpanStyle()) { acc, entry -> acc.merge(entry.style) }
        fun appendDecoded(raw: String) {
            val decoded = decodeHtmlEntities(raw)
            withStyle(currentStyle()) { append(decoded) }
            plain.append(decoded)
        }
        fun appendBreak() {
            if (!plain.endsWith("\n")) {
                withStyle(currentStyle()) { append('\n') }
                plain.append('\n')
            }
        }
        fun open(name: String, style: SpanStyle) { styles.addLast(NoteOpenStyle(name, style)) }
        fun close(name: String) {
            val entry = styles.indexOfLast { it.name == name }
            if (entry >= 0) repeat(styles.size - entry) { styles.removeLast() }
        }
        fun handleTag(raw: String): Boolean {
            val trimmed = raw.trim()
            val closing = trimmed.startsWith('/')
            val normalized = trimmed.removePrefix("/").trim().trimEnd('/').trim()
                .substringBefore(' ').lowercase()
            if (closing) {
                when (normalized) {
                    "b", "strong" -> close("bold")
                    "i", "em" -> close("italic")
                    "tn" -> close("tn")
                    "u" -> close("underline")
                    "s" -> close("strike")
                    "p" -> appendBreak()
                    else -> return false
                }
                return true
            }
            when (normalized) {
                "b", "strong" -> open("bold", SpanStyle(fontWeight = FontWeight.Bold))
                "i", "em" -> open("italic", SpanStyle(fontStyle = FontStyle.Italic))
                "tn" -> open("tn", SpanStyle(fontStyle = FontStyle.Italic, color = translatorColor))
                "u" -> open("underline", SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
                "s" -> open("strike", SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough))
                "br" -> appendBreak()
                "p" -> Unit
                else -> return false
            }
            return true
        }

        while (index < source.length) {
            val marker = source[index]
            if (marker == '<' || marker == '[') {
                val terminator = if (marker == '<') '>' else ']'
                val end = source.indexOf(terminator, index + 1)
                if (end >= 0) {
                    val raw = source.substring(index + 1, end)
                    if (marker !in raw && handleTag(raw)) {
                        index = end + 1
                        continue
                    }
                }
                appendDecoded(marker.toString())
                index++
                continue
            }
            val nextAngle = source.indexOf('<', index).takeIf { it >= 0 }
            val nextBracket = source.indexOf('[', index).takeIf { it >= 0 }
            val next = listOfNotNull(nextAngle, nextBracket).minOrNull() ?: source.length
            appendDecoded(source.substring(index, next))
            index = next
        }
    }
    return FormattedNote(result, plain.toString().trim())
}

private fun decodeHtmlEntities(value: String): String = HTML_ENTITY_REGEX.replace(value) { match ->
    when (val entity = match.groupValues[1].lowercase()) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos", "#39" -> "'"
        "nbsp" -> " "
        else -> {
            val hexadecimal = entity.startsWith("#x")
            val digits = entity.removePrefix("#x").removePrefix("#")
            digits.toIntOrNull(if (hexadecimal) 16 else 10)?.let { code ->
                if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
            } ?: match.value
        }
    }
}
