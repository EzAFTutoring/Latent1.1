package com.pierre.lapse.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The file is not from Lapse, or part of it is missing or damaged. [message] is one plain sentence for him. */
class MoveException(message: String) : IOException(message)

/**
 * All sessions in one file, to move them to another phone: an ordinary zip with the videos as they are and a list of the
 * sessions. Plain Java, so it is tested without a phone.
 *
 * Reading never replaces or deletes anything: sessions that are there already stay as they are. And nothing is taken over
 * before the whole file has been read and checked, so a file that breaks off half way changes nothing.
 */
object Moving {
    private const val ABOUT = "lapse.json"
    private const val END = "end.json"
    private const val VERSION = 1

    /** What a file holds. */
    class Contents(val sessions: Int, val videos: Int, val bytes: Long, val app: String)

    /** Everything that goes into the file. [notes] and [links] are kept by the session's ID, as Lapse keeps them. */
    class Everything(val sessions: List<Session>, val notes: JSONObject, val links: JSONObject, val tags: List<String>, val app: String)

    /** @param folder with the videos and small pictures of the sessions */
    fun write(all: Everything, folder: File, out: OutputStream, progress: (Float) -> Unit = {}): Contents {
        val files = all.sessions.flatMap { filesOf(it, folder) }
        val bytes = files.sumOf { it.length() }
        val videos = all.sessions.count { s -> s.videoPath?.let { File(it).isFile } == true }
        ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
            // Videos do not get any smaller, and this way it is quick.
            zip.setLevel(Deflater.NO_COMPRESSION)
            fun put(name: String, json: JSONObject) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(json.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val list = JSONArray()
            all.sessions.forEach { list.put(it.toJson()) }
            put(
                ABOUT,
                JSONObject().put("app", "Lapse").put("version", VERSION).put("lapse", all.app).put("bytes", bytes).put("videos", videos)
                    .put("sessions", list).put("notes", all.notes).put("links", all.links).put("tags", JSONArray(all.tags)),
            )
            var done = 0L
            val buffer = ByteArray(1 shl 16)
            for (file in files) {
                zip.putNextEntry(ZipEntry("sessions/${file.name}"))
                file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                        done += n
                        progress(if (bytes == 0L) 1f else (done.toFloat() / bytes).coerceAtMost(1f))
                    }
                }
                zip.closeEntry()
            }
            // Without this at the end, the file broke off.
            put(END, JSONObject().put("files", files.size))
        }
        return Contents(all.sessions.size, videos, bytes, all.app)
    }

    /** Reads a file through to its end, to make sure that everything in it can be read again. Keeps nothing. */
    fun check(input: InputStream, progress: (Float) -> Unit = {}): Contents = read(input, null, progress).contents

    class Unpacked(val contents: Contents, val everything: Everything)

    /**
     * Puts the videos of a file into [folder], which is a new, empty one, or nowhere if that is null. Throws a
     * [MoveException] unless everything that belongs to it is there.
     */
    fun read(input: InputStream, folder: File?, progress: (Float) -> Unit = {}): Unpacked {
        var about: JSONObject? = null
        var ended: Int? = null
        var files = 0
        var done = 0L
        val seen = HashSet<String>()
        try {
            ZipInputStream(input.buffered(1 shl 16)).use { zip ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when {
                        name == ABOUT -> about = JSONObject(String(zip.readBytes(), Charsets.UTF_8))
                        name == END -> ended = JSONObject(String(zip.readBytes(), Charsets.UTF_8)).optInt("files", -1)
                        name.startsWith("sessions/") && isPlain(name.removePrefix("sessions/")) -> {
                            val total = about?.optLong("bytes") ?: throw MoveException("This file is not from Lapse.")
                            if (folder != null && files == 0 && folder.usableSpace < total + SPARE_BYTES) {
                                throw MoveException("This phone needs ${(total + SPARE_BYTES) / 1_000_000} MB of free space for these sessions.")
                            }
                            val target = folder?.let { File(it, name.removePrefix("sessions/")) }
                            val out = target?.let(::FileOutputStream)
                            try {
                                while (true) {
                                    val n = zip.read(buffer)
                                    if (n < 0) break
                                    out?.write(buffer, 0, n)
                                    done += n
                                    if (total > 0) progress((done.toFloat() / total).coerceAtMost(1f))
                                }
                            } finally {
                                out?.close()
                            }
                            files++
                            seen += name.removePrefix("sessions/")
                        }
                        // Something of a later version. Left alone.
                        else -> Unit
                    }
                }
            }
        } catch (e: MoveException) {
            throw e
        } catch (e: Exception) {
            throw MoveException(if (about == null) "This file is not from Lapse." else "The file is damaged or not complete. Save it again on the old phone.")
        }
        val list = about?.takeIf { it.optString("app") == "Lapse" }?.optJSONArray("sessions") ?: throw MoveException("This file is not from Lapse.")
        if (about!!.optInt("version") > VERSION) throw MoveException("This file is from a newer Lapse. Update Lapse on this phone first.")
        if (ended == null || ended != files || done != about!!.optLong("bytes")) throw MoveException("The file is damaged or not complete. Save it again on the old phone.")
        val sessions = (0 until list.length()).mapNotNull { runCatching { Session.fromJson(list.getJSONObject(it)) }.getOrNull() }
        val tags = about!!.optJSONArray("tags")?.let { t -> (0 until t.length()).mapNotNull { t.optString(it).takeIf(String::isNotBlank) } }.orEmpty()
        return Unpacked(
            Contents(sessions.size, sessions.count { s -> s.videoPath?.let { File(it).name in seen } == true }, done, about!!.optString("lapse")),
            Everything(sessions, about!!.optJSONObject("notes") ?: JSONObject(), about!!.optJSONObject("links") ?: JSONObject(), tags, about!!.optString("lapse")),
        )
    }

    /** The files of one session: its video, its small picture, and the video with his notes. */
    private fun filesOf(session: Session, folder: File): List<File> =
        (listOfNotNull(session.videoPath, session.thumbPath).map(::File) + NotesVideo.files(folder, session.id))
            .filter { it.isFile && isPlain(it.name) }.distinctBy { it.name }

    /** Names in the file can never lead anywhere else. */
    private fun isPlain(name: String) = name.isNotEmpty() && name.length <= 160 && name.first() != '.' && name.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

    /** The session as it is on this phone, once its files are in [folder]. */
    fun settled(session: Session, folder: File): Session {
        fun here(path: String?) = path?.let { File(folder, File(it).name) }?.takeIf { it.isFile }?.path
        return session.copy(videoPath = here(session.videoPath), thumbPath = here(session.thumbPath))
    }

    private const val SPARE_BYTES = 200L * 1024 * 1024
}
