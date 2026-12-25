package com.jjorissen.phoneinput

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyMapTest {
    private fun k(mod: Int, usage: Int) = KeyMap.Key(mod, usage)

    @Test fun lettersAndDigits() {
        assertEquals(listOf(k(0, 0x04), k(2, 0x1D), k(0, 0x1E), k(0, 0x27), k(2, 0x27)), KeyMap.translate("aZ10)").keys)
    }

    @Test fun everyPrintableAsciiCharacterHasItsOwnKey() {
        val r = KeyMap.translate((32..126).map { it.toChar() }.joinToString(""))
        assertEquals(0, r.skipped)
        assertEquals(95, r.keys.toSet().size)
    }

    @Test fun smartPunctuationAndAccentsBecomePlain() {
        assertEquals(
            KeyMap.translate("\"cafe\" - it's...").keys,
            KeyMap.translate("“café” — it’s…").keys,
        )
    }

    @Test fun dictatedLineBreaksNeverPressEnter() {
        val s = KeyMap.singleLine(" One.\nTwo.\r\n\tThree.\u2028Four.\n")
        assertEquals("One. Two. Three. Four.", s)
        assertEquals(0, KeyMap.translate("$s ").keys.count { it.usage == KeyMap.ENTER || it.usage == KeyMap.TAB })
    }

    @Test fun emojiIsSkippedOnce() {
        val r = KeyMap.translate("a😀b")
        assertEquals(1, r.skipped)
        assertEquals(2, r.keys.size)
    }
}
