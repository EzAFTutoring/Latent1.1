package com.pierre.lapse.media

import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream

/**
 * Keeps the timelapse frames of a running session on disk.
 *
 * Storage stays bounded however long the session runs: once more than [maxFrames] frames are
 * stored, every second frame is dropped and the capture interval doubles.
 */
class FrameBuffer(private val dir: File, private val maxFrames: Int = 600) {

    data class Frame(val file: File, val focusMs: Long)

    private val frames = ArrayList<Frame>()
    private var counter = 0

    @Volatile
    var intervalMs: Long = 1000L
        private set

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    val size: Int
        @Synchronized get() = frames.size

    @Synchronized
    fun add(bitmap: Bitmap, focusMs: Long) {
        // The focus time is in the name, so frames can be recovered if the app dies.
        val f = File(dir, String.format(java.util.Locale.US, "f_%06d_%d.jpg", counter++, focusMs))
        FileOutputStream(f).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        frames.add(Frame(f, focusMs))
        if (frames.size > maxFrames) thin()
    }

    private fun thin() {
        val keep = ArrayList<Frame>(frames.size / 2 + 1)
        frames.forEachIndexed { i, fr -> if (i % 2 == 0) keep.add(fr) else fr.file.delete() }
        frames.clear()
        frames.addAll(keep)
        intervalMs *= 2
    }

    @Synchronized
    fun snapshot(): List<Frame> = ArrayList(frames)

    @Synchronized
    fun clear() {
        frames.clear()
        dir.deleteRecursively()
    }

    companion object {
        private val NAME = Regex("""f_(\d+)(?:_(\d+))?\.jpg""")

        /** Reads back the frames of an unfinished session, skipping any that were cut off mid-write. */
        fun load(dir: File): List<Frame> {
            val files = dir.listFiles() ?: return emptyList()
            return files.mapNotNull { f ->
                val m = NAME.matchEntire(f.name) ?: return@mapNotNull null
                val index = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val focus = m.groupValues[2].toLongOrNull() ?: 0L
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.path, opts)
                if (f.length() == 0L || opts.outWidth <= 0) null else Triple(index, f, focus)
            }.sortedBy { it.first }.map { Frame(it.second, it.third) }
        }
    }
}
