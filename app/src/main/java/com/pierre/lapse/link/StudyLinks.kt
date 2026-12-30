package com.pierre.lapse.link

/*
 * The link format shared by Lapse and Unbound, version 1.
 *
 * This file is kept word for word the same in both apps (only the package line differs), and both
 * test it with the same examples. The format is written out in docs/LAPSE-UNBOUND-LINKS.md.
 * It is plain Kotlin on purpose: no Android code, so it runs in tests and on the laptop.
 *
 *   lapse://session/<sessionId>                 open one Lapse session
 *   lapse://focus/start?<note>                  start a focus session for a note
 *   lapse://focus/stop                          stop and save the running session
 *   lapse://focus/toggle?<note>                 start if nothing runs, otherwise stop and save
 *   unbound://note/<notebookId>                 open a note where it was last left
 *   unbound://note/<notebookId>?x=..&y=..&zoom=..   open a note at a spot
 *
 * <note> is optional: note=<notebookId>&x=..&y=..&zoom=..&title=<percent-encoded title>.
 * x, y and zoom come all three or not at all.
 */

/** A note in Unbound, or a spot on one. [title] only travels inside focus links, for Lapse to show. */
data class NoteRef(
    val notebookId: String,
    val x: Double? = null,
    val y: Double? = null,
    val zoom: Double? = null,
    val title: String? = null,
) {
    val isSpot: Boolean get() = x != null && y != null && zoom != null
}

sealed interface StudyLink {
    data class OpenSession(val sessionId: String) : StudyLink
    data class StartFocus(val note: NoteRef?) : StudyLink
    data object StopFocus : StudyLink
    data class ToggleFocus(val note: NoteRef?) : StudyLink
    data class OpenNote(val note: NoteRef) : StudyLink
}

object StudyLinks {
    const val VERSION = 1
    const val LAPSE_PACKAGE = "com.pierre.lapse"
    const val UNBOUND_PACKAGE = "com.pierre.noteapp"

    /** Longer links are refused whole, so a huge link can never slow either app down. */
    const val MAX_LENGTH = 2048
    const val MAX_ID_LENGTH = 64
    const val MAX_TITLE_LENGTH = 200

    fun session(sessionId: String): String {
        require(isId(sessionId)) { "Not a valid session ID" }
        return "lapse://session/$sessionId"
    }

    fun start(note: NoteRef? = null): String = "lapse://focus/start" + noteQuery(note)
    fun stop(): String = "lapse://focus/stop"
    fun toggle(note: NoteRef? = null): String = "lapse://focus/toggle" + noteQuery(note)

    fun note(note: NoteRef): String {
        require(isId(note.notebookId)) { "Not a valid note ID" }
        val spot = spotOf(note)
        return "unbound://note/${note.notebookId}" +
            (spot?.let { "?x=${number(it[0])}&y=${number(it[1])}&zoom=${number(it[2])}" } ?: "")
    }

    fun format(link: StudyLink): String = when (link) {
        is StudyLink.OpenSession -> session(link.sessionId)
        is StudyLink.StartFocus -> start(link.note)
        StudyLink.StopFocus -> stop()
        is StudyLink.ToggleFocus -> toggle(link.note)
        is StudyLink.OpenNote -> note(link.note)
    }

    /** Reads a link. Anything that is not exactly this format gives null, never an exception. */
    fun parse(text: String): StudyLink? {
        if (text.length > MAX_LENGTH) return null
        val schemeEnd = text.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = text.substring(0, schemeEnd).lowercase()
        val rest = text.substring(schemeEnd + 3).substringBefore('#')
        val path = rest.substringBefore('?')
        val query = if ('?' in rest) parseQuery(rest.substringAfter('?')) ?: return null else emptyMap()
        val parts = path.split('/')
        if (parts.size != 2) return null
        val (host, last) = parts[0].lowercase() to parts[1]
        return when (scheme) {
            "lapse" -> when (host) {
                "session" -> if (isId(last) && query.isEmpty()) StudyLink.OpenSession(last) else null
                "focus" -> when (last.lowercase()) {
                    "start" -> readNote(query)?.let { StudyLink.StartFocus(it.value) }
                    "toggle" -> readNote(query)?.let { StudyLink.ToggleFocus(it.value) }
                    "stop" -> if (query.isEmpty()) StudyLink.StopFocus else null
                    else -> null
                }
                else -> null
            }
            "unbound" -> if (host == "note" && isId(last)) {
                val spot = readSpot(query) ?: return null
                if (query.keys.any { it !in SPOT_KEYS }) return null
                StudyLink.OpenNote(NoteRef(last, spot.value?.get(0), spot.value?.get(1), spot.value?.get(2)))
            } else null
            else -> null
        }
    }

    /** IDs from both apps: Lapse uses UUIDs, Unbound uses 26 letters and digits. */
    fun isId(id: String): Boolean =
        id.length in 1..MAX_ID_LENGTH && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    // ---- Writing ----

    private fun noteQuery(note: NoteRef?): String {
        if (note == null) return ""
        require(isId(note.notebookId)) { "Not a valid note ID" }
        val out = StringBuilder("?note=").append(note.notebookId)
        spotOf(note)?.let { out.append("&x=${number(it[0])}&y=${number(it[1])}&zoom=${number(it[2])}") }
        cleanTitle(note.title)?.let { out.append("&title=").append(encode(it)) }
        return out.toString()
    }

    private fun spotOf(note: NoteRef): DoubleArray? {
        val x = note.x
        val y = note.y
        val zoom = note.zoom
        if (x == null && y == null && zoom == null) return null
        require(x != null && y != null && zoom != null) { "x, y and zoom go together" }
        require(x.isFinite() && y.isFinite() && zoom.isFinite() && zoom > 0) { "Not a valid spot" }
        return doubleArrayOf(x, y, zoom)
    }

    /** Whole numbers lose their ".0", so links stay short and read the same from both apps. */
    private fun number(value: Double): String =
        if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()

    // ---- Reading ----

    private val SPOT_KEYS = setOf("x", "y", "zoom")
    private val NOTE_KEYS = setOf("note", "title") + SPOT_KEYS

    /** A value, or null for "no note". The outer null means the link is not valid. */
    private class Found<T>(val value: T)

    private fun readNote(query: Map<String, String>): Found<NoteRef?>? {
        if (query.keys.any { it !in NOTE_KEYS }) return null
        val id = query["note"] ?: return if (query.isEmpty()) Found(null) else null
        if (!isId(id)) return null
        val spot = readSpot(query) ?: return null
        val title = query["title"]?.let { cleanTitle(it) ?: return null }
        return Found(NoteRef(id, spot.value?.get(0), spot.value?.get(1), spot.value?.get(2), title))
    }

    private fun readSpot(query: Map<String, String>): Found<DoubleArray?>? {
        val raw = listOf(query["x"], query["y"], query["zoom"])
        if (raw.all { it == null }) return Found(null)
        if (raw.any { it == null }) return null
        val values = raw.map { it!!.toDoubleOrNull() ?: return null }
        if (values.any { !it.isFinite() } || values[2] <= 0) return null
        return Found(values.toDoubleArray())
    }

    /** Keys and values, decoded. A repeated key or a broken percent sign makes the link invalid. */
    private fun parseQuery(query: String): Map<String, String>? {
        if (query.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = decode(pair.substringBefore('=')) ?: return null
            val value = decode(pair.substringAfter('=', "")) ?: return null
            if (key in out) return null
            out[key] = value
        }
        return out
    }

    /** Titles keep letters of any language. Line breaks and other control characters become spaces. */
    private fun cleanTitle(title: String?): String? {
        if (title == null) return null
        val clean = title.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        if (clean.isEmpty()) return null
        return if (clean.length <= MAX_TITLE_LENGTH) clean else clean.take(MAX_TITLE_LENGTH).trimEnd()
    }

    // ---- Percent encoding (UTF-8), written out because this file may not use Java ----

    private const val HEX = "0123456789ABCDEF"

    private fun isUnreserved(b: Int): Boolean =
        b in 'a'.code..'z'.code || b in 'A'.code..'Z'.code || b in '0'.code..'9'.code ||
            b == '-'.code || b == '.'.code || b == '_'.code || b == '~'.code

    internal fun encode(text: String): String {
        val out = StringBuilder()
        for (byte in text.encodeToByteArray()) {
            val b = byte.toInt() and 0xFF
            if (isUnreserved(b)) out.append(b.toChar()) else out.append('%').append(HEX[b shr 4]).append(HEX[b and 15])
        }
        return out.toString()
    }

    internal fun decode(text: String): String? {
        if ('%' !in text) return text
        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%') {
                if (i + 2 >= text.length) return null
                val hi = HEX.indexOf(text[i + 1].uppercaseChar())
                val lo = HEX.indexOf(text[i + 2].uppercaseChar())
                if (hi < 0 || lo < 0) return null
                bytes.add(((hi shl 4) or lo).toByte())
                i += 3
            } else {
                c.toString().encodeToByteArray().forEach(bytes::add)
                i++
            }
        }
        val decoded = bytes.toByteArray().decodeToString()
        // Bytes that are not valid UTF-8 turn into the replacement character: refuse them instead.
        return if ('\uFFFD' in decoded) null else decoded
    }
}
