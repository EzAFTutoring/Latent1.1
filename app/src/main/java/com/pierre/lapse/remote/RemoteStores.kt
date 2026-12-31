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
 * Whether Connect to Unbound is on, and whether Unbound may find Lapse through his Google Drive. Both
 * are off until Pierre turns them on. Kept apart from Lapse's other settings, so this feature can
 * never change them.
 */
object RemoteSettings {
    private const val FILE = "lapse_remote"
    private const val KEY_ON = "connect_to_unbound"
    private const val KEY_DRIVE = "through_google_drive"
    private const val KEY_OWN = "also_started_here"
    private const val KEY_PHONE = "phone_id"

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()
    private val _drive = MutableStateFlow(false)
    val drive: StateFlow<Boolean> = _drive.asStateFlow()

    /** Unbound may also put his notes into sessions that he starts on the phone. On, and it matters only while one of the two above is on. */
    private val _alsoOwn = MutableStateFlow(true)
    val alsoOwn: StateFlow<Boolean> = _alsoOwn.asStateFlow()
    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val saved = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _on.value = saved.getBoolean(KEY_ON, false)
        _drive.value = saved.getBoolean(KEY_DRIVE, false)
        _alsoOwn.value = saved.getBoolean(KEY_OWN, true)
        loaded = true
    }

    fun set(context: Context, on: Boolean) {
        _on.value = on
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }

    fun setDrive(context: Context, on: Boolean) {
        _drive.value = on
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_DRIVE, on).apply()
    }

    fun setAlsoOwn(context: Context, on: Boolean) {
        _alsoOwn.value = on
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_OWN, on).apply()
    }

    /** What this phone is called in his Drive. A random number, made once. */
    fun phoneId(context: Context): String {
        val saved = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return saved.getString(KEY_PHONE, null) ?: java.util.UUID.randomUUID().toString().take(8).also { saved.edit().putString(KEY_PHONE, it).apply() }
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
    /** When the video with his notes came from Unbound, or 0. It is in the name of its files, see NotesVideo. */
    val notesAt: Long = 0,
    val notesFrames: Int = 0,
    /** Where the timer goes in it. */
    val corner: String? = null,
    /** He wants to see this session as it was filmed. */
    val showsOriginal: Boolean = false,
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

    /** For the screens, which may come before the link was ever used. */
    fun of(context: Context): StateFlow<Map<String, RemoteNote>> {
        init(context)
        return notes
    }

    fun get(sessionId: String?): RemoteNote? = sessionId?.let { _notes.value[it] }

    fun put(sessionId: String, note: RemoteNote) = change { it + (sessionId to note) }

    /** Only if the session belongs to a note. */
    fun change(sessionId: String, use: (RemoteNote) -> RemoteNote) = change { all -> all[sessionId]?.let { all + (sessionId to use(it)) } ?: all }

    private fun change(transform: (Map<String, RemoteNote>) -> Map<String, RemoteNote>) {
        synchronized(lock) {
            val f = file ?: return
            val next = transform(_notes.value)
            _notes.value = next
            f.writeSafely(written(next).toString())
        }
    }

    private fun written(notes: Map<String, RemoteNote>): JSONObject {
        val o = JSONObject()
        notes.forEach { (id, n) ->
            o.put(id, JSONObject().apply {
                put("noteId", n.noteId)
                put("title", n.title)
                put("sha256", n.sha256 ?: JSONObject.NULL)
                put("bytes", n.bytes)
                put("width", n.width)
                put("height", n.height)
                put("videoMs", n.videoMs)
                put("measured", n.measured)
                if (n.notesAt > 0) {
                    put("notesAt", n.notesAt)
                    put("notesFrames", n.notesFrames)
                    put("corner", n.corner ?: JSONObject.NULL)
                    put("showsOriginal", n.showsOriginal)
                }
            })
        }
        return o
    }

    /** Everything, to move it to another phone. */
    fun toMove(): JSONObject = written(_notes.value)

    /** From another phone. What is known here already stays as it is. */
    fun addMissing(moved: JSONObject) {
        val more = read(moved)
        change { all -> more + all }
    }

    private fun read(o: JSONObject): Map<String, RemoteNote> {
        return o.keys().asSequence().mapNotNull { id ->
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
                notesAt = n.optLong("notesAt"),
                notesFrames = n.optInt("notesFrames"),
                corner = if (n.isNull("corner")) null else n.optString("corner").ifBlank { null },
                showsOriginal = n.optBoolean("showsOriginal"),
            )
        }.toMap()
    }

    private fun load(f: File): Map<String, RemoteNote> {
        if (!f.exists()) return emptyMap()
        return try {
            read(JSONObject(f.readText()))
        } catch (e: Exception) {
            emptyMap()
        }
    }
}

/** The videos that wait in his Google Drive, in the no-backup folder. Losing it only means that they stay there until Unbound takes them. */
class DriveVideos(context: Context) : SentVideos {
    private val file = File(context.applicationContext.noBackupFilesDir, "drive_videos.json")

    @Synchronized override fun all(): Map<String, Long> = try {
        val o = JSONObject(file.readText())
        o.keys().asSequence().associateWith { o.optLong(it) }
    } catch (e: Exception) {
        emptyMap()
    }

    @Synchronized override fun put(sessionId: String, at: Long) = save(all() + (sessionId to at))
    @Synchronized override fun remove(sessionId: String) = save(all() - sessionId)

    private fun save(map: Map<String, Long>) = file.writeSafely(JSONObject(map).toString())
}
