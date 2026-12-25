package com.jjorissen.phoneinput

import org.junit.Assert.assertEquals
import org.junit.Test

/** Values computed with Python's hmac and cryptography. helper/wire_test.go checks the same ones. */
class WireTest {
    private val key = ByteArray(32) { it.toByte() }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun proof() =
        assertEquals("bf00fa36a0d064b0301068c94876c769f32acf29d06b01b0b2b53300ba36ebe1", hex(Wire.proof(key)))

    @Test fun sealedFrames() {
        val s = FrameSealer(key)
        assertEquals("00140fbeb6da1fae63d09ec22e424fabc046f9a8a286", hex(Wire.frame(s.seal(byteArrayOf(1, 2, 3, 4)))))
        assertEquals("001414d4bcf81603b035a1f94dcd5744e505e19deb0d", hex(Wire.frame(s.seal(byteArrayOf(1, 2, 3, 4)))))
    }
}
