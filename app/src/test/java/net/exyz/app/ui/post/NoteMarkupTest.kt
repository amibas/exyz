package net.exyz.app.ui.post

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMarkupTest {
    @Test
    fun formatsMarkupAndExtractsClipboardText() {
        val tnColor = Color(0xFF4285F4)
        val formatted = formatNoteBody(
            "<tn>Translator</tn> <strong>bold</strong> [i]italic[/i]<br>Fish &amp; chips &#39;okay&#39;",
            translatorColor = tnColor,
        )
        assertEquals("Translator bold italic\nFish & chips 'okay'", formatted.plainText)
        assertTrue(formatted.text.spanStyles.any { it.item.color == tnColor && it.item.fontStyle == FontStyle.Italic })
        assertTrue(formatted.text.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(formatted.text.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun paragraphsSelfClosingBreaksAndEntitiesBecomeReadableLines() {
        val formatted = formatNoteBody(
            "<p style=\"color:red\">one<br/>two<br />&quot;three&quot; &gt; 2&nbsp;&#x1F600;</p><p>four &lt; 5</p>",
        )
        assertEquals("one\ntwo\n\"three\" > 2 \uD83D\uDE00\nfour < 5", formatted.plainText)
    }

    @Test
    fun unclosedMarkupDelimitersTerminateAsLiteralText() {
        assertEquals("<3 a < b [unclosed", formatNoteBody("<3 a < b [unclosed").plainText)
        assertEquals("x < y", formatNoteBody("<b>x < y</b>").plainText)
    }
}
