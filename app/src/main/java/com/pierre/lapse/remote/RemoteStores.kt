package com.pierre.lapse.remote

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/** Writes a file whole, through a temporary file, so a crash never leaves half of it. */
private fun File.writeSafely(text: String) {
    val tmp = File(parentFile, "$name.tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(this)) {
        writeText(text)
        tmp.delete()
    }
}

/**
 * Whether Connect to Unbound is on. Off until Pierre turns it on. Kept apart from Lapse's other
 * settings, so this feature can never change them.
 */
object RemoteSettings {
    private const val FILE = "lapse_remote"
    private const val KEY_ON = "connect_to_unbound"

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()
    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        _on.value = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)
        loaded = true
    }

    fun set(context: Context, on: Boolean) {
        _on.value = on
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }
}

/**
 * Tablets Pierre allowed, with their keys. Kept in the app's no-backup folder, so the keys never
 * leave the phone in a cloud backup.
 */
class RemoteTablets private constructor(private val file: File) : TabletStore {
    private val lock = Any()
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<Tablet>> = _list.asStateFlow()

    override fun all(): List<Tablet> = _list.value
    override fun byAddress(address: String): Tablet? = _list.value.firstOrNull { it.address == address }

    override fun save(tablet: Tablet) = change { list -> list.filterNot { it.address == tablet.address } + tablet }
    override fun remove(address: String) = change { list -> list.filterNot { it.address == address } }

    private fun change(transform: (List<Tablet>) -> List<Tablet>) {
        synchronized(lock) {
            val next = transform(_list.value)
            _list.value = next
            val arr = JSONArray()
            next.forEach { t ->
                arr.put(JSONObject().put("address", t.address).put("name", t.name)
                    .put("key", Base64.getEncoder().encodeToString(t.key)).put("addedAt", t.addedAt))
            }
            file.writeSafely(arr.toString())
        }
    }

    private fun load(): List<Tablet> = try {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val key = Base64.getDecoder().decode(o.getString("key"))
                if (key.size != LinkCipher.KEY_BYTES) null
                else Tablet(o.getString("address"), o.optString("name", "Tablet"), key, o.optLong("addedAt"))
            }.getOrNull()
        }
    } catch (e: Exception) {
        emptyList()
    }

    companion object {
        @Volatile private var instance: RemoteTablets? = null

        fun of(context: Context): RemoteTablets = instance ?: synchronized(this) {
            instance ?: RemoteTablets(File(context.applicationContext.noBackupFilesDir, "remote_tablets.json")).also { instance = it }
        }
    }
}

/** What Lapse keeps about a session that the tablet started. The session and its video stay as they are. */
data class RemoteNote(
    val noteId: String,
    val title: String,
    val sha256: String? = null,
    val bytes: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val videoMs: Long = 0,
    /** True once the video's facts are measured and `finished` could go out. */
    val measured: Boolean = false,
)

/**
 * Which note each session was started for, in remote_sessions.json next to sessions.json. Kept
 * separately, so sessions.json is never rewritten by this feature. Deleting this file only loses
 * the note names, never a session or a video.
 */
object RemoteNotes {
    private val lock = Any()
    private var file: File? = null
    private val _notes = MutableStateFlow<Map<String, RemoteNote>>(emptyMap())
    val notes: StateFlow<Map<String, RemoteNote>> = _notes.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (file != null) return
            val f = File(context.applicationContext.filesDir, "remote_sessions.json")
            file = f
            _notes.value = load(f)
        }
    }

    fun get(sessionId: String?): RemoteNote? = sessionId?.let { _notes.value[it] }

    fun put(sessionId: String, note: RemoteNote) = change { it + (sessionId to note) }

    private fun change(transform: (Map<String, RemoteNote>) -> Map<String, RemoteNote>) {
        synchronized(lock) {
            val f = file ?: return
            val next = transform(_notes.value)
            _notes.value = next
            val o = JSONObject()
            next.forEach { (id, n) ->
                o.put(id, JSONObject().apply {
                    put("noteId", n.noteId)
                    put("title", n.title)
                    put("sha256", n.sha256 ?: JSONObject.NULL)
                    put("bytes", n.bytes)
                    put("width", n.width)
                    put("height", n.height)
                    put("videoMs", n.videoMs)
                    put("measured", n.measured)
                })
            }
            f.writeSafely(o.toString())
        }
    }

    private fun load(f: File): Map<String, RemoteNote> {
        if (!f.exists()) return emptyMap()
        return try {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { id ->
                val n = o.optJSONObject(id) ?: return@mapNotNull null
                id to RemoteNote(
                    noteId = n.optString("noteId"),
                    title = n.optString("title"),
                    sha256 = if (n.isNull("sha256")) null else n.optString("sha256").ifBlank { null },
                    bytes = n.optLong("bytes"),
                    width = n.optInt("width"),
                    height = n.optInt("height"),
                    videoMs = n.optLong("videoMs"),
                    measured = n.optBoolean("measured"),
                )
            }.toMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }
}
