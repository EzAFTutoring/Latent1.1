package com.pierre.lapse.remote

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wi-Fi messages: AES-256-GCM with the tablet's key. Each frame is a fresh random 12-byte nonce,
 * then the encrypted text and the 16-byte tag. The additional data is the message's running number,
 * as an 8-byte big-endian number, counted separately for each direction from 0. A repeated, dropped,
 * reordered or changed message therefore fails to decrypt, and the connection ends.
 */
class LinkCipher(
    key: ByteArray,
    /** Messages already read with this key, for a connection whose first message was checked by [tryOpen]. */
    receivedSoFar: Long = 0,
    private val random: SecureRandom = SecureRandom(),
) {
    init {
        require(key.size == KEY_BYTES) { "The key must be 32 bytes" }
    }

    private val keySpec = SecretKeySpec(key.copyOf(), "AES")
    private var sent = 0L
    private var received = receivedSoFar

    fun seal(plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(counter(sent++))
        return nonce + cipher.doFinal(plain)
    }

    /** Throws [LinkBroken] if the frame is not the next message sealed with this key. */
    fun open(frame: ByteArray): ByteArray {
        val plain = tryOpen(keySpec, frame, received) ?: throw LinkBroken("A message did not decrypt")
        received++
        return plain
    }

    companion object {
        const val KEY_BYTES = 32
        const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        fun newKey(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

        /** The plain text if [frame] is message number [number] sealed with [key], otherwise null. */
        fun tryOpen(key: ByteArray, frame: ByteArray, number: Long): ByteArray? =
            tryOpen(SecretKeySpec(key, "AES"), frame, number)

        private fun tryOpen(key: SecretKeySpec, frame: ByteArray, number: Long): ByteArray? {
            if (frame.size < NONCE_BYTES + TAG_BITS / 8) return null
            return try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, frame, 0, NONCE_BYTES))
                cipher.updateAAD(counter(number))
                cipher.doFinal(frame, NONCE_BYTES, frame.size - NONCE_BYTES)
            } catch (e: Exception) {
                null
            }
        }

        private fun counter(n: Long): ByteArray = ByteBuffer.allocate(8).putLong(n).array()
    }
}
