package com.pierre.lapse.remote

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A message that breaks the rules of the link. The connection ends. */
class LinkBroken(message: String) : IOException(message)

/**
 * Messages on the wire: a 4-byte big-endian length, then that many bytes. At most 1 MB, so a bad or
 * hostile length can never make Lapse allocate a huge buffer.
 */
object Framing {
    const val MAX_FRAME = 1 shl 20

    fun write(out: OutputStream, bytes: ByteArray) {
        require(bytes.size <= MAX_FRAME) { "Frame too large" }
        val n = bytes.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(bytes)
        out.flush()
    }

    /** The next frame, or null when the other side closed the connection cleanly between frames. */
    fun read(input: InputStream): ByteArray? {
        val data = DataInputStream(input)
        val first = data.read()
        if (first < 0) return null
        val rest = ByteArray(3)
        try {
            data.readFully(rest)
        } catch (e: EOFException) {
            throw LinkBroken("Connection ended inside a length")
        }
        val n = (first shl 24) or ((rest[0].toInt() and 0xFF) shl 16) or ((rest[1].toInt() and 0xFF) shl 8) or (rest[2].toInt() and 0xFF)
        if (n < 0 || n > MAX_FRAME) throw LinkBroken("Frame of $n bytes is over the 1 MB limit")
        val bytes = ByteArray(n)
        try {
            data.readFully(bytes)
        } catch (e: EOFException) {
            throw LinkBroken("Connection ended inside a message")
        }
        return bytes
    }
}
