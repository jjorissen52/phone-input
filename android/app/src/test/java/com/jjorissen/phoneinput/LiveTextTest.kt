package com.jjorissen.phoneinput

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTextTest {
    @Test fun spacingAroundInsertedWords() {
        assertEquals("hi", LiveText.pad(null, "hi", null))
        assertEquals(" hi", LiveText.pad('.', "hi", null))
        assertEquals("hi", LiveText.pad(' ', "hi", '.'))
        assertEquals("hi", LiveText.pad('(', "hi", ')'))
        assertEquals("hi ", LiveText.pad('\n', "hi", 'x'))
        assertEquals(" hi", LiveText.pad('a', "hi", ' '))
    }
}
