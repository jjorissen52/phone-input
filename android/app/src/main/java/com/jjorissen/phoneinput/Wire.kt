package com.jjorissen.phoneinput

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Audio framing shared with helper/wire.go. See the README for the protocol. */
class FrameSealer(key: ByteArray) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var counter = 0L

    /** The key is new for every session and only the phone sends, so a counter is a safe nonce. */
    fun seal(pcm: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(counter++).array()
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, nonce))
        return cipher.doFinal(pcm)
    }
}

object Wire {
    const val PROOF_SIZE = 32

    fun proof(key: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal("phone-input wifi client".toByteArray())
    }

    /** Two-byte big-endian length, then the body. */
    fun frame(body: ByteArray): ByteArray =
        ByteBuffer.allocate(2 + body.size).putShort(body.size.toShort()).put(body).array()
}
