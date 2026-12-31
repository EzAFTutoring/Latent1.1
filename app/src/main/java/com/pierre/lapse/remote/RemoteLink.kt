package com.pierre.lapse.remote

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.pierre.lapse.data.NotesVideo
import com.pierre.lapse.data.Session
import com.pierre.lapse.data.SessionMode
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.media.TimelapseBuilder
import com.pierre.lapse.media.VideoExporter
import com.pierre.lapse.ui.Phase
import com.pierre.lapse.ui.RecordViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A question for Pierre: "Let this tablet control Lapse?" */
class ApprovalRequest(val tabletName: String, val again: Boolean, internal val answer: CompletableFuture<Boolean>) {
    fun allow() = answer.complete(true)
    fun deny() = answer.complete(false)
}

/**
 * Runs the link to Unbound while Connect to Unbound is on: a Bluetooth listener for bonded tablets,
 * and a Wi-Fi listener announced on the local network. Nothing here runs, listens or asks for a
 * permission while the setting is off.
 *
 * Android does not let an app start the camera from the background, so a session can only be
 * started while Lapse is on screen. Lapse never tries to get around that.
 */
@SuppressLint("MissingPermission") // Every Bluetooth call checks hasBluetoothPermission first.
object RemoteLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context

    @Volatile private var server: LinkServer? = null
    @Volatile private var btSocket: BluetoothServerSocket? = null
    @Volatile private var tcpSocket: ServerSocket? = null
    private val nsdRegistrations = mutableListOf<NsdManager.RegistrationListener>()
    private var watchJob: Job? = null
    private val wifiConnections = AtomicInteger()

    @Volatile private var vm: RecordViewModel? = null
    @Volatile private var visible = false
    @Volatile private var showRecorder: () -> Unit = {}

    private val _approval = MutableStateFlow<ApprovalRequest?>(null)
    val approval: StateFlow<ApprovalRequest?> = _approval.asStateFlow()

    private val _connected = MutableStateFlow<List<String>>(emptyList())
    val connected: StateFlow<List<String>> = _connected.asStateFlow()

    /** One plain line for Settings: what the link is doing. */
    private val _summary = MutableStateFlow("")
    val summary: StateFlow<String> = _summary.asStateFlow()
    @Volatile private var btLine = ""
    @Volatile private var wifiLine = ""

    val running: Boolean get() = server != null

    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
        RemoteSettings.init(app)
        RemoteNotes.init(app)
    }

    fun hasBluetoothPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // ---- The Record screen tells the link what it can do ----

    fun attach(recordVm: RecordViewModel, onShowRecorder: () -> Unit) {
        vm = recordVm
        showRecorder = onShowRecorder
        stateChanged()
    }

    fun detach(recordVm: RecordViewModel) {
        if (vm === recordVm) vm = null
        stateChanged()
    }

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
        stateChanged()
    }

    fun stateChanged() {
        server?.stateMaybeChanged()
        _connected.value = server?.connectedTablets.orEmpty()
    }

    // ---- On and off ----

    @Synchronized
    fun turnOn() {
        // A tablet that came through his Drive needs only Wi-Fi, so then no Bluetooth permission either.
        val bluetooth = RemoteSettings.on.value && hasBluetoothPermission(app)
        if (server != null || (!bluetooth && !RemoteSettings.drive.value)) return
        val s = LinkServer(Recorder, RemoteTablets.of(app), ::ask)
        server = s
        s.startTicker()
        if (bluetooth) startBluetooth(s)
        startWifi(s)
        watchFinished(s)
        watchRecorded(s)
        scope.launch { RemoteTablets.of(app).list.collect { announceOnWifi() } }.also { watchers += it }
        // Which tablets are connected and allowed, for the Ready screen.
        scope.launch {
            while (true) {
                _connected.value = server?.connectedTablets.orEmpty()
                kotlinx.coroutines.delay(1_000)
            }
        }.also { watchers += it }
    }

    private val watchers = mutableListOf<Job>()

    @Synchronized
    fun turnOff() {
        val s = server ?: return
        server = null
        watchers.forEach { it.cancel() }
        watchers.clear()
        watchJob?.cancel()
        unannounce()
        runCatching { btSocket?.close() }
        runCatching { tcpSocket?.close() }
        btSocket = null
        tcpSocket = null
        s.shutdown()
        _approval.value?.deny()
        _connected.value = emptyList()
        btLine = ""
        wifiLine = ""
        _summary.value = ""
    }

    /** After one of the two switches changed. */
    fun restart() {
        turnOff()
        turnOn()
    }

    fun removeTablet(address: String) {
        val s = server
        if (s != null) s.removeTablet(address) else RemoteTablets.of(app).remove(address)
        stateChanged()
    }

    private fun setLines(bt: String? = null, wifi: String? = null) {
        if (bt != null) btLine = bt
        if (wifi != null) wifiLine = wifi
        _summary.value = listOf(btLine, wifiLine).filter { it.isNotBlank() }.joinToString(" ")
    }

    // ---- Bluetooth: pairing and the slow road ----

    private fun startBluetooth(s: LinkServer) = thread(name = "lapse-link-bt", isDaemon = true) {
        while (server === s) {
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null) {
                setLines(bt = "This phone has no Bluetooth.")
                return@thread
            }
            if (!adapter.isEnabled) {
                setLines(bt = "Bluetooth is off.")
                Thread.sleep(5_000)
                continue
            }
            try {
                // Secure RFCOMM: Android only lets a paired, encrypted device in.
                val listener = adapter.listenUsingRfcommWithServiceRecord(LinkServer.SERVICE_NAME, UUID.fromString(LinkServer.BLUETOOTH_UUID))
                btSocket = listener
                setLines(bt = "Waiting for the tablet over Bluetooth.")
                while (server === s) {
                    val socket = listener.accept()
                    val device = socket.remoteDevice
                    if (device.bondState != BluetoothDevice.BOND_BONDED) {
                        runCatching { socket.close() }
                        continue
                    }
                    thread(name = "lapse-link-bt-peer", isDaemon = true) {
                        s.serveBluetooth(socket.inputStream, socket.outputStream, device.address, device.name) { socket.close() }
                        stateChanged()
                    }
                    Thread.sleep(200)
                    stateChanged()
                }
            } catch (e: Exception) {
                runCatching { btSocket?.close() }
                btSocket = null
                if (server === s) {
                    setLines(bt = "Bluetooth stopped. Trying again.")
                    Thread.sleep(3_000)
                }
            }
        }
    }

    // ---- Wi-Fi: the fast road, encrypted with each tablet's key ----

    private fun startWifi(s: LinkServer) = thread(name = "lapse-link-wifi", isDaemon = true) {
        try {
            val listener = ServerSocket(0)
            tcpSocket = listener
            main.post { announceOnWifi() }
            while (server === s) {
                val socket: Socket = listener.accept()
                if (wifiConnections.incrementAndGet() > MAX_WIFI_CONNECTIONS) {
                    wifiConnections.decrementAndGet()
                    runCatching { socket.close() }
                    continue
                }
                // A stranger on the network gets 15 seconds to prove it has a key, then it is cut off.
                socket.soTimeout = 15_000
                thread(name = "lapse-link-wifi-peer", isDaemon = true) {
                    try {
                        s.serveWifi(socket.getInputStream(), socket.getOutputStream(), { socket.close() }) { socket.soTimeout = 0 }
                    } finally {
                        wifiConnections.decrementAndGet()
                        stateChanged()
                    }
                }
                Thread.sleep(200)
                stateChanged()
            }
        } catch (e: Exception) {
            if (server === s) setLines(wifi = "Wi-Fi is not available, so videos can't be sent.")
        }
    }

    /** One announcement per allowed tablet, each with only its own short ID. */
    @Synchronized
    private fun announceOnWifi() {
        unannounce()
        val port = tcpSocket?.localPort ?: return
        if (server == null) return
        val nsd = app.getSystemService(NsdManager::class.java) ?: return
        val tablets = RemoteTablets.of(app).all()
        if (tablets.isEmpty()) {
            setLines(wifi = "")
            return
        }
        tablets.forEach { t ->
            val id = LinkServer.nsdId(t.key)
            val info = NsdServiceInfo().apply {
                serviceName = "Lapse $id"
                serviceType = LinkServer.NSD_TYPE
                setPort(port)
                setAttribute("id", id)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = setLines(wifi = "Ready on Wi-Fi.")
                override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = setLines(wifi = "Wi-Fi announcement failed, so the tablet may only find the phone over Bluetooth.")
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            }
            runCatching {
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
                nsdRegistrations += listener
            }
        }
    }

    @Synchronized
    private fun unannounce() {
        val nsd = app.getSystemService(NsdManager::class.java)
        nsdRegistrations.forEach { runCatching { nsd?.unregisterService(it) } }
        nsdRegistrations.clear()
    }

    // ---- Asking Pierre ----

    private val askLock = Any()

    internal fun ask(tabletName: String, again: Boolean): Boolean {
        // Only with Lapse on screen, where Pierre can see the question.
        if (!visible) return false
        synchronized(askLock) {
            val request = ApprovalRequest(tabletName, again, CompletableFuture())
            _approval.value = request
            return try {
                request.answer.get(60, TimeUnit.SECONDS)
            } catch (e: Exception) {
                false
            } finally {
                if (_approval.value === request) _approval.value = null
            }
        }
    }

    // ---- Finished sessions ----

    /** Measures a session's video once it is saved, then sends `finished`. Reads the video, never writes it. */
    private fun watchFinished(s: LinkServer) {
        watchJob?.cancel()
        watchJob = scope.launch {
            combine(SessionStore.sessions, RemoteNotes.notes) { sessions, notes ->
                sessions.filter { notes[it.id]?.measured == false }.map { it.id }
            }.collect { ids ->
                for (id in ids) {
                    val info = kotlinx.coroutines.withContext(Dispatchers.IO) { measure(id) } ?: continue
                    if (server === s) s.finished(info)
                }
            }
        }
    }

    /** Fills in and keeps the video's facts. Null if the session is not linked to a note. */
    private fun measure(sessionId: String): FinishedSession? {
        val note = RemoteNotes.get(sessionId) ?: return null
        val session = SessionStore.get(sessionId) ?: return null
        val measured = if (note.measured) note else factsOf(session, note).also { facts -> RemoteNotes.change(sessionId) { facts } }
        return finished(session, measured)
    }

    /** Reads the video of a session, and never writes it. */
    private fun factsOf(session: Session, note: RemoteNote): RemoteNote {
        val video = session.videoPath?.let(::File)?.takeIf { it.isFile }
        var width = 0
        var height = 0
        var ms = 0L
        if (video != null) {
            runCatching {
                MediaMetadataRetriever().apply {
                    setDataSource(video.path)
                    width = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    release()
                }
            }
        }
        return note.copy(
            sha256 = video?.let { runCatching { VideoHash.sha256(it) }.getOrNull() },
            bytes = video?.length() ?: 0,
            width = width,
            height = height,
            videoMs = ms,
            measured = true,
        )
    }

    private fun finished(session: Session, facts: RemoteNote) = FinishedSession(
        session.id, facts.noteId, facts.title, session.startedAt, session.focusMs,
        facts.videoMs, facts.bytes, facts.sha256, facts.width, facts.height, session.frameAtMs, facts.notesAt > 0,
    )

    // ---- Sessions that he started on the phone ----

    /** What was measured of sessions that belong to no note yet. */
    private val freeFacts = java.util.concurrent.ConcurrentHashMap<String, RemoteNote>()

    private fun isRecent(session: Session) = System.currentTimeMillis() - session.startedAt < RECENT_MS

    /** Newest first. Nothing while he has that turned off. */
    private fun freeSessions(): List<FinishedSession> {
        if (!RemoteSettings.alsoOwn.value) return emptyList()
        return SessionStore.sessions.value.filter { it.hasVideo && isRecent(it) && RemoteNotes.get(it.id) == null }.take(MOST_WAITING)
            .map { finished(it, freeFacts.getOrPut(it.id) { factsOf(it, RemoteNote("", "")) }) }.filter { it.bytes > 0 }
    }

    /** Tells the tablet about each session that he finishes on the phone, so that his notes come into it right away. */
    private fun watchRecorded(s: LinkServer) {
        val before = SessionStore.sessions.value.mapTo(HashSet()) { it.id }
        scope.launch {
            SessionStore.sessions.collect { all ->
                val fresh = all.filter { before.add(it.id) }
                if (fresh.isEmpty()) return@collect
                val told = kotlinx.coroutines.withContext(Dispatchers.IO) { freeSessions().filter { free -> fresh.any { it.id == free.sessionId } } }
                if (server === s) told.forEach(s::recorded)
            }
        }.also { watchers += it }
    }

    /** Puts a video with his notes beside the original. */
    private fun keep(about: NotesAbout, arrived: File): Refusal? {
        val session = SessionStore.get(about.sessionId) ?: return Refusal(RefusalReason.NOT_FOUND, "That session is not on the phone any more.")
        val folder = SessionStore.sessionsDir()
        val at = System.currentTimeMillis()
        val video = NotesVideo.video(folder, session.id, at)
        val frames = VideoExporter.frameCount(arrived.path, 0)
        if (frames < 1 || !arrived.renameTo(video)) return Refusal(RefusalReason.DAMAGED, "The video with your notes could not be kept.")
        runCatching { TimelapseBuilder.thumbOf(video, NotesVideo.thumb(folder, session.id, at), session.landscape) }
        val note = RemoteNotes.get(session.id) ?: (freeFacts[session.id] ?: factsOf(session, RemoteNote("", ""))).copy(noteId = about.noteId, title = about.title)
        RemoteNotes.put(session.id, note.copy(notesAt = at, notesFrames = frames, corner = NotesVideo.cornerBeside(about.window).name, showsOriginal = false))
        // Only now, so that something always shows.
        NotesVideo.files(folder, session.id, but = at).forEach { it.delete() }
        return null
    }

    // ---- The Record screen, as the link sees it ----

    /** Every finished session that Unbound may know about, for the road through his Google Drive. */
    internal fun finishedSessions(): List<FinishedSession> = RemoteNotes.notes.value.keys.mapNotNull { measure(it) } + freeSessions()

    internal object Recorder : LinkRecorder {
        override fun status(): LinkStatus {
            val model = vm ?: return LinkStatus(LinkState.CLOSED)
            val st = model.state.value
            val id = model.currentSessionId
            val state = when (st.phase) {
                Phase.RUNNING -> LinkState.RECORDING
                Phase.PAUSED -> LinkState.PAUSED
                Phase.SAVING -> LinkState.SAVING
                Phase.IDLE -> if (visible) LinkState.READY else LinkState.CLOSED
            }
            val target = if (st.active && st.mode == SessionMode.GOAL) st.goalMin * 60_000L else null
            return LinkStatus(state, if (st.active) st.focusMs else 0, target, if (st.active) id else null, if (st.active) RemoteNotes.get(id)?.noteId else null)
        }

        override fun start(noteId: String, title: String, minutes: Int?): Refusal? = onMain {
            val model = vm
            val st = model?.state?.value
            when {
                model == null || st == null || !visible -> Refusal(RefusalReason.NOT_READY, "Open Lapse on the phone and leave it on screen, then try again.")
                st.active || st.phase == Phase.SAVING -> Refusal(RefusalReason.BUSY, "A session is already running on the phone.")
                st.cameraOn && ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ->
                    Refusal(RefusalReason.NO_CAMERA, "Lapse is not allowed to use the camera. Open Lapse on the phone and allow it.")
                app.filesDir.usableSpace < MIN_FREE_BYTES -> Refusal(RefusalReason.STORAGE_FULL, "The phone has less than 500 MB free, so Lapse can't record.")
                else -> {
                    showRecorder()
                    if (minutes != null) {
                        model.setMode(SessionMode.GOAL)
                        model.setGoalMin(minutes)
                    }
                    model.start()
                    val id = model.currentSessionId
                    if (id == null) Refusal(RefusalReason.NOT_READY, "Lapse could not start the session. Try again on the phone.")
                    else {
                        RemoteNotes.put(id, RemoteNote(noteId, title))
                        null
                    }
                }
            }
        }

        override fun pause(): Refusal? = onMain {
            vm?.pause()
            null
        }

        override fun resume(): Refusal? = onMain {
            val model = vm
            when {
                model == null || model.state.value.phase != Phase.PAUSED -> null
                !visible -> Refusal(RefusalReason.NOT_READY, "Open Lapse on the phone to go on recording.")
                else -> {
                    showRecorder()
                    model.resume()
                    null
                }
            }
        }

        override fun stop(): Refusal? = onMain {
            if (vm?.state?.value?.active == true) vm?.finish(save = true)
            null
        }

        override fun finishedFor(noteId: String): List<FinishedSession> =
            RemoteNotes.notes.value.filter { it.value.noteId == noteId }.keys
                .mapNotNull { measure(it) }.sortedBy { it.startedAt }

        override fun videoOf(sessionId: String): File? {
            // Only sessions that belong to a note, or that Unbound may look for one for.
            if (RemoteNotes.get(sessionId) == null && !RemoteSettings.alsoOwn.value) return null
            return SessionStore.get(sessionId)?.videoPath?.let(::File)?.takeIf { it.isFile }
        }

        override fun waiting(): List<FinishedSession> =
            (RemoteNotes.notes.value.filter { it.value.notesAt == 0L }.keys.mapNotNull { id -> SessionStore.get(id)?.takeIf { it.hasVideo && isRecent(it) }?.let { measure(id) } } + freeSessions())
                .filter { it.bytes > 0 }.sortedByDescending { it.startedAt }.take(MOST_WAITING)

        override fun match(sessionId: String, noteId: String, title: String): Refusal? {
            val session = SessionStore.get(sessionId) ?: return Refusal(RefusalReason.NOT_FOUND, "That session is not on the phone any more.")
            if (RemoteNotes.get(sessionId) == null) RemoteNotes.put(sessionId, (freeFacts[sessionId] ?: factsOf(session, RemoteNote("", ""))).copy(noteId = noteId, title = title))
            // Started from one note and written in another: until his notes are in the video, that can still change.
            else RemoteNotes.change(sessionId) { if (it.notesAt == 0L) it.copy(noteId = noteId, title = title) else it }
            return null
        }

        override fun placeForNotes(sessionId: String): File? =
            SessionStore.get(sessionId)?.takeIf { it.hasVideo }?.let { File(SessionStore.sessionsDir(), "arriving-$sessionId.mp4") }

        override fun keepNotes(about: NotesAbout, arrived: File): Refusal? = keep(about, arrived)

        override fun deviceName(): String =
            Settings.Global.getString(app.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    /** Runs on the main thread, where the Record screen lives, and waits up to 5 seconds. */
    private fun onMain(block: () -> Refusal?): Refusal? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Refusal? = Refusal(RefusalReason.NOT_READY, "Lapse did not answer in time. Look at the phone and try again.")
        val done = CountDownLatch(1)
        main.post {
            try {
                result = block()
            } finally {
                done.countDown()
            }
        }
        done.await(5, TimeUnit.SECONDS)
        return result
    }

    private const val MAX_WIFI_CONNECTIONS = 6
    private const val RECENT_MS = 14 * 24 * 60 * 60_000L
    private const val MOST_WAITING = 12
    private const val MIN_FREE_BYTES = 500L * 1024 * 1024
}
