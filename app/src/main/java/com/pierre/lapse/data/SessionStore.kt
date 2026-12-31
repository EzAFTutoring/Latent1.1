package com.pierre.lapse.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File

/** Stores every session as JSON in the app's private files. Nothing here leaves the phone by itself. */
object SessionStore {
    private val lock = Any()
    private var file: File? = null
    private var root: File? = null

    private val _sessions = MutableStateFlow<List<Session>>(emptyList())
    val sessions: StateFlow<List<Session>> = _sessions.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (file != null) return
            val dir = context.applicationContext.filesDir
            root = dir
            file = File(dir, "sessions.json")
            _sessions.value = load()
        }
    }

    fun sessionsDir(): File {
        val dir = File(requireNotNull(root) { "SessionStore.init not called" }, "sessions")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun get(id: String): Session? = _sessions.value.firstOrNull { it.id == id }

    fun add(session: Session) = mutate { list -> listOf(session) + list.filterNot { it.id == session.id } }

    /** Sessions from another phone. The ones that are here already stay as they are. */
    fun addMissing(sessions: List<Session>) = mutate { list ->
        val here = list.mapTo(HashSet()) { it.id }
        list + sessions.filter { here.add(it.id) }
    }

    fun update(session: Session) = mutate { list -> list.map { if (it.id == session.id) session else it } }

    fun delete(id: String) {
        val s = get(id) ?: return
        s.videoPath?.let { File(it).delete() }
        s.thumbPath?.let { File(it).delete() }
        NotesVideo.files(sessionsDir(), id).forEach { it.delete() }
        mutate { list -> list.filterNot { it.id == id } }
    }

    /** Renames a tag on every session that uses it (null removes it). */
    fun renameTag(from: String, to: String?) = mutate { list ->
        list.map { if (it.tag == from) it.copy(tag = to) else it }
    }

    private fun mutate(transform: (List<Session>) -> List<Session>) {
        synchronized(lock) {
            val next = transform(_sessions.value).sortedByDescending { it.startedAt }
            _sessions.value = next
            save(next)
        }
    }

    private fun load(): List<Session> {
        val f = file ?: return emptyList()
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                runCatching { Session.fromJson(arr.getJSONObject(i)) }.getOrNull()
            }.sortedByDescending { it.startedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(list: List<Session>) {
        val f = file ?: return
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(f)) {
            f.writeText(arr.toString())
            tmp.delete()
        }
    }
}
