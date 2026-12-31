package com.pierre.lapse.data

import com.pierre.lapse.media.Corner
import com.pierre.lapse.remote.RemoteNote
import java.io.File

/**
 * A session as Lapse shows it. When Unbound sent back a video with his notes in it, that one shows, plays, shares and
 * exports in place of the original, unless he chose to see the original. The original video is never changed.
 */
class ShownSession(
    val session: Session,
    /** Where the timer goes, so that it does not cover the window with his notes. */
    val corner: Corner,
    val hasNotes: Boolean,
    val showsNotes: Boolean,
)

object NotesVideo {
    private const val FPS = 30

    /** The files of the video with his notes. The time is in the name, so that a new one is never mistaken for the old one. */
    fun video(folder: File, sessionId: String, at: Long) = File(folder, "$sessionId-notes-$at.mp4")
    fun thumb(folder: File, sessionId: String, at: Long) = File(folder, "$sessionId-notes-$at.jpg")

    /** Every file of a session's video with notes, except the ones made at [but]. */
    fun files(folder: File, sessionId: String, but: Long = 0): List<File> =
        folder.listFiles { f -> f.name.startsWith("$sessionId-notes") && (but == 0L || !f.name.startsWith("$sessionId-notes-$but.")) }.orEmpty().toList()

    fun shown(session: Session, note: RemoteNote?, folder: File): ShownSession {
        val video = note?.takeIf { it.notesAt > 0 }?.let { video(folder, session.id, it.notesAt) }?.takeIf { it.isFile }
        if (note == null || video == null) return ShownSession(session, Corner.BOTTOM_LEFT, hasNotes = false, showsNotes = false)
        if (note.showsOriginal) return ShownSession(session, Corner.BOTTOM_LEFT, hasNotes = true, showsNotes = false)
        val own = session.copy(
            videoPath = video.path,
            thumbPath = thumb(folder, session.id, note.notesAt).takeIf { it.isFile }?.path ?: session.thumbPath,
            videoFps = FPS,
            frameFocusMs = spread(session.frameFocusMs, note.notesFrames),
        )
        return ShownSession(own, Corner.entries.firstOrNull { it.name == note.corner } ?: Corner.BOTTOM_LEFT, hasNotes = true, showsNotes = true)
    }

    /** The focus time of each of [frames] pictures, when the original has fewer or more of them. Both videos are equally long. */
    fun spread(focus: List<Long>, frames: Int): List<Long> =
        if (focus.isEmpty() || frames <= 0) focus else List(frames) { focus[(it.toLong() * focus.size / frames).toInt()] }

    /** The corner where the timer covers the least of the window: left, top, right and bottom as parts of the video. */
    fun cornerBeside(window: List<Float>?): Corner {
        if (window?.size != 4) return Corner.BOTTOM_LEFT
        val (left, top, right, bottom) = window
        fun covered(corner: Corner): Float {
            val x = if (corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT) 0f else 1 - TIMER_WIDE
            val y = if (corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT) 0f else 1 - TIMER_HIGH
            val wide = (minOf(right, x + TIMER_WIDE) - maxOf(left, x)).coerceAtLeast(0f)
            val high = (minOf(bottom, y + TIMER_HIGH) - maxOf(top, y)).coerceAtLeast(0f)
            return wide * high
        }
        // As it always was, if that is free.
        return listOf(Corner.BOTTOM_LEFT, Corner.TOP_LEFT, Corner.BOTTOM_RIGHT, Corner.TOP_RIGHT).minByOrNull { covered(it) } ?: Corner.BOTTOM_LEFT
    }

    /** About as much of the video as the timer with its two small lines takes, with its margin. */
    private const val TIMER_WIDE = 0.55f
    private const val TIMER_HIGH = 0.28f
}
