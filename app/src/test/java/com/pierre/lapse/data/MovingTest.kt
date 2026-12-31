package com.pierre.lapse.data

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MovingTest {
    private val old = Files.createTempDirectory("old-phone").toFile()
    private val new = Files.createTempDirectory("new-phone").toFile()

    private fun session(id: String, video: Boolean = true) = Session(
        id, 1_767_000_000_000, 1_767_000_600_000, 600_000, SessionMode.POMODORO, "Math é", 5L, true, 2,
        if (video) File(old, "$id.mp4").path else null, if (video) File(old, "$id.jpg").path else null, listOf(0, 2_000), 30, false, listOf(0, 2_100),
    )

    private fun everything(): Moving.Everything {
        for ((i, id) in listOf("a1", "b2").withIndex()) {
            File(old, "$id.mp4").writeBytes(Random(i).nextBytes(300_000))
            File(old, "$id.jpg").writeBytes(Random(i + 9).nextBytes(5_000))
        }
        File(old, "b2-notes-77.mp4").writeBytes(Random(5).nextBytes(200_000))
        File(old, "stranger.mp4").writeBytes(ByteArray(10))
        val notes = JSONObject().put("b2", JSONObject().put("noteId", "n").put("notesAt", 77))
        return Moving.Everything(listOf(session("a1"), session("b2"), session("c3", video = false)), notes, JSONObject(), listOf("Math é", "Work"), "1.6.0")
    }

    private fun saved(all: Moving.Everything = everything()) = ByteArrayOutputStream().also { Moving.write(all, old, it) }.toByteArray()

    private fun fails(bytes: ByteArray): String? = try {
        Moving.read(ByteArrayInputStream(bytes), new)
        null
    } catch (e: MoveException) {
        e.message
    }

    @Test fun everySessionArrivesAsItWas() {
        val all = everything()
        var last = 0f
        val out = ByteArrayOutputStream()
        val contents = Moving.write(all, old, out) { assertTrue(it >= last); last = it }
        assertEquals(1f, last)
        assertEquals(3, contents.sessions)
        assertEquals(2, contents.videos)
        assertEquals(contents.bytes, Moving.check(ByteArrayInputStream(out.toByteArray())).bytes)

        val got = Moving.read(ByteArrayInputStream(out.toByteArray()), new)
        assertEquals(listOf("a1.jpg", "a1.mp4", "b2-notes-77.mp4", "b2.jpg", "b2.mp4"), new.list()!!.sorted())
        for (name in new.list()!!) assertContentEquals(File(old, name).readBytes(), File(new, name).readBytes())
        assertEquals(2, got.contents.videos)
        assertEquals(listOf("Math é", "Work"), got.everything.tags)
        assertEquals(77L, got.everything.notes.getJSONObject("b2").getLong("notesAt"))
        val settled = got.everything.sessions.map { Moving.settled(it, new) }
        assertEquals(File(new, "a1.mp4").path, settled[0].videoPath)
        // Everything but the place of the files is the same.
        assertEquals(all.sessions, settled.map { s -> s.copy(videoPath = s.videoPath?.let { File(old, File(it).name).path }, thumbPath = s.thumbPath?.let { File(old, File(it).name).path }) })
        assertNull(settled[2].videoPath)
    }

    @Test fun aFileThatBreaksOffAnywhereIsRefused() {
        val whole = saved()
        assertNull(fails(whole))
        for (part in listOf(0.0, 0.001, 0.2, 0.5, 0.8, 0.99)) assertTrue(fails(whole.copyOf((whole.size * part).toInt())) != null, "$part of it")
        // Cut exactly between two entries: only the missing end tells.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("lapse.json"))
            zip.write(JSONObject().put("app", "Lapse").put("version", 1).put("bytes", 0).put("sessions", org.json.JSONArray()).toString().toByteArray())
        }
        assertEquals("The file is damaged or not complete. Save it again on the old phone.", fails(out.toByteArray()))
    }

    @Test fun aChangedByteIsNoticed() {
        val whole = saved()
        for (at in listOf(whole.size / 4, whole.size / 2, whole.size * 3 / 4)) assertTrue(fails(whole.copyOf().also { it[at] = (it[at] + 1).toByte() }) != null)
    }

    @Test fun otherFilesAreNotTaken() {
        assertEquals("This file is not from Lapse.", fails("hello".toByteArray()))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(1)
        }
        assertEquals("This file is not from Lapse.", fails(out.toByteArray()))
        assertTrue(new.list()!!.isEmpty())
    }

    @Test fun namesInTheFileLeadNowhereElse() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put("lapse.json", JSONObject().put("app", "Lapse").put("version", 1).put("bytes", 0).put("sessions", org.json.JSONArray()).toString())
            put("sessions/../../evil.mp4", "x")
            put("sessions/..", "x")
            put("later/thing", "x")
            put("end.json", "{\"files\":0}")
        }
        assertNull(fails(out.toByteArray()))
        assertFalse(File(new.parentFile, "evil.mp4").exists())
        assertTrue(new.list()!!.isEmpty())
    }

    @Test fun aFileFromALaterLapseSaysSo() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("lapse.json"))
            zip.write(JSONObject().put("app", "Lapse").put("version", 2).put("bytes", 0).put("sessions", org.json.JSONArray()).toString().toByteArray())
        }
        assertEquals("This file is from a newer Lapse. Update Lapse on this phone first.", fails(out.toByteArray()))
    }
}
