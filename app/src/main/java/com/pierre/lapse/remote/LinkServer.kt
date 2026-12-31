package com.pierre.lapse.remote

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The phone side of the link to Unbound (docs/LINK.md). Plain Kotlin and Java, no Android code, so
 * the whole conversation can be tested with a pretend tablet over ordinary sockets.
 *
 * Nothing here deletes or changes a session or a video. Videos are only ever read.
 */
class LinkServer(
    private val recorder: LinkRecorder,
    private val tablets: TabletStore,
    private val approver: Approver,
    private val tickMs: Long = 10_000,
    private val random: SecureRandom = SecureRandom(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val peers = CopyOnWriteArraySet<Peer>()
    @Volatile private var ticker: Thread? = null
    @Volatile private var lastState: LinkState? = null

    /** One connection from a tablet, over either road. */
    inner class Peer internal constructor(
        val road: Road,
        private val input: InputStream,
        private val output: OutputStream,
        private val close: () -> Unit,
        /** Bluetooth only: the address and name Android gives for the bonded tablet. */
        private val btAddress: String?,
        private val btName: String?,
        private val onUnlocked: () -> Unit = {},
    ) {
        private val writeLock = Any()
        @Volatile var tablet: Tablet? = if (btAddress != null) tablets.byAddress(btAddress) else null
            private set
        private var cipher: LinkCipher? = null
        @Volatile private var closed = false

        val allowed: Boolean get() = tablet != null && !closed

        internal fun run() {
            peers += this
            try {
                if (road == Road.WIFI && !unlockWifi()) return
                while (!closed) {
                    val frame = Framing.read(input) ?: return
                    val text = cipher?.open(frame) ?: frame
                    val message = try {
                        JSONObject(String(text, Charsets.UTF_8))
                    } catch (e: Exception) {
                        continue // Not JSON: ignored, like an unknown message.
                    }
                    handle(message)
                }
            } catch (e: Exception) {
                // A dropped connection or a broken message. Nothing else stops: a session goes on.
            } finally {
                shut()
            }
        }

        /** Wi-Fi: the first message shows which allowed tablet this is, by which key opens it. */
        private fun unlockWifi(): Boolean {
            val first = Framing.read(input) ?: return false
            for (t in tablets.all()) {
                val plain = LinkCipher.tryOpen(t.key, first, 0) ?: continue
                tablet = t
                cipher = LinkCipher(t.key, receivedSoFar = 1, random = random)
                onUnlocked()
                runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull()?.let(::handle)
                return true
            }
            return false
        }

        private fun handle(m: JSONObject) {
            val type = m.optString("type")
            if (type == "hello") return hello(m)
            // Only a tablet Pierre allowed gets an answer to anything else.
            if (tablet == null) {
                shut()
                return
            }
            when (type) {
                "status" -> sendStatus()
                "start" -> start(m)
                "pause" -> answer(recorder.pause())
                "resume" -> answer(recorder.resume())
                "stop" -> answer(recorder.stop())
                "sessions" -> sessions(m)
                "video" -> video(m)
                else -> Unit // Unknown types are ignored, so either app can be updated first.
            }
        }

        private fun hello(m: JSONObject) {
            val known = tablet
            val again = m.optBoolean("rekey", false) && known != null
            if (road == Road.WIFI || (known != null && !again)) {
                send(welcome(null))
                return
            }
            // A new tablet, or a known one that lost its key: only over Bluetooth, and only on Allow.
            val address = btAddress ?: return shut()
            val name = btName?.takeIf { it.isNotBlank() } ?: m.optString("device").take(60).ifBlank { "A tablet" }
            if (!approver.ask(name, again)) return shut()
            val t = Tablet(address, name, LinkCipher.newKey(random), now())
            tablets.save(t)
            tablet = t
            send(welcome(t.key))
        }

        private fun welcome(key: ByteArray?) = JSONObject().apply {
            put("type", "welcome")
            put("version", VERSION)
            put("device", recorder.deviceName())
            if (key != null) put("key", Base64.getEncoder().encodeToString(key))
        }

        private fun start(m: JSONObject) {
            val noteId = m.optString("noteId").take(MAX_TEXT)
            if (!m.has("noteId") || m.isNull("noteId") || noteId.isBlank()) {
                return refuse(Refusal(RefusalReason.NOT_FOUND, "Unbound did not say which note this session is for."))
            }
            val title = m.optString("noteTitle").takeIf { m.has("noteTitle") && !m.isNull("noteTitle") }
                ?.replace(Regex("\\p{Cntrl}"), " ")?.trim()?.take(MAX_TEXT)?.ifBlank { null } ?: "Untitled note"
            val minutes = if (m.has("minutes") && !m.isNull("minutes")) m.optInt("minutes", 0).takeIf { it in 1..600 } else null
            answer(recorder.start(noteId, title, minutes))
        }

        private fun answer(refusal: Refusal?) = if (refusal == null) sendStatus() else refuse(refusal)

        private fun refuse(r: Refusal) = send(JSONObject().put("type", "refused").put("why", r.why.wire).put("say", r.say))

        internal fun sendStatus() = send(statusJson(recorder.status()))

        private fun sessions(m: JSONObject) {
            val noteId = m.optString("noteId").take(MAX_TEXT)
            val list = JSONArray()
            if (noteId.isNotBlank()) {
                val found = recorder.finishedFor(noteId)
                found.forEachIndexed { i, s -> list.put(sessionJson(s, withTimes = i >= found.size - SESSIONS_WITH_TIMES)) }
            }
            send(JSONObject().put("type", "sessions").put("list", list))
        }

        private fun video(m: JSONObject) {
            if (road != Road.WIFI) {
                return refuse(Refusal(RefusalReason.WIFI_ONLY, "Videos only go over Wi-Fi. Put the phone and tablet on the same network, then try again."))
            }
            val id = m.optString("sessionId")
            val from = m.optLong("from", 0).coerceAtLeast(0)
            val file = recorder.videoOf(id)?.takeIf { it.isFile }
                ?: return refuse(Refusal(RefusalReason.NOT_FOUND, "That video is not on the phone."))
            RandomAccessFile(file, "r").use { raf ->
                val size = raf.length()
                if (from > size) return refuse(Refusal(RefusalReason.NOT_FOUND, "The video is shorter than where Unbound asked to go on from."))
                var at = from
                val buffer = ByteArray(CHUNK)
                do {
                    raf.seek(at)
                    val n = raf.read(buffer, 0, minOf(CHUNK.toLong(), size - at).toInt()).coerceAtLeast(0)
                    val last = at + n >= size
                    val header = JSONObject().put("type", "chunk").put("sessionId", id).put("from", at).put("last", last)
                    sendWithBytes(header, buffer.copyOf(n))
                    at += n
                } while (!last && !closed)
            }
        }

        internal fun send(json: JSONObject) = sendWithBytes(json, null)

        private fun sendWithBytes(json: JSONObject, bytes: ByteArray?) {
            synchronized(writeLock) {
                if (closed) return
                try {
                    writeFrame(json.toString().toByteArray(Charsets.UTF_8))
                    if (bytes != null) writeFrame(bytes)
                } catch (e: Exception) {
                    shut()
                }
            }
        }

        private fun writeFrame(plain: ByteArray) {
            Framing.write(output, cipher?.seal(plain) ?: plain)
        }

        fun shut() {
            if (closed) return
            closed = true
            peers -= this
            runCatching(close)
        }

        internal fun isFrom(address: String) = tablet?.address == address
    }

    /** Serves one Bluetooth connection until it ends. [address] and [name] come from Android's bonded device. */
    fun serveBluetooth(input: InputStream, output: OutputStream, address: String, name: String?, close: () -> Unit) =
        Peer(Road.BLUETOOTH, input, output, close, address, name).run()

    /**
     * Serves one Wi-Fi connection until it ends. Every message on it must be encrypted.
     * [onUnlocked] runs once the first message opened with an allowed tablet's key.
     */
    fun serveWifi(input: InputStream, output: OutputStream, close: () -> Unit, onUnlocked: () -> Unit = {}) =
        Peer(Road.WIFI, input, output, close, null, null, onUnlocked).run()

    /** Sends `status` to every connected tablet if the state changed. */
    fun stateMaybeChanged() {
        val status = recorder.status()
        if (status.state == lastState) return
        lastState = status.state
        broadcast(statusJson(status))
    }

    /** Sends `finished` to every connected tablet. Call only once the video and its SHA-256 are complete. */
    fun finished(session: FinishedSession) = broadcast(JSONObject().put("type", "finished").put("session", sessionJson(session)))

    /** Pierre removed a tablet: forget its key and end its connections. */
    fun removeTablet(address: String) {
        tablets.remove(address)
        peers.filter { it.isFrom(address) }.forEach { it.shut() }
    }

    val connectedTablets: List<String> get() = peers.filter { it.allowed }.mapNotNull { it.tablet?.name }.distinct()

    /** Status every [tickMs] while recording, so the tablet's clock never drifts far. */
    fun startTicker() {
        if (ticker != null) return
        ticker = Thread({
            try {
                while (!Thread.currentThread().isInterrupted) {
                    Thread.sleep(tickMs)
                    val status = recorder.status()
                    if (status.state == LinkState.RECORDING) broadcast(statusJson(status))
                    stateMaybeChanged()
                }
            } catch (e: InterruptedException) {
                // Stopped.
            }
        }, "lapse-link-ticker").apply { isDaemon = true; start() }
    }

    fun shutdown() {
        ticker?.interrupt()
        ticker = null
        peers.forEach { it.shut() }
    }

    private fun broadcast(json: JSONObject) = peers.filter { it.allowed }.forEach { it.send(json) }

    private fun statusJson(s: LinkStatus) = JSONObject().apply {
        put("type", "status")
        put("state", s.state.wire)
        put("elapsedMs", s.elapsedMs)
        put("targetMs", s.targetMs ?: JSONObject.NULL)
        put("sessionId", s.sessionId ?: JSONObject.NULL)
        put("noteId", s.noteId ?: JSONObject.NULL)
    }

    companion object {
        const val VERSION = 1
        const val SERVICE_NAME = "Lapse link"
        const val BLUETOOTH_UUID = "6f1c2b7e-3a54-4d0b-9c1e-5a7d2f80b9a1"
        const val NSD_TYPE = "_lapse-link._tcp"

        /** Video bytes per chunk. Well under the 1 MB frame limit, even with encryption. */
        const val CHUNK = 256 * 1024
        private const val MAX_TEXT = 200
        private const val SESSIONS_WITH_TIMES = 100

        /** The messages of a road are at most 1 MB, so only the newest sessions carry the times of their pictures. */
        fun sessionJson(s: FinishedSession, withTimes: Boolean = true) = JSONObject().apply {
            put("sessionId", s.sessionId)
            put("noteId", s.noteId)
            put("title", s.title)
            put("startedAt", s.startedAt)
            put("focusedMs", s.focusedMs)
            put("videoMs", s.videoMs)
            put("bytes", s.bytes)
            put("sha256", s.sha256 ?: JSONObject.NULL)
            put("width", s.width)
            put("height", s.height)
            if (withTimes && s.frameAt.isNotEmpty()) put("frameAt", JSONArray().also { times -> s.frameAt.forEach { times.put(it) } })
        }

        /** The TXT record `id`: the first 8 hex characters of the key's SHA-256. */
        fun nsdId(key: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(key).take(4).joinToString("") { "%02x".format(it) }
    }
}
