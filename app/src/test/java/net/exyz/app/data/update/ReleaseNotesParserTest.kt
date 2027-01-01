package net.exyz.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesParserTest {
    @Test
    fun selectsChineseSectionWhenPreferringChinese() {
        val body = """
            # Exyz v0.15.0

            ## 中文

            - 新增 **应用内更新** 和 `SHA-256` 校验
            * 支持离线说明

            ## English

            - Added **in-app updates** and `SHA-256` checks
        """.trimIndent()

        val notes = ReleaseNotesParser.parse(body, preferChinese = true)

        assertFalse(notes.isEmpty)
        assertEquals(
            listOf(
                ReleaseNoteBlock.Bullet(
                    listOf(
                        ReleaseNoteSpan.Text("新增 "),
                        ReleaseNoteSpan.Bold("应用内更新"),
                        ReleaseNoteSpan.Text(" 和 "),
                        ReleaseNoteSpan.Code("SHA-256"),
                        ReleaseNoteSpan.Text(" 校验"),
                    ),
                ),
                ReleaseNoteBlock.Bullet(listOf(ReleaseNoteSpan.Text("支持离线说明"))),
            ),
            notes.blocks,
        )
    }

    @Test
    fun selectsEnglishSectionOtherwiseAndNormalizesCrlf() {
        val body = "# Exyz v0.15.0\r\n\r\n## 中文\r\n\r\n- 中文项\r\n\r\n## English\r\n\r\nFirst line\r\nsecond line.\r\n\r\n- Fixed bug\r\n"

        val notes = ReleaseNotesParser.parse(body, preferChinese = false)

        assertEquals(
            listOf(
                ReleaseNoteBlock.Paragraph(listOf(ReleaseNoteSpan.Text("First line second line."))),
                ReleaseNoteBlock.Bullet(listOf(ReleaseNoteSpan.Text("Fixed bug"))),
            ),
            notes.blocks,
        )
    }

    @Test
    fun fallsBackToAlternateLanguageWhenPreferredSectionMissingOrBlank() {
        val englishOnly = """
            # Exyz v0.15.0

            ## 中文

            ## English

            - Only English note
        """.trimIndent()

        assertEquals(
            listOf(ReleaseNoteBlock.Bullet(listOf(ReleaseNoteSpan.Text("Only English note")))),
            ReleaseNotesParser.parse(englishOnly, preferChinese = true).blocks,
        )

        val chineseOnly = """
            # Exyz v0.15.0

            ## 中文

            - 仅中文说明
        """.trimIndent()

        assertEquals(
            listOf(ReleaseNoteBlock.Bullet(listOf(ReleaseNoteSpan.Text("仅中文说明")))),
            ReleaseNotesParser.parse(chineseOnly, preferChinese = false).blocks,
        )
    }

    @Test
    fun fallsBackToBodyWithTopExyzHeadingStrippedWhenNoBilingualHeadingsExist() {
        val generated = """
            # Exyz v0.16.0

            Generated notes summary.
            - Added **fast path**
        """.trimIndent()

        assertEquals(
            listOf(
                ReleaseNoteBlock.Paragraph(listOf(ReleaseNoteSpan.Text("Generated notes summary."))),
                ReleaseNoteBlock.Bullet(
                    listOf(
                        ReleaseNoteSpan.Text("Added "),
                        ReleaseNoteSpan.Bold("fast path"),
                    ),
                ),
            ),
            ReleaseNotesParser.parse(generated, preferChinese = true).blocks,
        )
    }

    @Test
    fun ignoresSimilarButNonExactLanguageHeadings() {
        val body = """
            # Exyz v0.16.0

            ## 中文版

            - Not an exact heading
        """.trimIndent()

        assertEquals(
            listOf(
                ReleaseNoteBlock.Paragraph(listOf(ReleaseNoteSpan.Text("## 中文版"))),
                ReleaseNoteBlock.Bullet(listOf(ReleaseNoteSpan.Text("Not an exact heading"))),
            ),
            ReleaseNotesParser.parse(body, preferChinese = true).blocks,
        )
    }

    @Test
    fun returnsEmptyNotesWhenBodyIsNullBlankOrOnlyHeading() {
        assertTrue(ReleaseNotesParser.parse(null, preferChinese = true).isEmpty)
        assertTrue(ReleaseNotesParser.parse("   \n\t ", preferChinese = false).isEmpty)
        assertTrue(ReleaseNotesParser.parse("# Exyz v0.15.0\n", preferChinese = false).isEmpty)
        assertTrue(ReleaseNotesParser.parse("# Exyz v0.15.0\n\n## 中文\n\n## English\n", preferChinese = true).isEmpty)
    }

    @Test
    fun treatsUnclosedDelimitersAndHtmlAsLiteralText() {
        assertEquals(
            listOf(ReleaseNoteBlock.Paragraph(listOf(ReleaseNoteSpan.Text("Use <script>alert(1)</script> **unclosed")))),
            ReleaseNotesParser.parse("Use <script>alert(1)</script> **unclosed", preferChinese = false).blocks,
        )
        assertEquals(
            listOf(ReleaseNoteBlock.Paragraph(listOf(ReleaseNoteSpan.Text("Unclosed `tick")))),
            ReleaseNotesParser.parse("Unclosed `tick", preferChinese = false).blocks,
        )
        assertEquals(
            listOf(
                ReleaseNoteBlock.Paragraph(
                    listOf(
                        ReleaseNoteSpan.Bold("bold"),
                        ReleaseNoteSpan.Text(" and "),
                        ReleaseNoteSpan.Code("a **b**"),
                    ),
                ),
            ),
            ReleaseNotesParser.parse("**bold** and `a **b**`", preferChinese = false).blocks,
        )
    }
}
