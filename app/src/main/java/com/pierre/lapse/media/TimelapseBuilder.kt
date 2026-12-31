package com.pierre.lapse.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil

object TimelapseBuilder {
    private const val SHORT_SIDE = 720
    private const val LONG_SIDE = 960

    /** Video size: 720x960 for portrait sessions, 960x720 for landscape ones. */
    fun size(landscape: Boolean): Pair<Int, Int> =
        if (landscape) LONG_SIDE to SHORT_SIDE else SHORT_SIDE to LONG_SIDE
    private const val TARGET_SECONDS = 10
    private const val MAX_FPS = 30

    data class Result(val frameFocusMs: List<Long>, val frameAt: List<Long>, val fps: Int)

    /**
     * Condenses captured frames into a clip of about ten seconds. Long sessions are sampled down
     * to 300 frames at 30 fps; short ones keep every frame at a lower frame rate.
     */
    fun build(
        frames: List<FrameBuffer.Frame>,
        videoOut: File,
        thumbOut: File,
        landscape: Boolean,
        onProgress: (Float) -> Unit,
    ): Result {
        val (width, height) = size(landscape)
        require(frames.isNotEmpty()) { "No frames" }
        val maxFrames = TARGET_SECONDS * MAX_FPS
        val chosen: List<FrameBuffer.Frame>
        val fps: Int
        if (frames.size >= maxFrames) {
            chosen = (0 until maxFrames).map { frames[(it.toLong() * frames.size / maxFrames).toInt()] }
            fps = MAX_FPS
        } else {
            chosen = frames
            fps = ceil(frames.size / TARGET_SECONDS.toDouble()).toInt().coerceIn(1, MAX_FPS)
        }

        var last: Bitmap? = null
        VideoEncoder.encode(
            outFile = videoOut,
            width = width,
            height = height,
            fps = fps,
            frameCount = chosen.size,
            onProgress = onProgress,
        ) { canvas, i ->
            val bmp = BitmapFactory.decodeFile(chosen[i].file.path)
            if (bmp != null) {
                last?.recycle()
                last = bmp
            }
            last?.let { OverlayRenderer.drawCover(canvas, it, width, height) }
        }
        last?.recycle()

        writeThumb(chosen[chosen.size / 2].file, thumbOut, landscape)
        return Result(chosen.map { it.focusMs }, chosen.map { it.at }, fps)
    }

    /** The small picture of a finished video, from late in it. */
    fun thumbOf(video: File, out: File, landscape: Boolean) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(video.path)
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            reader.getFrameAtTime(length * 1000 * 8 / 10, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { writeThumb(it, out, landscape) }
        } finally {
            reader.release()
        }
    }

    private fun writeThumb(src: File, out: File, landscape: Boolean) {
        writeThumb(BitmapFactory.decodeFile(src.path) ?: return, out, landscape)
    }

    private fun writeThumb(bmp: Bitmap, out: File, landscape: Boolean) {
        val tw = if (landscape) 480 else 360
        val th = if (landscape) 360 else 480
        val thumb = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        OverlayRenderer.drawCover(Canvas(thumb), bmp, tw, th)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { thumb.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle()
        thumb.recycle()
    }
}
