package com.pierre.lapse.data

import com.pierre.lapse.media.Corner
import com.pierre.lapse.remote.RemoteNote
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotesVideoTest {
    private val folder = Files.createTempDirectory("notes-video").toFile()
    private val session = Session(
        "s1", 1_000, 70_000, 60_000, SessionMode.STOPWATCH, "Math", null, false, 0, "/x/s1.mp4", "/x/s1.jpg", List(30) { it * 2_000L }, 3,
    )

    @Test fun withoutOneTheOriginalShows() {
        for (note in listOf(null, RemoteNote("n", "T"), RemoteNote("n", "T", notesAt = 5, notesFrames = 300))) {
            val shown = NotesVideo.shown(session, note, folder)
            assertTrue(shown.session === session)
            assertFalse(shown.hasNotes)
        }
    }

    @Test fun theVideoWithNotesShowsUntilHeWantsTheOriginal() {
        NotesVideo.video(folder, "s1", 5).writeText("v")
        NotesVideo.thumb(folder, "s1", 5).writeText("t")
        val note = RemoteNote("n", "T", notesAt = 5, notesFrames = 300, corner = "TOP_LEFT")
        val shown = NotesVideo.shown(session, note, folder)
        assertTrue(shown.showsNotes)
        assertEquals(NotesVideo.video(folder, "s1", 5).path, shown.session.videoPath)
        assertEquals(30, shown.session.videoFps)
        assertEquals(Corner.TOP_LEFT, shown.corner)
        // The timer on top runs the same as before, over ten times as many pictures.
        assertEquals(300, shown.session.frameFocusMs.size)
        assertEquals(session.frameFocusMs[15], shown.session.frameFocusMs[150])
        assertEquals(session.frameFocusMs.last(), shown.session.frameFocusMs.last())
        assertEquals("Math", shown.session.tag)
        val original = NotesVideo.shown(session, note.copy(showsOriginal = true), folder)
        assertTrue(original.session === session && original.hasNotes && !original.showsNotes)
    }

    @Test fun onlyItsOwnFilesAreTidiedAway() {
        for (name in listOf("s1.mp4", "s1-notes-5.mp4", "s1-notes-5.jpg", "s1-notes-55.mp4", "s2-notes-5.mp4")) folder.resolve(name).writeText("x")
        assertEquals(listOf("s1-notes-55.mp4"), NotesVideo.files(folder, "s1", but = 5).map { it.name })
        assertEquals(3, NotesVideo.files(folder, "s1").size)
    }

    @Test fun theTimerStaysBesideTheWindow() {
        assertEquals(Corner.BOTTOM_LEFT, NotesVideo.cornerBeside(null))
        assertEquals(Corner.BOTTOM_LEFT, NotesVideo.cornerBeside(listOf(0.5f, 0.02f, 0.98f, 0.3f)))
        // Where the window starts out: in the middle at the bottom.
        assertEquals(Corner.TOP_LEFT, NotesVideo.cornerBeside(listOf(0.26f, 0.62f, 0.74f, 0.98f)))
        assertEquals(Corner.BOTTOM_LEFT, NotesVideo.cornerBeside(listOf(0.25f, 0.3f, 0.75f, 0.7f)))
    }
}
