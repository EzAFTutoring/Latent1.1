package com.pierre.lapse.remote

import com.pierre.lapse.drive.DrivePlace
import com.pierre.lapse.drive.FakeDrive
import org.json.JSONObject
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The road through Google Drive, with a pretend Drive that behaves as Google's documentation says. */
class DriveHostTest {
    private val drive = FakeDrive()
    private val folder = Files.createTempDirectory("lapse-drive").toFile()
    private val recorder = FakeRecorder(folder)
    private val tablets = MemoryTablets()
    private val asked = mutableListOf<String>()
    private var allow = true
    private var time = 1_767_100_000_000L
    private val sent = object : SentVideos {
        val map = ConcurrentHashMap<String, Long>()
        override fun all() = map.toMap()
        override fun put(sessionId: String, at: Long) { map[sessionId] = at }
        override fun remove(sessionId: String) { map.remove(sessionId) }
    }
    private val titles = mutableListOf<String?>()

    private fun host(id: String = "phone-1") = DrivePlace(drive.web) { "key-1" }.let { place ->
        DriveHost(id, place, { place.refresh() }, recorder, { recorder.finished.toList() }, tablets, { name, _ -> asked += name; allow }, sent, { time }, { titles += it })
    }

    /** Unbound's place in the same folder. */
    private val unbound = DrivePlace(drive.web) { "key-1" }
    private fun file(name: String): String? = unbound.run { refresh(); read(name) }?.let { String(it) }
    private fun names() = drive.files.values.map { it.name }.sorted()

    private fun askAsTablet(key: ByteArray, phone: String = "phone-1", at: Long = time, device: String = "Tab S11"): String {
        val id = LinkServer.nsdId(key)
        unbound.refresh()
        unbound.write("lapse/tablet/$id", JSONObject().put("version", 1).put("app", "Unbound").put("phone", phone).put("device", device)
            .put("key", Base64.getEncoder().encodeToString(key)).put("asked", at).toString().toByteArray())
        return id
    }

    private fun record(noteId: String): String {
        recorder.start(noteId, "Physics", null)
        val id = recorder.sessionId!!
        recorder.stop()
        return id
    }

    @Test fun aTabletIsAllowedAndItsKeyLeavesTheDrive() {
        val host = host()
        host.turn()
        assertEquals("Pixel test", JSONObject(file("lapse/phone/phone-1")!!).getString("device"))
        val key = Random(1).nextBytes(32)
        val id = askAsTablet(key)
        host.turn()
        assertEquals(listOf("Tab S11"), asked)
        val tablet = tablets.all().single()
        assertContentEquals(key, tablet.key)
        assertEquals("drive:$id", tablet.address)
        assertEquals(id, JSONObject(file("lapse/phone/phone-1")!!).getJSONArray("allowed").getString(0))
        assertFalse(names().any { it.startsWith("lapse/tablet/") }, "The key is gone")
        assertFalse(drive.files.values.any { String(it.bytes).contains(Base64.getEncoder().encodeToString(key)) })
        // Nothing new: nothing is asked or written again.
        val before = drive.files.values.associate { it.id to it.bytes }
        repeat(3) { host.turn() }
        assertEquals(1, asked.size)
        assertEquals(before.keys, drive.files.values.associate { it.id to it.bytes }.keys)
    }

    @Test fun noMeansNo() {
        allow = false
        val host = host()
        val id = askAsTablet(Random(2).nextBytes(32))
        host.turn()
        assertTrue(tablets.all().isEmpty())
        assertEquals(id, JSONObject(file("lapse/phone/phone-1")!!).getJSONArray("denied").getString(0))
        host.turn()
        assertEquals(1, asked.size)
    }

    @Test fun strangeOldAndOtherRequestsAskNobody() {
        val host = host()
        askAsTablet(Random(3).nextBytes(32), at = time - 11 * 60_000)
        unbound.write("lapse/tablet/00000000", "{\"phone\":\"phone-1\",\"key\":\"AAAA\"}".toByteArray())
        unbound.write("lapse/tablet/11111111", "not json".toByteArray())
        // A real key under a name that is not its own.
        val wrong = JSONObject().put("phone", "phone-1").put("asked", time).put("key", Base64.getEncoder().encodeToString(Random(4).nextBytes(32)))
        unbound.write("lapse/tablet/22222222", wrong.toString().toByteArray())
        // For his other phone: it stays there for that one.
        val other = askAsTablet(Random(5).nextBytes(32), phone = "phone-2")
        host.turn()
        assertTrue(asked.isEmpty())
        assertTrue(tablets.all().isEmpty())
        assertEquals(listOf("lapse/tablet/$other"), names().filter { it.startsWith("lapse/tablet/") })
    }

    @Test fun aVideoGoesUpOnlyWhenItIsAskedFor() {
        val host = host()
        val key = Random(6).nextBytes(32)
        val tablet = askAsTablet(key)
        val session = record("note-1")
        host.turn()
        host.turn()
        assertFalse(names().any { it.startsWith("lapse/video/") }, "Not by itself")
        val listed = JSONObject(file("lapse/sessions/phone-1")!!).getJSONArray("list").getJSONObject(0)
        assertEquals(session, listed.getString("sessionId"))
        assertEquals("note-1", listed.getString("noteId"))

        unbound.write("lapse/want/$session", JSONObject().put("tablet", tablet).toString().toByteArray())
        host.turn()
        assertContentEquals(recorder.videos[session]!!.readBytes(), drive.files.values.single { it.name == "lapse/video/$session" }.bytes)
        assertFalse(names().any { it.startsWith("lapse/want/") })
        assertEquals(listOf("Physics", null), titles)
        // Unbound takes it and removes it.
        unbound.refresh()
        unbound.delete("lapse/video/$session")
        host.turn()
        assertTrue(sent.map.isEmpty())
        assertTrue(recorder.videos[session]!!.isFile, "The phone keeps its own")
    }

    @Test fun onlyForAnAllowedTabletAndOnlySessionsOfNotes() {
        val host = host()
        val session = record("note-1")
        unbound.refresh()
        unbound.write("lapse/want/$session", JSONObject().put("tablet", "deadbeef").toString().toByteArray())
        unbound.write("lapse/want/other-phone", JSONObject().put("tablet", "deadbeef").toString().toByteArray())
        host.turn()
        assertFalse(names().any { it.startsWith("lapse/video/") })
        // What only another phone knows is left for that phone.
        assertEquals(listOf("lapse/want/other-phone"), names().filter { it.startsWith("lapse/want/") })
        assertFalse(names().any { it.startsWith("lapse/sessions/") }, "No tablet, no list")
    }

    @Test fun aVideoThatNobodyFetchesLeavesAfterAWeek() {
        val host = host()
        val tablet = askAsTablet(Random(7).nextBytes(32))
        val session = record("note-1")
        host.turn()
        unbound.refresh()
        unbound.write("lapse/want/$session", JSONObject().put("tablet", tablet).toString().toByteArray())
        host.turn()
        time += 6 * 86_400_000L
        host.turn()
        assertTrue(names().contains("lapse/video/$session"))
        time += 2 * 86_400_000L
        // Also after Lapse was closed in between.
        host().turn()
        assertFalse(names().contains("lapse/video/$session"))
    }

    @Test fun turningItOffTakesEverythingOfThePhoneAwayAndNothingElse() {
        val host = host()
        val tablet = askAsTablet(Random(8).nextBytes(32))
        val session = record("note-1")
        unbound.write("packets/a/1", byteArrayOf(1))
        host.turn()
        unbound.refresh()
        unbound.write("lapse/want/$session", JSONObject().put("tablet", tablet).toString().toByteArray())
        host.turn()
        host.leave()
        assertEquals(listOf("packets/a/1"), names(), "Unbound's notes are never touched")
    }

    @Test fun aVideoWithHisNotesComesBackAndLeavesTheDrive() {
        val host = host()
        val tablet = askAsTablet(Random(11).nextBytes(32))
        recorder.recordAlone("alone-1")
        host.turn()
        val listed = JSONObject(file("lapse/sessions/phone-1")!!).getJSONArray("list").getJSONObject(0)
        assertEquals("", listed.getString("noteId"))
        assertFalse(listed.has("notes"))
        // Unbound knows the note by now, and says so when it asks for the video.
        unbound.write("lapse/want/alone-1", JSONObject().put("tablet", tablet).put("noteId", "note-9").put("noteTitle", "Waves").toString().toByteArray())
        host.turn()
        assertEquals("note-9", recorder.finished.single().noteId)
        val notes = java.io.File(folder, "notes.mp4").apply { writeBytes(Random(12).nextBytes(500_000)) }
        fun about(sha: String) = JSONObject().put("tablet", tablet).put("noteId", "note-9").put("noteTitle", "Waves").put("bytes", notes.length()).put("sha256", sha).toString().toByteArray()
        // First a damaged one: it leaves the Drive and is not kept.
        unbound.refresh()
        unbound.send("lapse/notes/alone-1", notes.path)
        unbound.write("lapse/kept/alone-1", about("0".repeat(64)))
        host.turn()
        assertTrue(recorder.kept.isEmpty())
        assertFalse(names().any { it.startsWith("lapse/notes/") || it.startsWith("lapse/kept/") })
        unbound.refresh()
        unbound.send("lapse/notes/alone-1", notes.path)
        host.turn()
        assertTrue(recorder.kept.isEmpty(), "Not before everything is there")
        unbound.write("lapse/kept/alone-1", about(VideoHash.sha256(notes)))
        host.turn()
        assertContentEquals(notes.readBytes(), recorder.kept["alone-1"]!!.second)
        assertFalse(names().any { it.startsWith("lapse/notes/") || it.startsWith("lapse/kept/") })
        host.turn()
        assertTrue(JSONObject(file("lapse/sessions/phone-1")!!).getJSONArray("list").getJSONObject(0).getBoolean("notes"))
    }

    @Test fun aVideoWithNotesFromAStrangerOrForAnotherPhone() {
        val host = host()
        askAsTablet(Random(13).nextBytes(32))
        recorder.recordAlone("alone-1")
        host.turn()
        val notes = java.io.File(folder, "notes.mp4").apply { writeBytes(Random(12).nextBytes(5_000)) }
        fun about(tablet: String) = JSONObject().put("tablet", tablet).put("noteId", "n").put("bytes", notes.length()).put("sha256", VideoHash.sha256(notes)).toString().toByteArray()
        unbound.refresh()
        for (id in listOf("alone-1", "elsewhere")) {
            unbound.send("lapse/notes/$id", notes.path)
            unbound.write("lapse/kept/$id", about("deadbeef"))
        }
        host.turn()
        assertTrue(recorder.kept.isEmpty())
        assertEquals(listOf("lapse/kept/elsewhere", "lapse/notes/elsewhere"), names().filter { "notes/" in it || "kept/" in it })
    }

    @Test fun aBadConnectionOnlyDelaysIt() {
        val tablet = askAsTablet(Random(9).nextBytes(32))
        val session = record("note-1")
        unbound.refresh()
        unbound.write("lapse/want/$session", JSONObject().put("tablet", tablet).toString().toByteArray())
        drive.failures = 0.15
        drive.busy = 0.1
        val host = host()
        repeat(200) { runCatching { host.turn() } }
        drive.failures = 0.0
        drive.busy = 0.0
        host.turn()
        assertEquals(1, tablets.all().size)
        assertNotNull(drive.files.values.firstOrNull { it.name == "lapse/video/$session" })
        assertContentEquals(recorder.videos[session]!!.readBytes(), drive.files.values.last { it.name == "lapse/video/$session" }.bytes)
        assertFalse(names().any { it.startsWith("lapse/want/") || it.startsWith("lapse/tablet/") })
    }
}
