package com.pierre.lapse.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.pierre.lapse.data.Session
import java.io.File
import kotlin.math.roundToInt

/** Re-renders a saved timelapse with trim, speed, timer overlay and stickers. */
object VideoExporter {

    fun frameCount(path: String, fallback: Int): Int {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
                ?.takeIf { it > 0 } ?: fallback
        } catch (e: Exception) {
            fallback
        } finally {
            runCatching { r.release() }
        }
    }

    /** Source frame indices for a trim range (fractions 0..1) played at [speed]. */
    fun sourceIndices(total: Int, trimStart: Float, trimEnd: Float, speed: Float): List<Int> {
        if (total <= 0) return emptyList()
        val start = (trimStart.coerceIn(0f, 1f) * (total - 1)).roundToInt()
        val end = (trimEnd.coerceIn(0f, 1f) * (total - 1)).roundToInt().coerceAtLeast(start)
        val step = speed.coerceIn(0.25f, 8f)
        val out = ArrayList<Int>()
        var p = start.toFloat()
        while (p <= end + 0.0001f) {
            out.add(p.toInt().coerceIn(start, end))
            p += step
        }
        if (out.isEmpty()) out.add(start)
        return out
    }

    fun export(
        context: Context,
        session: Session,
        trimStart: Float = 0f,
        trimEnd: Float = 1f,
        speed: Float = 1f,
        spec: OverlaySpec,
        onProgress: (Float) -> Unit = {},
    ): File {
        val path = requireNotNull(session.videoPath) { "Session has no video" }
        val total = frameCount(path, session.frameFocusMs.size)
        val indices = sourceIndices(total, trimStart, trimEnd, speed)
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val out = File(outDir, "lapse_${session.id.take(8)}_${System.currentTimeMillis()}.mp4")
        val fps = session.videoFps.coerceIn(1, 30)
        val (w, h) = TimelapseBuilder.size(session.landscape)

        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(path)
        var lastIndex = -1
        var lastBitmap: Bitmap? = null
        try {
            VideoEncoder.encode(
                outFile = out,
                width = w,
                height = h,
                fps = fps,
                frameCount = indices.size,
                onProgress = onProgress,
            ) { canvas, i ->
                val src = indices[i]
                if (src != lastIndex) {
                    val bmp = runCatching { retriever.getFrameAtIndex(src) }.getOrNull()
                    if (bmp != null) {
                        lastBitmap?.recycle()
                        lastBitmap = bmp
                    }
                    lastIndex = src
                }
                lastBitmap?.let { OverlayRenderer.drawCover(canvas, it, w, h) }
                val focus = session.frameFocusMs.getOrNull(src)
                    ?: session.frameFocusMs.lastOrNull() ?: session.focusMs
                OverlayRenderer.draw(canvas, w.toFloat(), h.toFloat(), spec, focus)
            }
        } finally {
            lastBitmap?.recycle()
            runCatching { retriever.release() }
        }
        return out
    }
}
