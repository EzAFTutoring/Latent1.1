package com.pierre.lapse.remote

import java.io.File

/** What the phone is doing, as the tablet sees it. */
enum class LinkState(val wire: String) {
    /** Lapse is not on screen, so it cannot start the camera. */
    CLOSED("closed"),
    READY("ready"),
    RECORDING("recording"),
    PAUSED("paused"),
    SAVING("saving"),
}

data class LinkStatus(
    val state: LinkState,
    val elapsedMs: Long = 0,
    val targetMs: Long? = null,
    val sessionId: String? = null,
    val noteId: String? = null,
)

/** One finished session in a `sessions` or `finished` message. Video numbers are 0 and sha256 null without a video. */
data class FinishedSession(
    val sessionId: String,
    val noteId: String,
    val title: String,
    val startedAt: Long,
    val focusedMs: Long,
    val videoMs: Long,
    val bytes: Long,
    val sha256: String?,
    val width: Int,
    val height: Int,
    /** Milliseconds from [startedAt] to each picture of the video, by the phone's clock. Empty for sessions from before 1.5.0. */
    val frameAt: List<Long> = emptyList(),
)

enum class RefusalReason(val wire: String) {
    NOT_READY("not-ready"),
    BUSY("busy"),
    NO_CAMERA("no-camera"),
    STORAGE_FULL("storage-full"),
    NOT_FOUND("not-found"),
    WIFI_ONLY("wifi-only"),
}

/** [say] is one plain sentence that Unbound can show Pierre as it is. */
data class Refusal(val why: RefusalReason, val say: String)

/**
 * The phone's recorder, as the link uses it. On the phone this is Lapse's Record screen; in the
 * tests it is a pretend one. Every call may come from any thread.
 */
interface LinkRecorder {
    fun status(): LinkStatus

    /** Starts with Lapse's usual settings, or a goal of [minutes]. Null means it started. */
    fun start(noteId: String, title: String, minutes: Int?): Refusal?
    fun pause(): Refusal?
    fun resume(): Refusal?

    /** Ends and saves. It never throws a session away. */
    fun stop(): Refusal?

    /** Finished sessions that were started for this note, oldest first. */
    fun finishedFor(noteId: String): List<FinishedSession>

    /** The finished video of a session, or null if there is none. Only ever read, never changed. */
    fun videoOf(sessionId: String): File?

    /** The phone's name, as Pierre named it. */
    fun deviceName(): String
}

/** A tablet that Pierre allowed. [address] is its Bluetooth address. */
data class Tablet(val address: String, val name: String, val key: ByteArray, val addedAt: Long) {
    override fun equals(other: Any?) = other is Tablet && other.address == address && other.key.contentEquals(key)
    override fun hashCode() = address.hashCode()
}

/** Where allowed tablets and their keys are kept. */
interface TabletStore {
    fun all(): List<Tablet>
    fun byAddress(address: String): Tablet?
    fun save(tablet: Tablet)
    fun remove(address: String)
}

/** Asks Pierre on the phone. Returns true only on Allow; false on Don't allow, no answer, or Lapse not on screen. */
fun interface Approver {
    fun ask(tabletName: String, again: Boolean): Boolean
}

enum class Road { BLUETOOTH, WIFI }
