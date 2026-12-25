package com.jjorissen.phoneinput

import java.text.Normalizer

/** Translates text to USB HID key usages for a US keyboard layout. */
object KeyMap {
    const val SHIFT = 0x02
    const val ENTER = 0x28
    const val ESC = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val RIGHT = 0x4F
    const val LEFT = 0x50

    data class Key(val modifier: Int, val usage: Int)
    data class Result(val keys: List<Key>, val skipped: Int)

    private val map = HashMap<Char, Key>().apply {
        ('a'..'z').forEachIndexed { i, c ->
            put(c, Key(0, 0x04 + i))
            put(c.uppercaseChar(), Key(SHIFT, 0x04 + i))
        }
        "1234567890".zip("!@#\$%^&*()").forEachIndexed { i, (plain, shifted) ->
            put(plain, Key(0, 0x1E + i))
            put(shifted, Key(SHIFT, 0x1E + i))
        }
        put('\n', Key(0, ENTER))
        put('\t', Key(0, TAB))
        put(' ', Key(0, 0x2C))
        listOf(
            "-_" to 0x2D, "=+" to 0x2E, "[{" to 0x2F, "]}" to 0x30, "\\|" to 0x31,
            ";:" to 0x33, "'\"" to 0x34, "`~" to 0x35, ",<" to 0x36, ".>" to 0x37, "/?" to 0x38,
        ).forEach { (pair, usage) ->
            put(pair[0], Key(0, usage))
            put(pair[1], Key(SHIFT, usage))
        }
    }

    private val replacements = mapOf(
        '‘' to "'", '’' to "'", '“' to "\"", '”' to "\"",
        '–' to "-", '—' to "-", '…' to "...", ' ' to " ",
    )

    /** Dictated text must never press Enter or Tab, which would submit a message or change fields. */
    fun singleLine(text: String): String = text.replace(Regex("[\\s\\p{Z}]+"), " ").trim()

    fun translate(text: String): Result {
        val simple = buildString { text.forEach { append(replacements[it] ?: it.toString()) } }
        // Splits accented letters into letter + combining mark, then drops the mark.
        val plain = Normalizer.normalize(simple, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        val keys = ArrayList<Key>(plain.length)
        var skipped = 0
        var i = 0
        while (i < plain.length) {
            val cp = plain.codePointAt(i)
            val key = if (cp < 0x10000) map[cp.toChar()] else null
            if (key != null) keys.add(key) else skipped++
            i += Character.charCount(cp)
        }
        return Result(keys, skipped)
    }
}
