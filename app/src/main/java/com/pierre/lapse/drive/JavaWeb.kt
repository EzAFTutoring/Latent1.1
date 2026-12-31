/* The same code as in Unbound (core/sync), so that both apps talk to Google Drive in the same, tested way. */
package com.pierre.lapse.drive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Requests over the internet, always encrypted, with nothing but `java.net`. */
class JavaWeb : Web {
    override fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray?) = ask(method, url, headers, body?.let { { out -> out.write(it) } }, body?.size?.toLong() ?: 0) {
        it.readBytes()
    }

    override fun send(method: String, url: String, headers: Map<String, String>, path: String, from: Long, count: Long) = RandomAccessFile(path, "r").use { file ->
        file.seek(from)
        ask(method, url, headers, { out ->
            val part = ByteArray(1 shl 16)
            var left = count
            while (left > 0) {
                val n = file.read(part, 0, minOf(left, part.size.toLong()).toInt())
                if (n < 0) throw IOException("The file has become shorter")
                out.write(part, 0, n)
                left -= n
            }
        }, count) { it.readBytes() }
    }

    override fun fetch(url: String, headers: Map<String, String>, path: String): Web.Answer {
        val part = File("$path.arriving")
        try {
            val answer = ask("GET", url, headers, null, 0) { from ->
                FileOutputStream(part).use { out ->
                    from.copyTo(out, 1 shl 16)
                    out.fd.sync()
                }
                ByteArray(0)
            }
            if (answer.status in 200..299 && !part.renameTo(File(path))) throw IOException("The file could not be put in its place")
            return answer
        } finally {
            part.delete()
        }
    }

    private fun ask(method: String, url: String, headers: Map<String, String>, write: ((java.io.OutputStream) -> Unit)?, length: Long, read: (java.io.InputStream) -> ByteArray): Web.Answer {
        val address = URL(url)
        if (address.protocol != "https") throw IOException("Only encrypted connections are used")
        val connection = address.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            // Google uses 308 for "go on with the next part".
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            // Not every version of Java knows this method.
            connection.requestMethod = if (method == "PATCH") "POST" else method
            if (method == "PATCH") connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            if (write != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(length)
                connection.outputStream.use(write)
            }
            val status = connection.responseCode
            val good = status in 200..299
            val length = connection.contentLengthLong
            val body = (if (good) connection.inputStream else connection.errorStream)?.use { if (good) read(it) else it.readBytes() } ?: ByteArray(0)
            // Without this, a connection that breaks off could pass for a short file.
            if (good && body.isNotEmpty() && length >= 0 && connection.contentEncoding == null && body.size.toLong() != length) throw IOException("The connection broke off")
            return Web.Answer(status, body, connection.headerFields.entries.filter { it.key != null }.associate { it.key.lowercase() to it.value.first() })
        } finally {
            connection.disconnect()
        }
    }

    override fun sizeOf(path: String) = File(path).length()
    override fun sleep(ms: Long) = Thread.sleep(ms)
}
