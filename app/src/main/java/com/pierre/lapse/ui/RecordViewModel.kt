package com.pierre.lapse.ui

import android.app.Application
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.Session
import com.pierre.lapse.data.SessionMode
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.focus.FocusTools
import com.pierre.lapse.media.FrameBuffer
import com.pierre.lapse.media.TimelapseBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class Phase { IDLE, RUNNING, PAUSED, SAVING }

enum class PomoPhase(val label: String) { FOCUS("Focus"), BREAK("Break"), LONG_BREAK("Long break") }

data class RecordState(
    val phase: Phase = Phase.IDLE,
    val mode: SessionMode = SessionMode.STOPWATCH,
    val cameraOn: Boolean = true,
    val frontCamera: Boolean = true,
    val tag: String? = null,
    val goalMin: Int = 60,
    val focusMs: Long = 0,
    val phaseRemainingMs: Long = 0,
    val pomoPhase: PomoPhase = PomoPhase.FOCUS,
    val pomoRound: Int = 1,
    val pomoRoundsTotal: Int = 4,
    val goalReached: Boolean = false,
    val frames: Int = 0,
    val savingProgress: Float = 0f,
    val pausedByLeaving: Boolean = false,
    val lastSavedId: String? = null,
    val message: String? = null,
    /** How the phone is held right now, as a Surface.ROTATION_* value. */
    val deviceRotation: Int = 0,
    /** Orientation locked in when the session started. */
    val sessionRotation: Int = 0,
) {
    /** Rotation frames are captured in: locked during a session, live while idle. */
    val captureRotation: Int get() = if (active || phase == Phase.SAVING) sessionRotation else deviceRotation
    val landscape: Boolean get() = captureRotation % 2 == 1

    val active: Boolean get() = phase == Phase.RUNNING || phase == Phase.PAUSED
    val capturing: Boolean
        get() = phase == Phase.RUNNING && cameraOn &&
            (mode != SessionMode.POMODORO || pomoPhase == PomoPhase.FOCUS)
}

class RecordViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        AppSettings.current.let { RecordState(frontCamera = it.frontCamera, goalMin = it.goalMin) }
    )
    val state: StateFlow<RecordState> = _state.asStateFlow()

    private var tickJob: Job? = null
    private var lastTick = 0L
    private var sessionId: String? = null
    private var startedAt = 0L
    @Volatile
    private var buffer: FrameBuffer? = null
    private val captureLock = Any()
    private var lastCaptureAt = 0L
    private var pomoFocusMs = 0L
    private var pomoBreakMs = 0L
    private var pomoLongBreakMs = 0L
    private var pomoLongEvery = 4

    private val ctx get() = getApplication<Application>()

    // ---- Setup (only while idle) ----

    fun setMode(mode: SessionMode) = idleOnly { it.copy(mode = mode) }
    fun setCameraOn(on: Boolean) = idleOnly { it.copy(cameraOn = on) }
    fun setTag(tag: String?) = _state.update { it.copy(tag = tag) }
    fun setGoalMin(min: Int) = idleOnly { it.copy(goalMin = min.coerceIn(1, 600)) }
    fun flipCamera() = idleOnly { it.copy(frontCamera = !it.frontCamera) }
    fun clearMessage() = _state.update { it.copy(message = null) }
    fun setDeviceRotation(rotation: Int) {
        if (_state.value.deviceRotation != rotation) _state.update { it.copy(deviceRotation = rotation) }
    }
    fun consumeSaved() = _state.update { it.copy(lastSavedId = null) }

    private fun idleOnly(transform: (RecordState) -> RecordState) {
        if (_state.value.phase == Phase.IDLE) _state.update(transform)
    }

    // ---- Session control ----

    fun start() {
        if (_state.value.phase != Phase.IDLE) return
        val s = AppSettings.current
        val id = UUID.randomUUID().toString()
        sessionId = id
        startedAt = System.currentTimeMillis()
        pomoFocusMs = s.pomoFocusMin * 60_000L
        pomoBreakMs = s.pomoBreakMin * 60_000L
        pomoLongBreakMs = s.pomoLongBreakMin * 60_000L
        pomoLongEvery = s.pomoLongBreakEvery.coerceAtLeast(1)
        buffer = if (_state.value.cameraOn) FrameBuffer(File(ctx.cacheDir, "frames/$id")) else null
        lastCaptureAt = 0L
        _state.update {
            it.copy(
                phase = Phase.RUNNING,
                focusMs = 0,
                frames = 0,
                goalReached = false,
                pomoPhase = PomoPhase.FOCUS,
                pomoRound = 1,
                pomoRoundsTotal = s.pomoRounds.coerceAtLeast(1),
                phaseRemainingMs = when (it.mode) {
                    SessionMode.POMODORO -> pomoFocusMs
                    SessionMode.GOAL -> it.goalMin * 60_000L
                    SessionMode.STOPWATCH -> 0
                },
                pausedByLeaving = false,
                lastSavedId = null,
                message = null,
                sessionRotation = it.deviceRotation,
            )
        }
        if (s.dndDuringSession) FocusTools.enableDnd(ctx)
        lastTick = SystemClock.elapsedRealtime()
        startTicker()
    }

    fun pause(byLeaving: Boolean = false) {
        if (_state.value.phase != Phase.RUNNING) return
        tick()
        _state.update { it.copy(phase = Phase.PAUSED, pausedByLeaving = byLeaving) }
    }

    fun resume() {
        if (_state.value.phase != Phase.PAUSED) return
        lastTick = SystemClock.elapsedRealtime()
        _state.update { it.copy(phase = Phase.RUNNING, pausedByLeaving = false) }
    }

    /** Ends the session. Saves it if [save] is true, otherwise throws it away. */
    fun finish(save: Boolean) = finishInternal(save, catchUp = true)

    private fun finishInternal(save: Boolean, catchUp: Boolean) {
        val st = _state.value
        if (!st.active) return
        if (catchUp && st.phase == Phase.RUNNING) tick()
        tickJob?.cancel()
        FocusTools.restoreDnd(ctx)
        val buf = buffer
        buffer = null
        val id = sessionId ?: UUID.randomUUID().toString()
        sessionId = null

        if (!save) {
            buf?.let { b -> viewModelScope.launch(Dispatchers.IO) { b.clear() } }
            resetToIdle(message = "Session discarded")
            return
        }

        val snap = _state.value
        _state.update { it.copy(phase = Phase.SAVING, savingProgress = 0f) }
        viewModelScope.launch {
            val session = withContext(Dispatchers.Default) { buildSession(id, snap, buf) }
            SessionStore.add(session)
            buf?.let { b -> withContext(Dispatchers.IO) { b.clear() } }
            resetToIdle(savedId = session.id, message = if (snap.cameraOn && !session.hasVideo && snap.frames > 0) "Saved, but the video couldn't be made" else null)
        }
    }

    private fun buildSession(id: String, st: RecordState, buf: FrameBuffer?): Session {
        var videoPath: String? = null
        var thumbPath: String? = null
        var frameFocus: List<Long> = emptyList()
        var fps = 30
        val frames = buf?.snapshot().orEmpty()
        if (frames.size >= 2) {
            val dir = SessionStore.sessionsDir()
            val video = File(dir, "$id.mp4")
            val thumb = File(dir, "$id.jpg")
            try {
                val result = TimelapseBuilder.build(frames, video, thumb, st.landscape) { p ->
                    _state.update { it.copy(savingProgress = p) }
                }
                videoPath = video.path
                thumbPath = thumb.takeIf { it.exists() }?.path
                frameFocus = result.frameFocusMs
                fps = result.fps
            } catch (e: Exception) {
                video.delete()
                thumb.delete()
            }
        }
        return Session(
            id = id,
            startedAt = startedAt,
            endedAt = System.currentTimeMillis(),
            focusMs = st.focusMs,
            mode = st.mode,
            tag = st.tag,
            goalMs = if (st.mode == SessionMode.GOAL) st.goalMin * 60_000L else null,
            goalReached = st.goalReached,
            pomodoroRounds = if (st.mode == SessionMode.POMODORO) completedRounds(st) else 0,
            videoPath = videoPath,
            thumbPath = thumbPath,
            frameFocusMs = frameFocus,
            videoFps = fps,
            landscape = videoPath != null && st.landscape,
        )
    }

    private fun completedRounds(st: RecordState): Int =
        if (st.pomoPhase == PomoPhase.FOCUS) st.pomoRound - 1 else st.pomoRound

    private fun resetToIdle(savedId: String? = null, message: String? = null) {
        _state.update {
            RecordState(
                mode = it.mode,
                cameraOn = it.cameraOn,
                frontCamera = it.frontCamera,
                tag = it.tag,
                goalMin = it.goalMin,
                lastSavedId = savedId,
                message = message,
                deviceRotation = it.deviceRotation,
            )
        }
    }

    // ---- Timer ----

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = viewModelScope.launch {
            while (isActive) {
                delay(200)
                tick()
            }
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastTick).coerceAtLeast(0)
        lastTick = now
        val st = _state.value
        if (st.phase != Phase.RUNNING || dt == 0L) return

        when (st.mode) {
            SessionMode.STOPWATCH -> _state.update { it.copy(focusMs = it.focusMs + dt) }
            SessionMode.GOAL -> {
                val focus = st.focusMs + dt
                val goal = st.goalMin * 60_000L
                val reached = !st.goalReached && focus >= goal
                _state.update {
                    it.copy(
                        focusMs = focus,
                        phaseRemainingMs = goal - focus,
                        goalReached = it.goalReached || reached,
                    )
                }
                if (reached) FocusTools.alert(ctx, long = true)
            }
            SessionMode.POMODORO -> pomodoroTick(st, dt)
        }
    }

    private fun pomodoroTick(st: RecordState, dt: Long) {
        val inFocus = st.pomoPhase == PomoPhase.FOCUS
        val remaining = st.phaseRemainingMs - dt
        val focusAdd = if (inFocus) dt else 0L
        if (remaining > 0) {
            _state.update { it.copy(focusMs = it.focusMs + focusAdd, phaseRemainingMs = remaining) }
            return
        }
        // Phase finished. Count only the part of dt that belonged to it.
        val focusPart = if (inFocus) (dt + remaining).coerceAtLeast(0) else 0L
        if (inFocus) {
            if (st.pomoRound >= st.pomoRoundsTotal) {
                _state.update { it.copy(focusMs = it.focusMs + focusPart, phaseRemainingMs = 0, pomoPhase = PomoPhase.BREAK, pomoRound = it.pomoRound) }
                FocusTools.alert(ctx, long = true)
                finishInternal(save = true, catchUp = false)
                return
            }
            val long = st.pomoRound % pomoLongEvery == 0
            _state.update {
                it.copy(
                    focusMs = it.focusMs + focusPart,
                    pomoPhase = if (long) PomoPhase.LONG_BREAK else PomoPhase.BREAK,
                    phaseRemainingMs = if (long) pomoLongBreakMs else pomoBreakMs,
                )
            }
        } else {
            _state.update {
                it.copy(
                    pomoPhase = PomoPhase.FOCUS,
                    pomoRound = it.pomoRound + 1,
                    phaseRemainingMs = pomoFocusMs,
                )
            }
        }
        FocusTools.alert(ctx)
    }

    /** Skips the current Pomodoro phase (start the break early, or end a break early). */
    fun skipPomodoroPhase() {
        val st = _state.value
        if (st.mode != SessionMode.POMODORO || !st.active) return
        if (st.phase == Phase.RUNNING) tick()
        lastTick = SystemClock.elapsedRealtime()
        _state.update { it.copy(phaseRemainingMs = 1) }
        if (_state.value.phase == Phase.RUNNING) tick()
    }

    // ---- Frame capture (called from the camera's analysis thread) ----

    fun shouldCapture(): Boolean {
        val b = buffer ?: return false
        if (!_state.value.capturing) return false
        val now = SystemClock.elapsedRealtime()
        synchronized(captureLock) {
            if (lastCaptureAt != 0L && now - lastCaptureAt < b.intervalMs) return false
            lastCaptureAt = now
        }
        return true
    }

    fun onFrame(bitmap: Bitmap) {
        val b = buffer ?: return
        try {
            b.add(bitmap, _state.value.focusMs)
            _state.update { it.copy(frames = b.size) }
        } catch (e: Exception) {
            // A single failed frame write is skipped.
        }
    }

    override fun onCleared() {
        tickJob?.cancel()
        FocusTools.restoreDnd(ctx)
        super.onCleared()
    }
}
