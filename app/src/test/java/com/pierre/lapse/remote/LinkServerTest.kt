package com.pierre.lapse.remote

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkServerTest {
    private lateinit var recorder: FakeRecorder
    private lateinit var tablets: MemoryTablets
    private lateinit var server: LinkServer
    private lateinit var phone: TestPhone
    private val asked = AtomicInteger()
    @Volatile private var allow = true

    @BeforeTest fun setUp() {
        recorder = FakeRecorder(Files.createTempDirectory("lapse-link").toFile())
        tablets = MemoryTablets()
        server = LinkServer(recorder, tablets, { _, _ -> asked.incrementAndGet(); allow }, tickMs = 150)
        recorder.lastServer = server
        server.startTicker()
        phone = TestPhone(server)
    }

    @AfterTest fun tearDown() {
        server.shutdown()
        phone.close()
    }

    private fun pairedKey(): ByteArray = phone.connect(Road.BLUETOOTH).use { it.pair() }

    private fun wifi(key: ByteArray) = phone.connect(Road.WIFI, key)

    // ---- Pairing ----

    @Test fun pairingOverBluetoothGivesTheKeyOnce() {
        val key = pairedKey()
        assertEquals(32, key.size)
        assertEquals(1, asked.get())
        phone.connect(Road.BLUETOOTH).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab")
            val welcome = t.expect("welcome")
            assertFalse(welcome.has("key"), "A known tablet never gets the key again")
            assertEquals("Pixel test", welcome.getString("device"))
            assertEquals(1, welcome.getInt("version"))
        }
        assertEquals(1, asked.get())
        assertEquals(1, tablets.all().size)
    }

    @Test fun dontAllowEndsTheConnectionAndKeepsNoKey() {
        allow = false
        phone.connect(Road.BLUETOOTH).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab")
            assertTrue(t.closedByPhone())
        }
        assertTrue(tablets.all().isEmpty())
    }

    @Test fun aTabletThatWasNotAllowedGetsNoAnswer() {
        phone.connect(Road.BLUETOOTH).use { t ->
            t.send("status")
            assertTrue(t.closedByPhone())
        }
        phone.connect(Road.BLUETOOTH).use { t ->
            t.send("start", "noteId" to "n1", "noteTitle" to "Physics")
            assertTrue(t.closedByPhone())
        }
        assertEquals(LinkState.READY, recorder.state)
    }

    @Test fun aKeyAloneNeverPairsANewTablet() {
        // Wi-Fi with a key that Pierre never allowed: nothing.
        wifi(LinkCipher.newKey()).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab")
            assertTrue(t.closedByPhone())
        }
        assertEquals(0, asked.get())
    }

    @Test fun theKeyNeverGoesOverWifi() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab", "rekey" to true)
            assertFalse(t.expect("welcome").has("key"))
        }
        assertEquals(1, asked.get())
    }

    @Test fun aTabletThatLostItsKeyCanBeAllowedAgainOverBluetooth() {
        val first = pairedKey()
        val second = phone.connect(Road.BLUETOOTH).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab", "rekey" to true)
            java.util.Base64.getDecoder().decode(t.expect("welcome").getString("key"))
        }
        assertEquals(2, asked.get())
        assertFalse(first.contentEquals(second))
        wifi(first).use { t -> t.send("status"); assertTrue(t.closedByPhone()) }
        wifi(second).use { t -> t.send("status"); assertEquals("ready", t.expect("status").getString("state")) }
    }

    @Test fun removingATabletEndsItsConnectionAndItsKey() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("status")
            t.expect("status")
            server.removeTablet("AA:BB:CC:DD:EE:01")
            assertTrue(t.closedByPhone())
        }
        wifi(key).use { t -> t.send("status"); assertTrue(t.closedByPhone()) }
    }

    // ---- A whole session ----

    @Test fun startPauseStopListAndVideoOverWifi() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab")
            t.expect("welcome")
            t.send("status")
            statusUntil(t, "ready")

            t.send("start", "noteId" to "note-7", "noteTitle" to "Physics, chapter 4", "minutes" to 45)
            val started = statusUntil(t, "recording")
            assertEquals("note-7", started.getString("noteId"))
            assertEquals(45 * 60_000L, started.getLong("targetMs"))
            val id = started.getString("sessionId")

            t.send("pause")
            statusUntil(t, "paused")
            t.send("resume")
            statusUntil(t, "recording")
            t.send("stop")
            val finished = t.expect("finished").getJSONObject("session")
            assertEquals(id, finished.getString("sessionId"))
            assertEquals("Physics, chapter 4", finished.getString("title"))
            assertEquals(recorder.videos[id]!!.length(), finished.getLong("bytes"))

            t.send("sessions", "noteId" to "note-7")
            val list = t.expect("sessions").getJSONArray("list")
            assertEquals(1, list.length())
            assertEquals(id, list.getJSONObject(0).getString("sessionId"))
            t.send("sessions", "noteId" to "another-note")
            assertEquals(0, t.expect("sessions").getJSONArray("list").length())

            val video = download(t, id, 0)
            assertContentEquals(recorder.videos[id]!!.readBytes(), video)
            assertEquals(finished.getString("sha256"), sha256(video))
        }
    }

    @Test fun everythingButVideoWorksOverBluetoothAlone() {
        phone.connect(Road.BLUETOOTH).use { t ->
            t.pair()
            t.send("start", "noteId" to "note-1", "noteTitle" to "Calculus")
            statusUntil(t, "recording")
            t.send("pause")
            statusUntil(t, "paused")
            t.send("stop")
            val id = t.expect("finished").getJSONObject("session").getString("sessionId")
            t.send("sessions", "noteId" to "note-1")
            assertEquals(1, t.expect("sessions").getJSONArray("list").length())
            t.send("video", "sessionId" to id, "from" to 0)
            val refused = t.expect("refused")
            assertEquals("wifi-only", refused.getString("why"))
            assertTrue(refused.getString("say").isNotBlank())
        }
    }

    @Test fun statusIsSentByItselfWhileRecording() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("start", "noteId" to "n", "noteTitle" to "T")
            t.expect("status")
            val start = System.currentTimeMillis()
            var pushed = 0
            while (System.currentTimeMillis() - start < 700) {
                val m = t.receive() ?: break
                if (m.getString("type") == "status") pushed++
            }
            assertTrue(pushed >= 2, "Got $pushed status messages without asking")
        }
    }

    @Test fun unknownTypesAndFieldsAreIgnored() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("dance", "how" to "well")
            t.sendRaw("not json at all".toByteArray())
            t.send(JSONObject().put("type", "status").put("fromTheFuture", JSONObject().put("x", 1)))
            assertEquals("ready", t.expect("status").getString("state"))
        }
    }

    // ---- Encryption ----

    @Test fun theRightKeyWorksAndNothingElseDoes() {
        val key = LinkCipher.newKey()
        val a = LinkCipher(key)
        val b = LinkCipher(key)
        val m1 = a.seal("one".toByteArray())
        val m2 = a.seal("two".toByteArray())
        assertEquals("one", String(b.open(m1)))
        assertNull(LinkCipher.tryOpen(LinkCipher.newKey(), m2, 1), "Wrong key")
        val changed = m2.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull(LinkCipher.tryOpen(key, changed, 1), "Changed byte")
        assertNull(LinkCipher.tryOpen(key, m1, 1), "Repeated message")
        assertEquals("two", String(b.open(m2)))
        assertFalse(m1.copyOfRange(0, 12).contentEquals(m2.copyOfRange(0, 12)), "Each message gets a fresh nonce")
    }

    @Test fun aWrongKeyEndsTheConnection() {
        pairedKey()
        wifi(LinkCipher.newKey()).use { t -> t.send("status"); assertTrue(t.closedByPhone()) }
    }

    @Test fun aChangedByteEndsTheConnection() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("status")
            t.expect("status")
            val bad = LinkCipher(key, receivedSoFar = 0).let { c -> c.seal("x".toByteArray()); c.seal("""{"type":"status"}""".toByteArray()) }
            bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0x40).toByte()
            t.sendFrameAsIs(bad)
            assertTrue(t.closedByPhone())
        }
    }

    @Test fun aRepeatedMessageEndsTheConnection() {
        val key = pairedKey()
        wifi(key).use { t ->
            t.send("status")
            t.expect("status")
            t.sendFrameAsIs(t.sentFrames.first())
            assertTrue(t.closedByPhone())
        }
    }

    @Test fun aFrameOverOneMegabyteEndsTheConnection() {
        phone.connect(Road.BLUETOOTH).use { t ->
            t.pair()
            t.sendFrameAsIs(ByteArray(0))
            t.writeRaw(byteArrayOf(0x00, 0x20, 0x00, 0x01)) // says 2 MB follow
            assertTrue(t.closedByPhone())
        }
    }

    // ---- Dropped connections ----

    @Test fun aSessionGoesOnWhenTheConnectionDropsAtEveryStep() {
        val key = pairedKey()
        val steps = listOf("hello", "start", "pause", "resume", "stop")
        var id: String? = null
        for (step in steps) {
            wifi(key).use { t ->
                when (step) {
                    "hello" -> t.send("hello", "version" to 1, "app" to "Unbound", "device" to "Tab")
                    "start" -> t.send("start", "noteId" to "n9", "noteTitle" to "Chem")
                    else -> t.send(step)
                }
                // Drop without reading the answer.
            }
            Thread.sleep(100)
            when (step) {
                "start" -> { assertEquals(LinkState.RECORDING, recorder.state); id = recorder.sessionId }
                "pause" -> assertEquals(LinkState.PAUSED, recorder.state)
                "resume" -> assertEquals(LinkState.RECORDING, recorder.state)
                "stop" -> assertEquals(LinkState.READY, recorder.state)
            }
        }
        wifi(key).use { t ->
            t.send("sessions", "noteId" to "n9")
            val list = t.expect("sessions").getJSONArray("list")
            assertEquals(id, list.getJSONObject(0).getString("sessionId"))
        }
    }

    @Test fun aVideoGoesOnFromTheByteWhereItStopped() {
        val key = pairedKey()
        val id = phone.connect(Road.BLUETOOTH).use { t ->
            t.send("start", "noteId" to "n", "noteTitle" to "T")
            t.expect("status")
            t.send("stop")
            t.expect("finished").getJSONObject("session").getString("sessionId")
        }
        val whole = recorder.videos[id]!!.readBytes()
        // First try: take one chunk, then the connection drops.
        val firstPart = wifi(key).use { t ->
            t.send("video", "sessionId" to id, "from" to 0)
            val header = t.expect("chunk")
            assertEquals(0, header.getLong("from"))
            assertFalse(header.getBoolean("last"))
            t.receiveBytes()!!
        }
        assertEquals(LinkServer.CHUNK, firstPart.size)
        val rest = wifi(key).use { t -> download(t, id, firstPart.size.toLong()) }
        assertContentEquals(whole, firstPart + rest)
        // From the very end: one empty last chunk.
        wifi(key).use { t ->
            t.send("video", "sessionId" to id, "from" to whole.size.toLong())
            val header = t.expect("chunk")
            assertTrue(header.getBoolean("last"))
            assertEquals(0, t.receiveBytes()!!.size)
        }
    }

    // ---- Every refusal ----

    @Test fun everyRefusal() {
        val key = pairedKey()
        wifi(key).use { t ->
            fun refusedWith(why: String) {
                val r = t.expect("refused")
                assertEquals(why, r.getString("why"))
                assertTrue(r.getString("say").endsWith("."))
            }
            recorder.open = false
            t.send("status")
            assertEquals("closed", t.expect("status").getString("state"))
            t.send("start", "noteId" to "n", "noteTitle" to "T")
            refusedWith("not-ready")
            recorder.open = true

            recorder.camera = false
            t.send("start", "noteId" to "n", "noteTitle" to "T")
            refusedWith("no-camera")
            recorder.camera = true

            recorder.storageFull = true
            t.send("start", "noteId" to "n", "noteTitle" to "T")
            refusedWith("storage-full")
            recorder.storageFull = false

            t.send("start", "noteTitle" to "No note")
            refusedWith("not-found")

            t.send("start", "noteId" to "n", "noteTitle" to "T")
            t.expect("status")
            t.send("start", "noteId" to "n2", "noteTitle" to "T2")
            refusedWith("busy")

            t.send("video", "sessionId" to "nope", "from" to 0)
            refusedWith("not-found")
        }
        phone.connect(Road.BLUETOOTH).use { t ->
            t.send("video", "sessionId" to "nope", "from" to 0)
            assertEquals("wifi-only", t.expect("refused").getString("why"))
        }
    }

    @Test fun theNsdIdShowsNothingButAPieceOfTheKeysHash() {
        val key = ByteArray(32) { it.toByte() }
        val id = LinkServer.nsdId(key)
        assertEquals(8, id.length)
        assertEquals(sha256(key).take(8), id)
    }

    // ---- Helpers ----

    /** Reads status messages until one shows [state]. The answer and the pushed change both arrive. */
    // ---- Videos with his notes ----

    private fun PretendTablet.sendNotes(id: String, bytes: ByteArray, sha: String = sha256(bytes), upTo: Int = bytes.size, size: Long = bytes.size.toLong()) {
        send("keep", "sessionId" to id, "noteId" to "note-9", "noteTitle" to "Waves", "bytes" to size, "sha256" to sha, "window" to JSONArray(listOf(0.25, 0.6, 0.75, 0.97)))
        // The phone may send a status by itself in between.
        var go = receive() ?: return
        while (go.getString("type") == "status") go = receive() ?: return
        if (go.getString("type") != "go") {
            refused = go
            return
        }
        var at = 0
        while (at < upTo) {
            val n = minOf(LinkServer.CHUNK, upTo - at)
            send("piece", "sessionId" to id, "from" to at, "last" to (at + n == bytes.size))
            sendRaw(bytes.copyOfRange(at, at + n))
            at += n
        }
    }

    @Test fun aSessionThatHeStartedOnThePhoneFindsItsNoteAndGetsHisNotes() {
        val session = recorder.recordAlone("alone-1")
        val notes = ByteArray(700_001) { (it * 13).toByte() }
        wifi(pairedKey()).use { t ->
            t.send("waiting")
            val listed = t.expect("waiting").getJSONArray("list").getJSONObject(0)
            assertEquals("alone-1", listed.getString("sessionId"))
            assertEquals("", listed.getString("noteId"))
            assertEquals(2, listed.getJSONArray("frameAt").length())
            t.send("match", "sessionId" to "alone-1", "noteId" to "note-9", "noteTitle" to "Waves")
            assertEquals("alone-1", t.expect("matched").getString("sessionId"))
            t.send("sessions", "noteId" to "note-9")
            assertEquals(1, t.expect("sessions").getJSONArray("list").length())
            t.sendNotes("alone-1", notes)
            assertEquals("alone-1", t.expect("kept").getString("sessionId"))
            val (about, bytes) = recorder.kept["alone-1"]!!
            assertContentEquals(notes, bytes)
            assertEquals("Waves", about.title)
            assertEquals(0.6f, about.window!![1])
            assertEquals(0, recorder.videos["alone-1"]!!.length().compareTo(session.bytes), "The original is as it was")
            assertFalse(recorder.arrivingFile!!.exists())
            t.send("waiting")
            assertEquals(0, t.expect("waiting").getJSONArray("list").length())
        }
    }

    @Test fun aDamagedOrBrokenOffVideoWithNotesIsNotKept() {
        recorder.recordAlone("alone-1")
        val key = pairedKey()
        val notes = ByteArray(600_000) { (it * 13).toByte() }
        wifi(key).use { t ->
            t.sendNotes("alone-1", notes, sha = "0".repeat(64))
            assertEquals("damaged", t.expect("refused").getString("why"))
            // Too many bytes.
            t.sendNotes("alone-1", notes, size = 300_000)
            assertEquals("damaged", t.expect("refused").getString("why"))
        }
        wifi(key).use { t ->
            t.sendNotes("alone-1", notes, upTo = 300_000)
        }
        val end = System.currentTimeMillis() + 5_000
        while (recorder.arrivingFile!!.exists() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertFalse(recorder.arrivingFile!!.exists(), "Nothing half is left")
        assertTrue(recorder.kept.isEmpty())
        // The same connection goes on after a refusal, and a whole one is taken.
        wifi(key).use { t ->
            t.sendNotes("alone-1", notes, sha = "0".repeat(64))
            t.expect("refused")
            t.sendNotes("alone-1", notes)
            t.expect("kept")
        }
        assertContentEquals(notes, recorder.kept["alone-1"]!!.second)
    }

    @Test fun videosWithNotesAreRefusedOverBluetoothAndForUnknownSessions() {
        val key = pairedKey()
        recorder.recordAlone("alone-1")
        phone.connect(Road.BLUETOOTH).use { t ->
            t.sendNotes("alone-1", ByteArray(10))
            assertEquals("wifi-only", t.refused!!.getString("why"))
        }
        wifi(key).use { t ->
            t.sendNotes("nobody", ByteArray(10))
            assertEquals("not-found", t.refused!!.getString("why"))
            t.sendNotes("alone-1", ByteArray(10), size = LinkServer.MOST_BYTES + 1)
            assertEquals("storage-full", t.refused!!.getString("why"))
            t.send("match", "sessionId" to "nobody", "noteId" to "n", "noteTitle" to "x")
            assertEquals("not-found", t.expect("refused").getString("why"))
        }
    }

    @Test fun theTabletHearsOfASessionThatHeRecordedAlone() {
        wifi(pairedKey()).use { t ->
            t.send("status")
            t.expect("status")
            server.recorded(recorder.recordAlone("alone-2"))
            assertEquals("alone-2", t.expect("recorded").getJSONObject("session").getString("sessionId"))
        }
    }

    private fun statusUntil(t: PretendTablet, state: String): JSONObject {
        repeat(20) {
            val m = t.expect("status")
            if (m.getString("state") == state) return m
        }
        error("The phone never said $state")
    }

    private fun download(t: PretendTablet, id: String, from: Long): ByteArray {
        t.send("video", "sessionId" to id, "from" to from)
        val out = ByteArrayOutputStream()
        var at = from
        while (true) {
            val header = t.expect("chunk")
            assertEquals(at, header.getLong("from"))
            val bytes = assertNotNull(t.receiveBytes())
            out.write(bytes)
            at += bytes.size
            if (header.getBoolean("last")) return out.toByteArray()
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
