/* The same code as in Unbound (core/sync), so that both apps talk to Google Drive in the same, tested way. */
package com.pierre.lapse.drive

import kotlin.math.min

/** Talks to servers. Everything here may throw when there is no connection. */
interface Web {
    /** @property headers with names in small letters */
    class Answer(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
        val text: String get() = body.decodeToString()
    }

    fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray? = null): Answer

    /** Sends a part of a file on this device. */
    fun send(method: String, url: String, headers: Map<String, String>, path: String, from: Long, count: Long): Answer

    /** Saves what the server sends as a file on this device. Nothing is at [path] unless it is complete. */
    fun fetch(url: String, headers: Map<String, String>, path: String): Answer

    fun sizeOf(path: String): Long
    fun sleep(ms: Long)
}

/** The permission is gone or was never given. He has to sign in once more. */
class SignInNeededException : Exception("Sign in to Google again")

/** Nothing can be sent until there is room again. Notes from other devices still come in. */
class PlaceFullException : Exception("Your Google Drive is full")

class PlaceException(val status: Int, message: String) : Exception(message)

/**
 * The hidden folder that Google Drive keeps for this app alone. The app cannot see anything else in his
 * Drive, and he does not see these files among his own.
 *
 * It asks for the list of files once. After that it only asks what has changed, so looking for news
 * costs one short request.
 *
 * @param token the key for each request. Asked with true when the last one was refused
 */
class DrivePlace(private val web: Web, private val token: (refused: Boolean) -> String) : SyncPlace {
    private class Entry(val id: String, val size: Long)

    /** Names are not unique in Drive, so each has a list. The last one is the one that counts. */
    private val files = HashMap<String, ArrayList<Entry>>()
    private val names = HashMap<String, String>()
    private var changesFrom: String? = null

    /** Looks what is new. Call it before each sync. Returns true if anything is different from last time. */
    fun refresh(): Boolean {
        val from = changesFrom
        if (from == null) {
            // First where the changes start, then the list. Whatever happens in between is seen twice and not missed.
            val start = (Json.read(ask("GET", "$FILES_ROOT/changes/startPageToken").text) as Map<*, *>)["startPageToken"] as String
            files.clear()
            names.clear()
            var page: String? = null
            do {
                val more = page?.let { "&pageToken=${encode(it)}" }.orEmpty()
                val answer = Json.read(ask("GET", "$FILES_ROOT/files?spaces=appDataFolder&pageSize=1000&orderBy=createdTime&fields=nextPageToken,files(id,name,size)$more").text) as Map<*, *>
                for (file in answer["files"] as List<*>) take(file as Map<*, *>)
                page = answer["nextPageToken"] as String?
            } while (page != null)
            changesFrom = start
            return true
        }
        var next: String = from
        var any = false
        while (true) {
            val answer = try {
                Json.read(ask("GET", "$FILES_ROOT/changes?spaces=appDataFolder&pageSize=1000&pageToken=${encode(next)}&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file(id,name,size,trashed))").text) as Map<*, *>
            } catch (e: PlaceException) {
                // This was too long ago. Start over.
                if (e.status != 400 && e.status != 404 && e.status != 410) throw e
                changesFrom = null
                return refresh()
            }
            for (change in answer["changes"] as List<*>) {
                change as Map<*, *>
                val id = change["fileId"] as? String ?: continue
                val file = change["file"] as Map<*, *>?
                if (change["removed"] == true || file == null || file["trashed"] == true) any = drop(id) || any
                else if (names[id] == null || files[names[id]]?.any { it.id == id && it.size == sizeOf(file) } != true) {
                    drop(id)
                    take(file)
                    any = true
                } else if ((file["name"] as String).startsWith("devices/")) any = true
            }
            next = answer["nextPageToken"] as String? ?: run {
                changesFrom = answer["newStartPageToken"] as String
                return any
            }
        }
    }

    private fun sizeOf(file: Map<*, *>) = (file["size"] as? String)?.toLongOrNull() ?: 0

    private fun take(file: Map<*, *>) = keep(file["name"] as String, Entry(file["id"] as String, sizeOf(file)))

    private fun keep(name: String, entry: Entry) {
        files.getOrPut(name, ::ArrayList) += entry
        names[entry.id] = name
    }

    private fun drop(id: String): Boolean {
        val name = names.remove(id) ?: return false
        val list = files[name] ?: return false
        list.removeAll { it.id == id }
        if (list.isEmpty()) files -= name
        return true
    }

    override fun list(prefix: String): List<RemoteFile> {
        if (changesFrom == null) refresh()
        return files.filterKeys { it.startsWith(prefix) }.map { (name, list) -> RemoteFile(name, list.last().size) }
    }

    override fun read(name: String): ByteArray? {
        val entry = files[name]?.last() ?: return null
        return try {
            ask("GET", "$FILES_ROOT/files/${entry.id}?alt=media").body
        } catch (e: PlaceException) {
            if (e.status != 404) throw e
            drop(entry.id)
            // Its owner may have put another one in its place just now.
            null
        }
    }

    override fun write(name: String, bytes: ByteArray) {
        val old = files[name]?.last()
        val about = if (old == null) "{\"name\":${Json.quote(name)},\"parents\":[\"appDataFolder\"]}" else "{}"
        val head = "--$BORDER\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$about\r\n--$BORDER\r\nContent-Type: application/octet-stream\r\n\r\n".encodeToByteArray()
        val body = head + bytes + "\r\n--$BORDER--\r\n".encodeToByteArray()
        val type = mapOf("Content-Type" to "multipart/related; boundary=$BORDER")
        val answer = try {
            if (old == null) ask("POST", "$UPLOAD_ROOT/files?uploadType=multipart&fields=id", type, body)
            else ask("PATCH", "$UPLOAD_ROOT/files/${old.id}?uploadType=multipart&fields=id", type, body)
        } catch (e: PlaceException) {
            if (old == null || e.status != 404) throw e
            drop(old.id)
            return write(name, bytes)
        }
        val id = (Json.read(answer.text) as Map<*, *>)["id"] as String
        drop(id)
        keep(name, Entry(id, bytes.size.toLong()))
    }

    override fun delete(name: String) {
        for (entry in files[name].orEmpty().toList()) {
            try {
                ask("DELETE", "$FILES_ROOT/files/${entry.id}")
            } catch (e: PlaceException) {
                if (e.status != 404) throw e
            }
            drop(entry.id)
        }
    }

    /** In portions, so a weak connection only repeats the last one. Drive lists the file once it is complete. */
    override fun send(name: String, path: String) {
        val size = web.sizeOf(path)
        val about = "{\"name\":${Json.quote(name)},\"parents\":[\"appDataFolder\"]}".encodeToByteArray()
        val start = ask(
            "POST", "$UPLOAD_ROOT/files?uploadType=resumable&fields=id",
            mapOf("Content-Type" to "application/json; charset=UTF-8", "X-Upload-Content-Length" to "$size"), about,
        )
        val session = start.headers["location"] ?: throw PlaceException(start.status, "Drive did not say where to send the file")
        var done = 0L
        var failures = 0
        while (true) {
            val count = min(PORTION, size - done)
            val answer = try {
                web.send("PUT", session, mapOf("Content-Range" to if (size == 0L) "bytes */0" else "bytes $done-${done + count - 1}/$size"), path, done, count)
            } catch (e: Exception) {
                if (++failures > MOST_TRIES) throw e
                web.sleep(waitFor(failures))
                // How much of it has arrived?
                try {
                    web.call("PUT", session, mapOf("Content-Range" to "bytes */$size"), ByteArray(0))
                } catch (_: Exception) {
                    continue
                }
            }
            when {
                answer.status in 200..299 -> {
                    keep(name, Entry((Json.read(answer.text) as Map<*, *>)["id"] as String, size))
                    return
                }
                answer.status == 308 -> done = answer.headers["range"]?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0
                answer.status == 429 || answer.status >= 500 -> {
                    if (++failures > MOST_TRIES) throw trouble(answer)
                    web.sleep(waitFor(failures))
                }
                else -> throw trouble(answer)
            }
        }
    }

    override fun fetch(name: String, path: String): Boolean {
        val entry = files[name]?.last() ?: return false
        val url = "$FILES_ROOT/files/${entry.id}?alt=media"
        val answer = repeated { web.fetch(url, it, path) }
        if (answer.status == 404) {
            drop(entry.id)
            return false
        }
        if (answer.status !in 200..299) throw trouble(answer)
        return true
    }

    private fun ask(method: String, url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): Web.Answer {
        val answer = repeated { web.call(method, url, headers + it, body) }
        if (answer.status !in 200..299) throw trouble(answer)
        return answer
    }

    /** Tries again after a while if the server is busy, and once with a new key if the old one is not accepted. */
    private fun repeated(call: (Map<String, String>) -> Web.Answer): Web.Answer {
        var failures = 0
        var refused = false
        var key = token(false)
        while (true) {
            val answer = call(mapOf("Authorization" to "Bearer $key"))
            when {
                answer.status == 401 -> {
                    if (refused) throw SignInNeededException()
                    refused = true
                    key = token(true)
                }
                answer.status == 429 || answer.status >= 500 || (answer.status == 403 && "ateLimitExceeded" in answer.text) -> {
                    if (++failures > MOST_TRIES) return answer
                    web.sleep(waitFor(failures))
                }
                else -> return answer
            }
        }
    }

    private fun waitFor(failures: Int) = 500L shl failures

    private fun trouble(answer: Web.Answer): Exception {
        if (answer.status == 401) return SignInNeededException()
        val text = answer.text
        if (answer.status == 403 && "storageQuotaExceeded" in text) return PlaceFullException()
        val said = try {
            ((Json.read(text) as? Map<*, *>)?.get("error") as? Map<*, *>)?.get("message") as? String
        } catch (_: Json.Broken) {
            null
        }
        return PlaceException(answer.status, "Google Drive said no: ${said ?: "error ${answer.status}"}")
    }

    private fun encode(text: String) = buildString {
        for (byte in text.encodeToByteArray()) {
            val c = (byte.toInt() and 255).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~") append(c) else append('%').append((byte.toInt() and 255).toString(16).uppercase().padStart(2, '0'))
        }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val FILES_ROOT = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_ROOT = "https://www.googleapis.com/upload/drive/v3"
        private const val BORDER = "unbound-part-7f3a91c2"
        /** Must be a multiple of 256 KB. */
        private const val PORTION = 8L * 1024 * 1024
        private const val MOST_TRIES = 4
    }
}
