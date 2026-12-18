package com.pierre.lapse.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * A running session's progress, saved to disk every few seconds. If the phone dies or the app
 * is killed mid-session, the draft and its frames are still there, and the next launch turns
 * them into a normal saved session.
 */
data class Draft(
    val id: String,
    val startedAt: Long,
    val updatedAt: Long,
    val focusMs: Long,
    val mode: SessionMode,
    val tag: String?,
    val goalMin: Int,
    val goalReached: Boolean,
    val pomodoroRounds: Int,
    val landscape: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("startedAt", startedAt)
        put("updatedAt", updatedAt)
        put("focusMs", focusMs)
        put("mode", mode.name)
        put("tag", tag ?: JSONObject.NULL)
        put("goalMin", goalMin)
        put("goalReached", goalReached)
        put("pomodoroRounds", pomodoroRounds)
        put("landscape", landscape)
    }

    companion object {
        fun fromJson(o: JSONObject) = Draft(
            id = o.getString("id"),
            startedAt = o.optLong("startedAt"),
            updatedAt = o.optLong("updatedAt"),
            focusMs = o.optLong("focusMs"),
            mode = SessionMode.from(o.optString("mode")),
            tag = if (o.isNull("tag")) null else o.optString("tag").takeIf { it.isNotEmpty() },
            goalMin = o.optInt("goalMin", 60),
            goalReached = o.optBoolean("goalReached"),
            pomodoroRounds = o.optInt("pomodoroRounds"),
            landscape = o.optBoolean("landscape"),
        )
    }
}

object Drafts {
    private const val FILE = "draft.json"

    private fun root(context: Context): File =
        File(context.applicationContext.filesDir, "drafts").apply { if (!exists()) mkdirs() }

    fun dir(context: Context, id: String): File = File(root(context), id)

    fun framesDir(context: Context, id: String): File = File(dir(context, id), "frames")

    /** Writes the draft atomically, so a sudden power loss never leaves a half-written file. */
    fun write(context: Context, draft: Draft) {
        val d = dir(context, draft.id)
        if (!d.exists()) d.mkdirs()
        val target = File(d, FILE)
        val tmp = File(d, "$FILE.tmp")
        tmp.writeText(draft.toJson().toString())
        if (!tmp.renameTo(target)) {
            target.writeText(draft.toJson().toString())
            tmp.delete()
        }
    }

    /** Reads a draft, falling back to the temp file if power was lost before it was renamed. */
    fun read(dir: File): Draft? = listOf(FILE, "$FILE.tmp").firstNotNullOfOrNull { name ->
        runCatching { Draft.fromJson(JSONObject(File(dir, name).readText())) }.getOrNull()
    }

    /** Folders of sessions that were never finished. */
    fun pending(context: Context): List<File> =
        root(context).listFiles()?.filter { it.isDirectory }.orEmpty()

    fun delete(context: Context, id: String) {
        dir(context, id).deleteRecursively()
    }
}
