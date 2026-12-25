package com.jjorissen.phoneinput

import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.EditText

/** Shows words in a text box as they are spoken: dimmed at the cursor until they are final. */
class LiveText(private val box: EditText) {
    private var dim: ForegroundColorSpan? = null

    fun partial(words: String) = put(words, final = false)
    fun phrase(words: String) = put(words, final = true)

    private fun put(words: String, final: Boolean) {
        val t = box.text
        val old = dim
        // Follows the live words even if the user edits elsewhere in the box.
        val live = old != null && t.getSpanStart(old) >= 0
        val start = if (live) t.getSpanStart(old) else box.selectionEnd.coerceAtLeast(0)
        val end = if (live) t.getSpanEnd(old) else start
        val moveCursor = box.selectionStart in start..end && box.selectionEnd in start..end
        if (old != null) t.removeSpan(old)
        dim = null

        val added = pad(t.getOrNull(start - 1), words, t.getOrNull(end))
        t.replace(start, end, added)
        val newEnd = start + added.length
        if (!final) dim = ForegroundColorSpan(box.currentHintTextColor).also {
            t.setSpan(it, start, newEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (moveCursor) {
            box.setSelection(newEnd)
            box.bringPointIntoView(newEnd)
        }
    }

    companion object {
        /** Adds spaces so inserted words don't run into the text on either side. */
        fun pad(before: Char?, words: String, after: Char?): String {
            val left = if (before == null || before.isWhitespace() || before in "([{\"") "" else " "
            val right = if (after != null && after.isLetterOrDigit()) " " else ""
            return left + words + right
        }
    }
}
