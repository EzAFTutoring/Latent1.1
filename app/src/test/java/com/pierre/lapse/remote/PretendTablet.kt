package com.pierre.lapse.remote

import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** A pretend phone recorder with the same rules as Lapse's Record screen. */
class FakeRecorder(private val dir: File) : LinkRecorder {
    @Volatile var open = true
    @Volatile var camera = true
    @Volatile var storageFull = false
    @Volatile var state = LinkState.READY
    @Volatile var elapsed = 0L
    @Volatile var target: Long? = null
    @Volatile var sessionId: String? = null
    @Volatile var noteId: String? = null
    private var title = ""
    private var startedAt = 0L
    private var count = 0
    val finished = mutableListOf<FinishedSession>()
    val videos = ConcurrentHashMap<String, File>()
    var lastServer: LinkServer? = null

    override fun status(): LinkStatus {
        val shown = if (state == LinkState.READY && !open) LinkState.CLOSED else state
        return LinkStatus(shown, elapsed, target, sessionId, noteId)
    }

    @Synchronized override fun start(noteId: String, title: String, minutes: Int?): Refusal? {
        if (state == LinkState.RECORDING || state == LinkState.PAUSED || state == LinkState.SAVING) return Refusal(RefusalReason.BUSY, "A session is already running on the phone.")
        if (!open) return Refusal(RefusalReason.NOT_READY, "Open Lapse on the phone first.")
        if (!camera) return Refusal(RefusalReason.NO_CAMERA, "Lapse can't use the camera.")
        if (storageFull) return Refusal(RefusalReason.STORAGE_FULL, "The phone is almost full.")
        state = LinkState.RECORDING
        sessionId = "session-${++count}"
        this.noteId = noteId
        this.title = title
        target = minutes?.let { it * 60_000L }
        elapsed = 0
        startedAt = 1_767_000_000_000L + count
        lastServer?.stateMaybeChanged()
        return null
    }

    @Synchronized override fun pause(): Refusal? {
        if (state == LinkState.RECORDING) state = LinkState.PAUSED
        lastServer?.stateMaybeChanged()
        return null
    }

    @Synchronized override fun resume(): Refusal? {
        if (state == LinkState.PAUSED) {
            if (!open) return Refusal(RefusalReason.NOT_READY, "Open Lapse on the phone to go on recording.")
            state = LinkState.RECORDING
        }
        lastServer?.stateMaybeChanged()
        return null
    }

    @Synchronized override fun stop(): Refusal? {
        val id = sessionId ?: return null
        if (state != LinkState.RECORDING && state != LinkState.PAUSED) return null
        elapsed += 1234
        val video = File(dir, "$id.mp4").apply { writeBytes(ByteArray(600_000 + count) { (it * 31 + count).toByte() }) }
        videos[id] = video
        val session = FinishedSession(id, noteId!!, title, startedAt, elapsed, 5_000, video.length(), VideoHash.sha256(video), 1080, 1440)
        finished += session
        state = LinkState.READY
        sessionId = null
        noteId = null
        target = null
        lastServer?.stateMaybeChanged()
        lastServer?.finished(session)
        return null
    }

    override fun finishedFor(noteId: String) = synchronized(this) { finished.filter { it.noteId == noteId } }
    override fun videoOf(sessionId: String): File? = videos[sessionId]
    override fun deviceName() = "Pixel test"

    /** A session that he started on the phone himself. */
    @Synchronized fun recordAlone(id: String): FinishedSession {
        val video = File(dir, "$id.mp4").apply { writeBytes(ByteArray(300_000) { (it * 7).toByte() }) }
        videos[id] = video
        return FinishedSession(id, "", "", 1_767_000_100_000L, 60_000, 5_000, video.length(), VideoHash.sha256(video), 720, 960, listOf(0, 1_000)).also { finished += it }
    }

    val kept = ConcurrentHashMap<String, Pair<NotesAbout, ByteArray>>()
    @Volatile var arrivingFile: File? = null
    override fun waiting() = synchronized(this) { finished.filter { !it.hasNotes }.sortedByDescending { it.startedAt } }
    @Synchronized override fun match(sessionId: String, noteId: String, title: String): Refusal? {
        val i = finished.indexOfFirst { it.sessionId == sessionId }
        if (i < 0) return Refusal(RefusalReason.NOT_FOUND, "That session is not on the phone any more.")
        if (finished[i].noteId.isEmpty()) finished[i] = finished[i].copy(noteId = noteId, title = title)
        return null
    }
    override fun placeForNotes(sessionId: String): File? =
        if (videos.containsKey(sessionId)) File(dir, "arriving-$sessionId.mp4").also { arrivingFile = it } else null
    @Synchronized override fun keepNotes(about: NotesAbout, arrived: File): Refusal? {
        kept[about.sessionId] = about to arrived.readBytes()
        val i = finished.indexOfFirst { it.sessionId == about.sessionId }
        finished[i] = finished[i].copy(hasNotes = true)
        return null
    }
}

class MemoryTablets : TabletStore {
    private val map = ConcurrentHashMap<String, Tablet>()
    override fun all() = map.values.toList()
    override fun byAddress(address: String) = map[address]
    override fun save(tablet: Tablet) { map[tablet.address] = tablet }
    override fun remove(address: String) { map.remove(address) }
}

/** Runs a [LinkServer] behind a local socket, as either road. */
class TestPhone(val server: LinkServer) {
    private val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    @Volatile var bluetoothAddress = "AA:BB:CC:DD:EE:01"
    @Volatile var road = Road.BLUETOOTH

    init {
        thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                val r = road
                val address = bluetoothAddress
                thread(isDaemon = true) {
                    if (r == Road.BLUETOOTH) server.serveBluetooth(socket.getInputStream(), socket.getOutputStream(), address, "Galaxy Tab S11") { socket.close() }
                    else server.serveWifi(socket.getInputStream(), socket.getOutputStream(), close = { socket.close() })
                }
            }
        }
    }

    fun connect(road: Road, key: ByteArray? = null, address: String = "AA:BB:CC:DD:EE:01"): PretendTablet {
        this.road = road
        bluetoothAddress = address
        return PretendTablet(Socket(InetAddress.getLoopbackAddress(), listener.localPort), key?.let { LinkCipher(it) })
    }

    fun close() = listener.close()
}

/** What Unbound will do on the tablet, written as simply as possible. */
class PretendTablet(private val socket: Socket, private val cipher: LinkCipher?) : AutoCloseable {
    init {
        socket.soTimeout = 3000
    }

    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    val sentFrames = mutableListOf<ByteArray>()

    /** What the phone said instead of `go`. */
    var refused: JSONObject? = null

    fun send(json: JSONObject) = sendRaw(json.toString().toByteArray(Charsets.UTF_8))

    fun send(type: String, vararg fields: Pair<String, Any?>) =
        send(JSONObject().put("type", type).apply { fields.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } })

    fun sendRaw(plain: ByteArray) {
        val frame = cipher?.seal(plain) ?: plain
        sentFrames += frame
        Framing.write(output, frame)
    }

    fun sendFrameAsIs(frame: ByteArray) = Framing.write(output, frame)

    /** Bytes with no framing at all, to test a bad length. */
    fun writeRaw(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    /** The next message, or null if the phone closed the connection. */
    fun receive(): JSONObject? = receiveBytes()?.let { JSONObject(String(it, Charsets.UTF_8)) }

    fun receiveBytes(): ByteArray? = try {
        Framing.read(input)?.let { cipher?.open(it) ?: it }
    } catch (e: java.io.IOException) {
        null
    }

    /** The next message of this type, skipping pushed `status` messages in between. */
    fun expect(type: String): JSONObject {
        repeat(20) {
            val m = receive() ?: error("The phone closed the connection while waiting for $type")
            if (m.getString("type") == type) return m
            if (m.getString("type") != "status") error("Expected $type but got $m")
        }
        error("No $type")
    }

    fun closedByPhone(): Boolean = receive() == null

    fun pair(): ByteArray {
        send("hello", "version" to 1, "app" to "Unbound", "device" to "Galaxy Tab S11")
        val welcome = expect("welcome")
        return Base64.getDecoder().decode(welcome.getString("key"))
    }

    override fun close() = socket.close()
}
