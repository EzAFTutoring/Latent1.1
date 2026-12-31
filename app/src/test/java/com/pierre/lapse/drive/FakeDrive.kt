/* The same pretend Google Drive as in Unbound's tests (core/sync/DrivePlaceTest). */
package com.pierre.lapse.drive

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLDecoder
import kotlin.random.Random

/** Behaves like Google Drive as its documentation describes it, with all the ways it can say no. */
class FakeDrive(private val random: Random = Random(3)) {
    class Stored(val id: String, val name: String, var bytes: ByteArray)

    val files = LinkedHashMap<String, Stored>()
    private val changes = ArrayList<String>()
    private val sessions = HashMap<String, Pair<String, java.io.ByteArrayOutputStream>>()
    private var number = 0
    var key = "key-1"
    /** Every so often. */
    var failures = 0.0
    var busy = 0.0
    var full = false
    var requests = 0
    var waited = 0L

    private fun json(status: Int, text: String) = Web.Answer(status, text.toByteArray())
    private fun error(status: Int, reason: String) = json(status, """{"error":{"code":$status,"message":"No: $reason","errors":[{"reason":"$reason"}]}}""")

    private fun add(name: String, bytes: ByteArray): Stored {
        if (full) throw IOException("full")
        return Stored("id${++number}", name, bytes).also {
            files[it.id] = it
            changes += it.id
        }
    }

    private fun about(file: Stored) = """{"id":"${file.id}","name":${Json.quote(file.name)},"size":"${file.bytes.size}","trashed":false}"""

    val web = object : Web {
        private fun shaky() {
            requests++
            if (random.nextDouble() < failures) throw IOException("No connection")
        }

        override fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Web.Answer {
            shaky()
            val path = url.substringBefore('?')
            val query = url.substringAfter('?', "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            if (path.startsWith("https://session/")) return portion(path, headers, ByteArray(0))
            if (headers["Authorization"] != "Bearer $key") return error(401, "authError")
            if (random.nextDouble() < busy) return if (random.nextBoolean()) error(503, "backendError") else error(403, "userRateLimitExceeded")
            val answer = answer(method, path, query, headers, body)
            // It did what it was asked to, but nobody hears of it.
            if (random.nextDouble() < failures) throw IOException("Connection lost")
            return answer
        }

        private fun answer(method: String, path: String, query: Map<String, String>, headers: Map<String, String>, body: ByteArray?): Web.Answer {
            val id = path.substringAfterLast('/')
            val upload = "/upload/" in path
            return when {
                path.endsWith("/changes/startPageToken") -> json(200, """{"startPageToken":"${changes.size}"}""")
                path.endsWith("/changes") -> {
                    check(query["spaces"] == "appDataFolder")
                    val from = query.getValue("pageToken").toInt()
                    val to = minOf(from + 3, changes.size)
                    val list = changes.subList(from, to).joinToString(",") { c -> files[c]?.let { """{"fileId":"$c","removed":false,"file":${about(it)}}""" } ?: """{"fileId":"$c","removed":true}""" }
                    json(200, """{"changes":[$list],${if (to < changes.size) "\"nextPageToken\":\"$to\"" else "\"newStartPageToken\":\"$to\""}}""")
                }
                path.endsWith("/files") && method == "GET" -> {
                    check(query["spaces"] == "appDataFolder")
                    val all = files.values.toList()
                    val from = query["pageToken"]?.substringAfter("p ")?.toInt() ?: 0
                    val to = minOf(from + 4, all.size)
                    json(200, """{${if (to < all.size) "\"nextPageToken\":\"p $to\"," else ""}"files":[${all.subList(from, to).joinToString(",", transform = ::about)}]}""")
                }
                upload && query["uploadType"] == "resumable" -> {
                    if (full) return error(403, "storageQuotaExceeded")
                    val session = "https://session/${++number}"
                    sessions[session] = nameIn(String(checkNotNull(body))) to java.io.ByteArrayOutputStream()
                    Web.Answer(200, ByteArray(0), mapOf("location" to session))
                }
                upload -> {
                    if (full) return error(403, "storageQuotaExceeded")
                    val border = "--" + headers.getValue("Content-Type").substringAfter("boundary=")
                    val text = String(checkNotNull(body), Charsets.ISO_8859_1)
                    val parts = text.split("$border\r\n", "\r\n$border\r\n", "\r\n$border--\r\n")
                    val content = parts[2].substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    val file = if (method == "PATCH") files[id]?.also {
                        it.bytes = content
                        changes += id
                    } ?: return error(404, "notFound") else add(nameIn(parts[1]), content)
                    json(200, """{"id":"${file.id}"}""")
                }
                method == "DELETE" -> {
                    files.remove(id) ?: return error(404, "notFound")
                    changes += id
                    Web.Answer(204, ByteArray(0))
                }
                query["alt"] == "media" -> files[id]?.let { Web.Answer(200, it.bytes) } ?: error(404, "notFound")
                else -> error("$method $path")
            }
        }

        private fun nameIn(text: String): String {
            check("\"appDataFolder\"" in text)
            return (Json.read(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)) as Map<*, *>)["name"] as String
        }

        private fun portion(session: String, headers: Map<String, String>, bytes: ByteArray): Web.Answer {
            val (name, got) = sessions.getValue(session)
            val range = headers.getValue("Content-Range")
            val total = range.substringAfter('/').toLong()
            if (!range.startsWith("bytes *")) {
                val from = range.substringAfter("bytes ").substringBefore('-').toLong()
                check(from == got.size().toLong()) { "Not where it goes on" }
                check(from + bytes.size == total || bytes.size % (256 * 1024) == 0)
                got.write(bytes)
            }
            if (got.size().toLong() == total) return json(200, """{"id":"${add(name, got.toByteArray()).id}"}""")
            return Web.Answer(308, ByteArray(0), if (got.size() == 0) emptyMap() else mapOf("range" to "bytes=0-${got.size() - 1}"))
        }

        override fun send(method: String, url: String, headers: Map<String, String>, path: String, from: Long, count: Long): Web.Answer {
            shaky()
            val bytes = ByteArray(count.toInt())
            RandomAccessFile(path, "r").use {
                it.seek(from)
                it.readFully(bytes)
            }
            val answer = portion(url, headers, bytes)
            if (answer.status == 308 && random.nextDouble() < failures) throw IOException("Connection lost")
            return answer
        }

        override fun fetch(url: String, headers: Map<String, String>, path: String): Web.Answer {
            val answer = call("GET", url, headers, null)
            if (answer.status == 200) File(path).writeBytes(answer.body)
            return if (answer.status == 200) Web.Answer(200, ByteArray(0)) else answer
        }

        override fun sizeOf(path: String) = File(path).length()
        override fun sleep(ms: Long) {
            waited += ms
        }
    }
}
