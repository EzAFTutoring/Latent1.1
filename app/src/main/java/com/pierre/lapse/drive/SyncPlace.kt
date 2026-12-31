/* The same code as in Unbound (core/sync), so that both apps talk to Google Drive in the same, tested way. */
package com.pierre.lapse.drive

class RemoteFile(val name: String, val size: Long)

/** A place that both apps can reach. It only keeps files. Every call may throw when there is no connection. */
interface SyncPlace {
    /** All finished files whose names start with [prefix]. */
    fun list(prefix: String): List<RemoteFile>

    /** Null if it is not there (any more). */
    fun read(name: String): ByteArray?

    /** All or nothing: a file that is only half there must never be listed under its name. */
    fun write(name: String, bytes: ByteArray)

    fun delete(name: String)

    /** The same for large files, without holding them in memory. [path] is a file on this device. */
    fun send(name: String, path: String)

    /** False if it is not there. [path] is complete, or not there at all, when this returns. */
    fun fetch(name: String, path: String): Boolean
}
