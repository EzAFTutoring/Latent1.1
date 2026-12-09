package com.pierre.lapse.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Encodes frames drawn on a [Canvas] into an H.264 MP4.
 *
 * Frames are converted to YUV and queued with explicit timestamps, so no frame is ever dropped
 * and the output plays at exactly [fps].
 */
object VideoEncoder {

    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val TIMEOUT_US = 10_000L

    fun encode(
        outFile: File,
        width: Int,
        height: Int,
        fps: Int,
        frameCount: Int,
        bitrate: Int = 5_000_000,
        onProgress: (Float) -> Unit = {},
        draw: (canvas: Canvas, index: Int) -> Unit,
    ) {
        require(frameCount > 0) { "No frames to encode" }
        require(width % 2 == 0 && height % 2 == 0) { "Size must be even" }
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MIME)
        val muxer = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val argb = IntArray(width * height)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var muxerStarted = false
        var codecStarted = false

        fun drain(untilEos: Boolean) {
            var idleLoops = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!untilEos) return
                        idleLoops++
                        if (idleLoops > 500) return // about 5 s with no output: give up waiting
                    }
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            track = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    idx >= 0 -> {
                        idleLoops = 0
                        val buf = codec.getOutputBuffer(idx)
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buf != null && !isConfig && info.size > 0 && muxerStarted) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        fun dequeueInput(): Int {
            while (true) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) return inIdx
                drain(untilEos = false)
            }
        }

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            codecStarted = true

            for (i in 0 until frameCount) {
                canvas.drawColor(Color.BLACK)
                draw(canvas, i)
                bitmap.getPixels(argb, 0, width, 0, 0, width, height)

                val inIdx = dequeueInput()
                val image = codec.getInputImage(inIdx)
                    ?: throw IllegalStateException("Encoder gave no input image")
                writeYuv(image, argb, width, height)
                val pts = i * 1_000_000L / fps
                codec.queueInputBuffer(inIdx, 0, width * height * 3 / 2, pts, 0)
                drain(untilEos = false)
                onProgress((i + 1f) / frameCount)
            }

            val eosIdx = dequeueInput()
            codec.queueInputBuffer(eosIdx, 0, 0, frameCount * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(untilEos = true)
        } finally {
            if (codecStarted) runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            bitmap.recycle()
        }
        if (!muxerStarted) {
            outFile.delete()
            throw IllegalStateException("Encoder produced no output")
        }
    }

    /** Writes ARGB pixels into a YUV_420_888 image, whatever its plane layout. */
    private fun writeYuv(image: Image, argb: IntArray, width: Int, height: Int) {
        val planes = image.planes
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride

        val rowBytes = ByteArray(width)
        for (y in 0 until height) {
            val base = y * width
            if (yPix == 1) {
                for (x in 0 until width) {
                    val c = argb[base + x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    rowBytes[x] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
                }
                yBuf.position(y * yRow)
                yBuf.put(rowBytes, 0, width)
            } else {
                for (x in 0 until width) {
                    val c = argb[base + x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    yBuf.put(y * yRow + x * yPix, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
                }
            }
        }

        val cw = width / 2
        val ch = height / 2
        for (y in 0 until ch) {
            for (x in 0 until cw) {
                val c = argb[(y * 2) * width + x * 2]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                uBuf.put(y * uRow + x * uPix, u.coerceIn(0, 255).toByte())
                vBuf.put(y * vRow + x * vPix, v.coerceIn(0, 255).toByte())
            }
        }
    }
}
