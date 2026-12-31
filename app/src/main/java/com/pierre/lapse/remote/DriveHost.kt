package com.pierre.lapse.remote

import com.pierre.lapse.drive.SyncPlace
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Which videos wait in his Drive, and since when, so that Lapse can tidy up after itself. */
interface SentVideos {
    fun all(): Map<String, Long>
    fun put(sessionId: String, at: Long)
    fun remove(sessionId: String)
}

/**
 * The phone's side of the road through his Google Drive (docs/LINK.md, "Through Google Drive"). Lapse and Unbound see the
 * same hidden folder there, and nothing else of his Drive. Plain Kotlin, so it is tested without a phone and without Google.
 *
 * One [turn] looks what is new and answers it. A video goes up only when a tablet that he allowed asks for it, and it
 * leaves his Drive when the tablet has it, or after [KEEP_MS] at the latest. Sessions and videos on the phone are only read.
 */
class DriveHost(
    private val phoneId: String,
    private val place: SyncPlace,
    private val refresh: () -> Unit,
    private val recorder: LinkRecorder,
    private val sessions: () -> List<FinishedSession>,
    private val tablets: TabletStore,
    private val approver: Approver,
    private val sent: SentVideos,
    private val now: () -> Long = System::currentTimeMillis,
    /** Told the title of a video on its way up, and null when it is there. */
    private val sending: (String?) -> Unit = {},
    /** The same for a video with notes on its way here. */
    private val taking: (String?) -> Unit = {},
) {
    private var card: String? = null
    private var list: String? = null
    private val denied = LinkedHashSet<String>()

    /** Tablets that were read and not asked about yet. Kept here, because the connection may break right after the file is gone. */
    private val waiting = LinkedHashMap<String, Tablet>()

    /** Blocks. Throws when there is no connection or Google says no; the next turn goes on from there. */
    fun turn() {
        refresh()
        // First who this phone is, so that a tablet finds it before anybody was allowed.
        writeCard()
        place.list(TABLETS).forEach { read(it.name) }
        while (waiting.isNotEmpty()) waiting.entries.first().let { (id, tablet) ->
            waiting -= id
            answer(id, tablet)
        }
        writeSessions()
        place.list(WANTS).forEach { send(it.name) }
        place.list(KEPT).forEach { take(it.name) }
        tidy()
    }

    /** He turned it off: nothing of this phone stays in his Drive. */
    fun leave() {
        refresh()
        place.delete(PHONES + phoneId)
        place.delete(SESSIONS + phoneId)
        for (id in sent.all().keys) {
            place.delete(VIDEOS + id)
            sent.remove(id)
        }
    }

    private fun writeCard() {
        val text = JSONObject().put("version", 1).put("app", "Lapse").put("device", recorder.deviceName())
            .put("allowed", JSONArray(tablets.all().map { LinkServer.nsdId(it.key) }.sorted())).put("denied", JSONArray(denied.toList())).toString()
        if (text == card) return
        place.write(PHONES + phoneId, text.toByteArray(Charsets.UTF_8))
        card = text
    }

    /** A tablet left a key. It leaves the Drive at once, before he is even asked. */
    private fun read(name: String) {
        val asked = place.read(name)?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() }
        // It is meant for another phone of his.
        if (asked != null && asked.optString("phone") != phoneId) return
        val key = asked?.let { runCatching { Base64.getDecoder().decode(it.optString("key")) }.getOrNull() }
        val id = name.removePrefix(TABLETS)
        val good = key != null && key.size == LinkCipher.KEY_BYTES && LinkServer.nsdId(key) == id
        // An old one is from a tablet that no longer waits for it.
        if (good && now() - asked!!.optLong("asked") < WAITS_MS && tablets.byAddress(ADDRESS + id) == null) {
            val device = asked.optString("device").replace(Regex("\\p{Cntrl}"), " ").trim().take(60).ifBlank { "A tablet" }
            waiting[id] = Tablet(ADDRESS + id, device, key!!, now())
        }
        place.delete(name)
    }

    private fun answer(id: String, tablet: Tablet) {
        if (approver.ask(tablet.name, false)) {
            denied -= id
            tablets.save(tablet)
        } else denied += id
        writeCard()
    }

    private fun writeSessions() {
        if (tablets.all().isEmpty()) return
        val all = JSONArray()
        sessions().sortedBy { it.startedAt }.takeLast(MOST_SESSIONS).forEach { all.put(LinkServer.sessionJson(it)) }
        val text = JSONObject().put("version", 1).put("list", all).toString()
        if (text == list) return
        place.write(SESSIONS + phoneId, text.toByteArray(Charsets.UTF_8))
        list = text
    }

    private fun send(name: String) {
        val id = name.removePrefix(WANTS)
        val asked = place.read(name)?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: return
        val allowed = tablets.all().any { LinkServer.nsdId(it.key) == asked.optString("tablet") }
        val noteId = asked.optString("noteId")
        if (allowed && noteId.isNotBlank()) recorder.match(id, noteId, LinkServer.titleIn(asked))
        val video = if (allowed) recorder.videoOf(id) else null
        if (video != null && place.list(VIDEOS + id).none { it.name == VIDEOS + id }) {
            sending(sessions().firstOrNull { it.sessionId == id }?.title ?: "A video")
            try {
                place.send(VIDEOS + id, video.path)
                sent.put(id, now())
            } finally {
                sending(null)
            }
        }
        // Another phone may have it, so only the one that knows the session takes the request away.
        if (video != null || sessions().any { it.sessionId == id }) place.delete(name)
    }

    /** Unbound left a video with his notes in it. */
    private fun take(name: String) {
        val id = name.removePrefix(KEPT)
        val m = place.read(name)?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: return
        val about = LinkServer.aboutIn(m.put("sessionId", id))
        val target = recorder.placeForNotes(id)
        // Another phone may know this session, so only that one takes it.
        if (target == null) return
        val allowed = tablets.all().any { LinkServer.nsdId(it.key) == m.optString("tablet") }
        if (allowed && about != null && about.bytes <= LinkServer.MOST_BYTES) {
            taking(about.title)
            try {
                if (place.fetch(NOTES + id, target.path) && target.length() == about.bytes && VideoHash.sha256(target).equals(about.sha256, ignoreCase = true)) recorder.keepNotes(about, target)
            } finally {
                target.delete()
                taking(null)
            }
        }
        place.delete(NOTES + id)
        place.delete(name)
    }

    private fun tidy() {
        for ((id, at) in sent.all()) {
            val name = VIDEOS + id
            val there = place.list(name).any { it.name == name }
            if (there && now() - at < KEEP_MS) continue
            if (there) place.delete(name)
            sent.remove(id)
        }
    }

    companion object {
        const val PHONES = "lapse/phone/"
        const val SESSIONS = "lapse/sessions/"
        const val TABLETS = "lapse/tablet/"
        const val WANTS = "lapse/want/"
        const val VIDEOS = "lapse/video/"
        /** A video with his notes in it, and what there is to know about it. The second one is written last. */
        const val NOTES = "lapse/notes/"
        const val KEPT = "lapse/kept/"

        /** In place of a Bluetooth address, for a tablet that came through his Drive. */
        const val ADDRESS = "drive:"
        const val WAITS_MS = 10 * 60_000L
        const val KEEP_MS = 7 * 24 * 60 * 60_000L
        private const val MOST_SESSIONS = 60
    }
}
