/* The same code as in Unbound (core/sync), so that both apps talk to Google Drive in the same, tested way. */
package com.pierre.lapse.drive

/** Reads the answers of a server: maps, lists, strings, numbers (as Double), booleans and null. */
internal object Json {
    class Broken(message: String) : Exception(message)

    fun read(text: String): Any? = Reader(text).run {
        val value = value(0)
        space()
        if (at < text.length) broken()
        value
    }

    fun quote(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(private val text: String) {
        var at = 0

        fun broken(): Nothing = throw Broken("Not JSON at $at")

        fun space() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        private fun next(): Char = if (at < text.length) text[at] else broken()

        private fun take(c: Char) {
            space()
            if (next() != c) broken()
            at++
        }

        private fun word(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) broken()
            at += word.length
            return value
        }

        fun value(depth: Int): Any? {
            if (depth > 60) broken()
            space()
            return when (next()) {
                '{' -> map(depth)
                '[' -> list(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> {
                    val start = at
                    while (at < text.length && text[at] in "+-.eE0123456789") at++
                    text.substring(start, at).toDoubleOrNull() ?: broken()
                }
            }
        }

        private fun map(depth: Int): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            at++
            space()
            if (next() != '}') while (true) {
                space()
                val key = string()
                take(':')
                map[key] = value(depth + 1)
                space()
                if (next() == '}') break
                take(',')
            }
            at++
            return map
        }

        private fun list(depth: Int): List<Any?> {
            val list = ArrayList<Any?>()
            at++
            space()
            if (next() != ']') while (true) {
                list += value(depth + 1)
                space()
                if (next() == ']') break
                take(',')
            }
            at++
            return list
        }

        private fun string(): String {
            if (next() != '"') broken()
            at++
            return buildString {
                while (true) {
                    val c = next()
                    at++
                    when (c) {
                        '"' -> return@buildString
                        '\\' -> {
                            val e = next()
                            at++
                            when (e) {
                                'n' -> append('\n')
                                't' -> append('\t')
                                'r' -> append('\r')
                                'b' -> append('\b')
                                'f' -> append('\u000C')
                                'u' -> {
                                    if (at + 4 > text.length) broken()
                                    append(text.substring(at, at + 4).toIntOrNull(16)?.toChar() ?: broken())
                                    at += 4
                                }
                                else -> append(e)
                            }
                        }
                        else -> append(c)
                    }
                }
            }
        }
    }
}
