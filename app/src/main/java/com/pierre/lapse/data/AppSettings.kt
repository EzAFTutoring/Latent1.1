package com.pierre.lapse.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

data class SettingsState(
    val pomoFocusMin: Int = 25,
    val pomoBreakMin: Int = 5,
    val pomoLongBreakMin: Int = 15,
    val pomoRounds: Int = 4,
    val pomoLongBreakEvery: Int = 4,
    val goalMin: Int = 60,
    val dailyGoalMin: Int = 120,
    val frontCamera: Boolean = true,
    val timerOverlay: Boolean = true,
    val liveTimer: Boolean = true,
    val dimScreen: Boolean = true,
    val keepScreenOn: Boolean = true,
    val dndDuringSession: Boolean = false,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 18,
    val reminderMinute: Int = 0,
    val tags: List<String> = DEFAULT_TAGS,
    /** Minutes away from the app before a paused session ends and saves itself (0 = right away). */
    val autoSaveAfterMin: Int = 10,
) {
    companion object {
        val DEFAULT_TAGS = listOf("Study", "Work", "Practice", "Reading", "Coding")
    }
}

object AppSettings {
    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    val current: SettingsState get() = _state.value

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("lapse_settings", Context.MODE_PRIVATE)
        prefs = p
        val d = SettingsState()
        _state.value = SettingsState(
            pomoFocusMin = p.getInt("pomoFocusMin", d.pomoFocusMin),
            pomoBreakMin = p.getInt("pomoBreakMin", d.pomoBreakMin),
            pomoLongBreakMin = p.getInt("pomoLongBreakMin", d.pomoLongBreakMin),
            pomoRounds = p.getInt("pomoRounds", d.pomoRounds),
            pomoLongBreakEvery = p.getInt("pomoLongBreakEvery", d.pomoLongBreakEvery),
            goalMin = p.getInt("goalMin", d.goalMin),
            dailyGoalMin = p.getInt("dailyGoalMin", d.dailyGoalMin),
            frontCamera = p.getBoolean("frontCamera", d.frontCamera),
            timerOverlay = p.getBoolean("timerOverlay", d.timerOverlay),
            liveTimer = p.getBoolean("liveTimer", d.liveTimer),
            dimScreen = p.getBoolean("dimScreen", d.dimScreen),
            keepScreenOn = p.getBoolean("keepScreenOn", d.keepScreenOn),
            dndDuringSession = p.getBoolean("dndDuringSession", d.dndDuringSession),
            reminderEnabled = p.getBoolean("reminderEnabled", d.reminderEnabled),
            reminderHour = p.getInt("reminderHour", d.reminderHour),
            reminderMinute = p.getInt("reminderMinute", d.reminderMinute),
            tags = p.getString("tags", null)?.let { parseTags(it) } ?: d.tags,
            autoSaveAfterMin = p.getInt("autoSaveAfterMin", d.autoSaveAfterMin).coerceIn(0, 60),
        )
    }

    fun update(transform: (SettingsState) -> SettingsState) {
        val next = transform(_state.value)
        _state.value = next
        prefs?.edit()?.apply {
            putInt("pomoFocusMin", next.pomoFocusMin)
            putInt("pomoBreakMin", next.pomoBreakMin)
            putInt("pomoLongBreakMin", next.pomoLongBreakMin)
            putInt("pomoRounds", next.pomoRounds)
            putInt("pomoLongBreakEvery", next.pomoLongBreakEvery)
            putInt("goalMin", next.goalMin)
            putInt("dailyGoalMin", next.dailyGoalMin)
            putBoolean("frontCamera", next.frontCamera)
            putBoolean("timerOverlay", next.timerOverlay)
            putBoolean("liveTimer", next.liveTimer)
            putBoolean("dimScreen", next.dimScreen)
            putBoolean("keepScreenOn", next.keepScreenOn)
            putBoolean("dndDuringSession", next.dndDuringSession)
            putBoolean("reminderEnabled", next.reminderEnabled)
            putInt("reminderHour", next.reminderHour)
            putInt("reminderMinute", next.reminderMinute)
            putString("tags", JSONArray(next.tags).toString())
            putInt("autoSaveAfterMin", next.autoSaveAfterMin)
            apply()
        }
    }

    private fun parseTags(raw: String): List<String> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) {
        SettingsState.DEFAULT_TAGS
    }
}
