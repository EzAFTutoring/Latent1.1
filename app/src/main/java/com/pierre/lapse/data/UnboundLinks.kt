package com.pierre.lapse.data

import android.content.Context
import com.pierre.lapse.link.NoteRef
import com.pierre.lapse.link.StudyLinks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * Which Unbound note each session was for. Kept in its own file, unbound_links.json, next to
 * sessions.json, so sessions.json and the videos are never touched by this feature. Deleting this
 * file only removes the links.
 */
object UnboundLinks {
    private val lock = Any()
    private var file: File? = null
    private val _links = MutableStateFlow<Map<String, NoteRef>>(emptyMap())
    val links: StateFlow<Map<String, NoteRef>> = _links.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (file != null) return
            val f = File(context.applicationContext.filesDir, "unbound_links.json")
            file = f
            _links.value = load(f)
        }
    }

    fun get(sessionId: String): NoteRef? = _links.value[sessionId]

    fun set(sessionId: String, note: NoteRef) = mutate { it + (sessionId to note) }

    fun remove(sessionId: String) = mutate { it - sessionId }

    private fun mutate(change: (Map<String, NoteRef>) -> Map<String, NoteRef>) {
        synchronized(lock) {
            val f = file ?: return
            val next = change(_links.value)
            _links.value = next
            save(f, next)
        }
    }

    private fun load(f: File): Map<String, NoteRef> {
        if (!f.exists()) return emptyMap()
        return try {
            read(JSONObject(f.readText()))
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun read(o: JSONObject): Map<String, NoteRef> = o.keys().asSequence().mapNotNull { id ->
        val n = o.optJSONObject(id) ?: return@mapNotNull null
        val notebookId = n.optString("note").takeIf(StudyLinks::isId) ?: return@mapNotNull null
        val x = n.optDouble("x").takeIf { it.isFinite() }
        val y = n.optDouble("y").takeIf { it.isFinite() }
        val zoom = n.optDouble("zoom").takeIf { it.isFinite() && it > 0 }
        val spot = x != null && y != null && zoom != null
        id to NoteRef(
            notebookId,
            x.takeIf { spot }, y.takeIf { spot }, zoom.takeIf { spot },
            n.optString("title").takeIf { n.has("title") && it.isNotBlank() },
        )
    }.toMap()

    private fun written(links: Map<String, NoteRef>): JSONObject {
        val o = JSONObject()
        links.forEach { (id, n) ->
            o.put(id, JSONObject().apply {
                put("note", n.notebookId)
                if (n.isSpot) {
                    put("x", n.x)
                    put("y", n.y)
                    put("zoom", n.zoom)
                }
                n.title?.let { put("title", it) }
            })
        }
        return o
    }

    /** Everything, to move it to another phone. */
    fun toMove(): JSONObject = written(_links.value)

    /** From another phone. What is linked here already stays as it is. */
    fun addMissing(moved: JSONObject) {
        val more = read(moved)
        mutate { all -> more + all }
    }

    private fun save(f: File, links: Map<String, NoteRef>) {
        val o = written(links)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) {
            f.writeText(o.toString())
            tmp.delete()
        }
    }
}
