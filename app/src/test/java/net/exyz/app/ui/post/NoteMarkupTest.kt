package net.exyz.app.ui.post

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMarkupTest {
    @Test
    fun formatsMarkupAndExtractsClipboardText() {
        val formatted = formatNoteBody("<tn>Translator</tn> <strong>bold</strong> [i]italic[/i]<br>Fish &amp; chips &#39;okay&#39;")
        assertEquals("Translator bold italic\nFish & chips 'okay'", formatted.plainText)
        assertTrue(formatted.text.spanStyles.isNotEmpty())
    }

    @Test
    fun paragraphsAndNumericEntitiesBecomeReadableLines() {
        assertEquals("one\ntwo < 3", formatNoteBody("<p>one</p><p>two &lt; 3</p>").plainText)
    }
}
