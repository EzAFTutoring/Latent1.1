package com.pierre.lapse.data

import org.json.JSONArray
import org.json.JSONObject

enum class SessionMode(val label: String) {
    STOPWATCH("Stopwatch"),
    GOAL("Goal"),
    POMODORO("Pomodoro");

    companion object {
        fun from(name: String?): SessionMode =
            entries.firstOrNull { it.name == name } ?: STOPWATCH
    }
}

/**
 * One finished focus session.
 *
 * [frameFocusMs] holds, for every frame of the saved timelapse video, the focus time that had
 * elapsed when that frame was captured. The editor uses it to draw a running timer on exports.
 *
 * [frameAtMs] holds, for the same frames, the milliseconds from [startedAt] by the phone's clock, so
 * breaks count. Empty for sessions from before 1.5.0.
 */
data class Session(
    val id: String,
    val startedAt: Long,
    val endedAt: Long,
    val focusMs: Long,
    val mode: SessionMode,
    val tag: String?,
    val goalMs: Long?,
    val goalReached: Boolean,
    val pomodoroRounds: Int,
    val videoPath: String?,
    val thumbPath: String?,
    val frameFocusMs: List<Long>,
    val videoFps: Int,
    val landscape: Boolean = false,
    val frameAtMs: List<Long> = emptyList(),
) {
    val hasVideo: Boolean get() = videoPath != null

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("startedAt", startedAt)
        put("endedAt", endedAt)
        put("focusMs", focusMs)
        put("mode", mode.name)
        put("tag", tag ?: JSONObject.NULL)
        put("goalMs", goalMs ?: JSONObject.NULL)
        put("goalReached", goalReached)
        put("pomodoroRounds", pomodoroRounds)
        put("videoPath", videoPath ?: JSONObject.NULL)
        put("thumbPath", thumbPath ?: JSONObject.NULL)
        put("frameFocusMs", JSONArray().also { arr -> frameFocusMs.forEach { arr.put(it) } })
        put("videoFps", videoFps)
        put("landscape", landscape)
        if (frameAtMs.isNotEmpty()) put("frameAtMs", JSONArray().also { arr -> frameAtMs.forEach { arr.put(it) } })
    }

    companion object {
        fun fromJson(o: JSONObject): Session {
            fun longs(key: String): List<Long> {
                val array = o.optJSONArray(key) ?: return emptyList()
                return (0 until array.length()).map { array.optLong(it) }
            }
            return Session(
                id = o.getString("id"),
                startedAt = o.optLong("startedAt"),
                endedAt = o.optLong("endedAt"),
                focusMs = o.optLong("focusMs"),
                mode = SessionMode.from(o.optString("mode")),
                tag = o.optStringOrNull("tag"),
                goalMs = if (o.isNull("goalMs") || !o.has("goalMs")) null else o.optLong("goalMs"),
                goalReached = o.optBoolean("goalReached"),
                pomodoroRounds = o.optInt("pomodoroRounds"),
                videoPath = o.optStringOrNull("videoPath"),
                thumbPath = o.optStringOrNull("thumbPath"),
                frameFocusMs = longs("frameFocusMs"),
                videoFps = o.optInt("videoFps", 30),
                landscape = o.optBoolean("landscape", false),
                frameAtMs = longs("frameAtMs"),
            )
        }

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
    }
}
