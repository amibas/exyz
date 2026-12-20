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

/** Converts the small markup vocabulary used by site Notes into display and clipboard text. */
internal fun formatNoteBody(source: String): FormattedNote {
    val plain = StringBuilder()
    val result = buildAnnotatedString {
        val styles = ArrayDeque<SpanStyle>()
        var translatorDepth = 0
        var index = 0

        fun appendDecoded(raw: String) {
            val decoded = decodeHtmlEntities(raw)
            append(decoded)
            plain.append(decoded)
        }
        fun currentStyle(): SpanStyle = styles.fold(SpanStyle()) { acc, style -> acc.merge(style) }
        fun appendBreak() {
            if (length > 0 && !toString().endsWith("\n")) {
                append('\n')
                plain.append('\n')
            }
        }

        while (index < source.length) {
            if (source[index] == '<') {
                val end = source.indexOf('>', index + 1)
                if (end >= 0) {
                    val tag = source.substring(index + 1, end).trim().lowercase()
                    when (tag) {
                        "b", "strong" -> styles.addLast(SpanStyle(fontWeight = FontWeight.Bold))
                        "/b", "/strong" -> if (styles.isNotEmpty()) styles.removeLast()
                        "i", "em" -> styles.addLast(SpanStyle(fontStyle = FontStyle.Italic))
                        "/i", "/em" -> if (styles.isNotEmpty()) styles.removeLast()
                        "tn" -> {
                            translatorDepth++
                            styles.addLast(SpanStyle(fontStyle = FontStyle.Italic, color = Color(0xFF8A6D1D)))
                        }
                        "/tn" -> {
                            if (translatorDepth > 0) translatorDepth--
                            if (styles.isNotEmpty()) styles.removeLast()
                        }
                        "br" -> appendBreak()
                        "p" -> Unit
                        "/p" -> appendBreak()
                        else -> {
                            appendDecoded(source.substring(index, end + 1))
                        }
                    }
                    if (tag in setOf("b", "strong", "/b", "/strong", "i", "em", "/i", "/em", "tn", "/tn")) {
                        // Styles are applied by the next text run below.
                    }
                    index = end + 1
                    continue
                }
            }
            if (source[index] == '[') {
                val end = source.indexOf(']', index + 1)
                if (end >= 0) {
                    val tag = source.substring(index + 1, end).trim().lowercase()
                    when (tag) {
                        "b" -> styles.addLast(SpanStyle(fontWeight = FontWeight.Bold))
                        "/b" -> if (styles.isNotEmpty()) styles.removeLast()
                        "i" -> styles.addLast(SpanStyle(fontStyle = FontStyle.Italic))
                        "/i" -> if (styles.isNotEmpty()) styles.removeLast()
                        "u" -> styles.addLast(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
                        "/u" -> if (styles.isNotEmpty()) styles.removeLast()
                        "s" -> styles.addLast(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough))
                        "/s" -> if (styles.isNotEmpty()) styles.removeLast()
                        else -> {
                            withStyle(currentStyle()) { appendDecoded(source.substring(index, end + 1)) }
                        }
                    }
                    index = end + 1
                    continue
                }
            }
            val nextTag = listOf(source.indexOf('<', index).takeIf { it >= 0 }, source.indexOf('[', index).takeIf { it >= 0 })
                .filterNotNull().minOrNull() ?: source.length
            val chunk = source.substring(index, nextTag)
            val decoded = decodeHtmlEntities(chunk)
            withStyle(currentStyle()) { append(decoded) }
            plain.append(decoded)
            index = nextTag
        }
    }
    return FormattedNote(result, plain.toString().trim())
}

private fun decodeHtmlEntities(value: String): String = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|#39);").replace(value) { match ->
    when (val entity = match.groupValues[1].lowercase()) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos", "#39" -> "'"
        else -> entity.removePrefix("#x").removePrefix("#").toIntOrNull(if (entity.startsWith("#x")) 16 else 10)?.let { code ->
            code.toChar().toString()
        } ?: match.value
    }
}
