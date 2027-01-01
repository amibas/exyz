package net.exyz.app.data

internal sealed interface ReleaseNoteSpan {
    data class Text(val text: String) : ReleaseNoteSpan
    data class Bold(val text: String) : ReleaseNoteSpan
    data class Code(val text: String) : ReleaseNoteSpan
}

internal sealed interface ReleaseNoteBlock {
    val spans: List<ReleaseNoteSpan>

    data class Paragraph(override val spans: List<ReleaseNoteSpan>) : ReleaseNoteBlock
    data class Bullet(override val spans: List<ReleaseNoteSpan>) : ReleaseNoteBlock
}

internal data class ParsedReleaseNotes(val blocks: List<ReleaseNoteBlock>) {
    val isEmpty: Boolean get() = blocks.isEmpty()

    companion object {
        val EMPTY = ParsedReleaseNotes(emptyList())
    }
}

/** Pure Kotlin parser for bilingual GitHub release notes with a safe Markdown subset. */
internal object ReleaseNotesParser {
    private const val CHINESE_HEADING = "## 中文"
    private const val ENGLISH_HEADING = "## English"
    private val TOP_EXYZ_HEADING = Regex("^# Exyz\\b.*$")

    fun parse(body: String?, preferChinese: Boolean): ParsedReleaseNotes {
        if (body.isNullOrBlank()) return ParsedReleaseNotes.EMPTY
        val normalized = body.replace("\r\n", "\n").replace('\r', '\n')
        val sections = extractLanguageSections(normalized)
        val preferred = if (preferChinese) sections[CHINESE_HEADING] else sections[ENGLISH_HEADING]
        val alternate = if (preferChinese) sections[ENGLISH_HEADING] else sections[CHINESE_HEADING]

        val selected = when {
            !preferred.isNullOrBlank() -> preferred
            !alternate.isNullOrBlank() -> alternate
            else -> stripTopExyzHeading(normalized)
        }
        val blocks = parseBlocks(selected)
        return if (blocks.isEmpty()) ParsedReleaseNotes.EMPTY else ParsedReleaseNotes(blocks)
    }

    private fun extractLanguageSections(text: String): Map<String, String> {
        val lines = text.split('\n')
        val result = linkedMapOf<String, String>()
        var currentHeading: String? = null
        val buffer = mutableListOf<String>()

        fun flush() {
            val heading = currentHeading ?: return
            val content = buffer.joinToString("\n").trim()
            if (content.isNotEmpty() && heading !in result) {
                result[heading] = content
            }
            buffer.clear()
            currentHeading = null
        }

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed == CHINESE_HEADING || trimmed == ENGLISH_HEADING) {
                flush()
                currentHeading = trimmed
            } else if (trimmed.startsWith("# ") || trimmed.startsWith("## ")) {
                flush()
            } else if (currentHeading != null) {
                buffer.add(line)
            }
        }
        flush()
        return result
    }

    private fun stripTopExyzHeading(text: String): String {
        val lines = text.split('\n').toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        if (lines.isNotEmpty() && TOP_EXYZ_HEADING.matches(lines.first().trim())) {
            lines.removeAt(0)
        }
        // If the document only had empty language headings left after stripping, treat as empty.
        val remaining = lines.filterNot {
            val trimmed = it.trim()
            trimmed == CHINESE_HEADING || trimmed == ENGLISH_HEADING
        }
        return remaining.joinToString("\n").trim()
    }

    private fun parseBlocks(text: String): List<ReleaseNoteBlock> {
        if (text.isBlank()) return emptyList()
        val blocks = mutableListOf<ReleaseNoteBlock>()
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isEmpty()) return
            val joined = paragraphLines.joinToString(" ")
            paragraphLines.clear()
            val spans = parseInlineSpans(joined)
            if (spans.isNotEmpty()) blocks.add(ReleaseNoteBlock.Paragraph(spans))
        }

        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                flushParagraph()
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                flushParagraph()
                val content = line.substring(2).trim()
                if (content.isNotEmpty()) {
                    blocks.add(ReleaseNoteBlock.Bullet(parseInlineSpans(content)))
                }
            } else {
                paragraphLines.add(line)
            }
        }
        flushParagraph()
        return blocks
    }

    private fun parseInlineSpans(text: String): List<ReleaseNoteSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<ReleaseNoteSpan>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                spans.add(ReleaseNoteSpan.Text(plain.toString()))
                plain.setLength(0)
            }
        }

        var i = 0
        while (i < text.length) {
            when {
                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flushPlain()
                        spans.add(ReleaseNoteSpan.Code(text.substring(i + 1, end)))
                        i = end + 1
                    } else {
                        plain.append(text[i])
                        i++
                    }
                }
                i + 1 < text.length && text[i] == '*' && text[i + 1] == '*' -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        flushPlain()
                        spans.add(ReleaseNoteSpan.Bold(text.substring(i + 2, end)))
                        i = end + 2
                    } else {
                        plain.append(text[i])
                        i++
                    }
                }
                else -> {
                    plain.append(text[i])
                    i++
                }
            }
        }
        flushPlain()
        return spans
    }
}
