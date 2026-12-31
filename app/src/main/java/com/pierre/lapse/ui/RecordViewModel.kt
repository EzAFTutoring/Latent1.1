package com.pierre.lapse.ui

import android.app.Application
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.Draft
import com.pierre.lapse.data.Drafts
import com.pierre.lapse.data.Session
import com.pierre.lapse.data.SessionMode
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.focus.FocusTools
import com.pierre.lapse.media.FrameBuffer
import com.pierre.lapse.media.TimelapseBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.BitmapFactory
import java.io.File
import java.util.Collections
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

/**
 * Saving a session runs here rather than in viewModelScope, so it still finishes if the screen
 * is closed while the timelapse is being made.
 */
private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Ids of sessions being saved, discarded or recovered right now, so no two jobs touch one. */
private val busyIds: MutableSet<String> = Collections.synchronizedSet(HashSet())

class RecordViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        AppSettings.current.let { RecordState(frontCamera = it.frontCamera, goalMin = it.goalMin) }
    )
    val state: StateFlow<RecordState> = _state.asStateFlow()

    private var tickJob: Job? = null
    private var lastTick = 0L
    @Volatile
    private var sessionId: String? = null
    /** The running session's id, so a link from Unbound can be saved with it. */
    val currentSessionId: String? get() = sessionId
    private var startedAt = 0L
    @Volatile
    private var buffer: FrameBuffer? = null
    private val captureLock = Any()
    private var lastCaptureAt = 0L
    private var pomoFocusMs = 0L
    private var pomoBreakMs = 0L
    private var pomoLongBreakMs = 0L
    private var pomoLongEvery = 4

    // Auto-save: the draft on disk, and the timer that runs while you're away from the app.
    private val draftLock = Any()
    private var draftId: String? = null
    private var draftWrittenAt = 0L
    private var lastDraftTick = 0L
    private var autoSaveJob: Job? = null
    private var leftAtElapsed = 0L
    private var leftAtWall = 0L

    private val ctx get() = getApplication<Application>()

    init {
        recoverDrafts()
    }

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
        buffer = if (_state.value.cameraOn) FrameBuffer(Drafts.framesDir(ctx, id)) else null
        lastCaptureAt = 0L
        synchronized(draftLock) {
            draftId = id
            draftWrittenAt = 0L
        }
        cancelAwayTimer()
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
        lastDraftTick = lastTick
        saveDraft()
        startTicker()
    }

    fun pause(byLeaving: Boolean = false) {
        if (_state.value.phase == Phase.RUNNING) {
            tick()
            if (_state.value.phase == Phase.RUNNING) {
                _state.update { it.copy(phase = Phase.PAUSED, pausedByLeaving = byLeaving) }
                saveDraft()
            }
        }
        // Leaving the app starts the away timer, also when the session was already paused.
        if (byLeaving && _state.value.phase == Phase.PAUSED) startAwayTimer()
    }

    fun resume() {
        if (_state.value.phase != Phase.PAUSED) return
        cancelAwayTimer()
        lastTick = SystemClock.elapsedRealtime()
        lastDraftTick = lastTick
        _state.update { it.copy(phase = Phase.RUNNING, pausedByLeaving = false) }
        saveDraft()
    }

    /** The app is in the foreground again. Saves the session if you were away longer than the limit. */
    fun onReturn() {
        if (leftAtElapsed == 0L || !_state.value.active) return
        val away = SystemClock.elapsedRealtime() - leftAtElapsed
        if (away >= awayLimitMs()) autoSave() else cancelAwayTimer()
    }

    private fun awayLimitMs(): Long = AppSettings.current.autoSaveAfterMin.coerceIn(0, 60) * 60_000L

    private fun startAwayTimer() {
        autoSaveJob?.cancel()
        leftAtElapsed = SystemClock.elapsedRealtime()
        leftAtWall = System.currentTimeMillis()
        val limit = awayLimitMs()
        if (limit <= 0L) {
            autoSave()
            return
        }
        autoSaveJob = viewModelScope.launch {
            delay(limit)
            autoSaveJob = null
            autoSave()
        }
    }

    private fun cancelAwayTimer() {
        autoSaveJob?.cancel()
        autoSaveJob = null
        leftAtElapsed = 0L
        leftAtWall = 0L
    }

    /** Ends and saves a session you left. It counts as ended when you left. */
    private fun autoSave() {
        if (!_state.value.active || leftAtElapsed == 0L) return
        val endedAt = leftAtWall.takeIf { it > 0L } ?: System.currentTimeMillis()
        finishInternal(save = true, catchUp = false, endedAt = endedAt, note = "Saved automatically while you were away")
    }

    /** Ends the session. Saves it if [save] is true, otherwise throws it away. */
    fun finish(save: Boolean) = finishInternal(save, catchUp = true)

    private fun finishInternal(
        save: Boolean,
        catchUp: Boolean,
        endedAt: Long? = null,
        note: String? = null,
    ) {
        val st = _state.value
        if (!st.active) return
        if (catchUp && st.phase == Phase.RUNNING) tick()
        tickJob?.cancel()
        cancelAwayTimer()
        FocusTools.restoreDnd(ctx)
        val buf = buffer
        buffer = null
        val id = sessionId ?: UUID.randomUUID().toString()
        // The final numbers go to disk first, so a crash while the video is made loses nothing.
        if (save) saveDraft(now = true)
        synchronized(draftLock) { if (draftId == id) draftId = null }
        busyIds.add(id)
        sessionId = null

        if (!save) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    buf?.clear()
                    Drafts.delete(ctx, id)
                } finally {
                    busyIds.remove(id)
                }
            }
            resetToIdle(message = "Session discarded")
            return
        }

        val snap = _state.value
        val sessionStart = startedAt
        val end = endedAt ?: System.currentTimeMillis()
        _state.update { it.copy(phase = Phase.SAVING, savingProgress = 0f) }
        saveScope.launch {
            try {
                val session = withContext(Dispatchers.Default) { buildSession(id, snap, buf, sessionStart, end) }
                SessionStore.add(session)
                withContext(Dispatchers.IO) {
                    buf?.clear()
                    Drafts.delete(ctx, id)
                }
                val videoFailed = snap.cameraOn && !session.hasVideo && snap.frames > 0
                resetToIdle(savedId = session.id, message = if (videoFailed) "Saved, but the video couldn't be made" else note)
            } finally {
                busyIds.remove(id)
            }
        }
    }

    private class Video(val path: String, val thumbPath: String?, val frameFocusMs: List<Long>, val frameAt: List<Long>, val fps: Int) {
        /** From the start of the session, which can never be after its first picture. */
        fun frameAtMs(startedAt: Long) = frameAt.map { (it - startedAt).coerceAtLeast(0) }
    }

    /** Builds the timelapse video and thumbnail. Returns null if there are too few frames or it fails. */
    private fun makeVideo(
        id: String,
        frames: List<FrameBuffer.Frame>,
        landscape: Boolean,
        onProgress: (Float) -> Unit,
    ): Video? {
        if (frames.size < 2) return null
        val dir = SessionStore.sessionsDir()
        val video = File(dir, "$id.mp4")
        val thumb = File(dir, "$id.jpg")
        return try {
            val result = TimelapseBuilder.build(frames, video, thumb, landscape, onProgress)
            Video(video.path, thumb.takeIf { it.exists() }?.path, result.frameFocusMs, result.frameAt, result.fps)
        } catch (e: Exception) {
            video.delete()
            thumb.delete()
            null
        }
    }

    private fun buildSession(id: String, st: RecordState, buf: FrameBuffer?, sessionStart: Long, endedAt: Long): Session {
        val frames = buf?.snapshot().orEmpty()
        val video = makeVideo(id, frames, st.landscape) { p -> _state.update { it.copy(savingProgress = p) } }
        val videoPath = video?.path
        val thumbPath = video?.thumbPath
        val frameFocus = video?.frameFocusMs.orEmpty()
        val fps = video?.fps ?: 30
        return Session(
            id = id,
            startedAt = sessionStart,
            endedAt = endedAt,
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
            frameAtMs = video?.frameAtMs(sessionStart).orEmpty(),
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
                val now = SystemClock.elapsedRealtime()
                if (_state.value.phase == Phase.RUNNING && now - lastDraftTick >= DRAFT_EVERY_MS) {
                    lastDraftTick = now
                    saveDraft()
                }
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

    // ---- Drafts (auto-save) ----

    private fun currentDraft(): Draft? {
        val id = sessionId ?: return null
        val st = _state.value
        if (!st.active) return null
        return Draft(
            id = id,
            startedAt = startedAt,
            updatedAt = System.currentTimeMillis(),
            focusMs = st.focusMs,
            mode = st.mode,
            tag = st.tag,
            goalMin = st.goalMin,
            goalReached = st.goalReached,
            pomodoroRounds = if (st.mode == SessionMode.POMODORO) completedRounds(st) else 0,
            landscape = st.landscape,
        )
    }

    /** Writes the running session's progress to disk, in the background unless [now] is true. */
    private fun saveDraft(now: Boolean = false) {
        val draft = currentDraft() ?: return
        if (now) writeDraft(draft) else viewModelScope.launch(Dispatchers.IO) { writeDraft(draft) }
    }

    private fun writeDraft(draft: Draft) {
        synchronized(draftLock) {
            // Never write for a session that has ended, and never let an older write win.
            if (draftId != draft.id || draft.updatedAt < draftWrittenAt) return
            try {
                Drafts.write(ctx, draft)
                draftWrittenAt = draft.updatedAt
            } catch (e: Exception) {
                // The next write tries again.
            }
        }
    }

    /** Saves every session that was cut off (phone died, app killed) the last time. */
    private fun recoverDrafts() {
        saveScope.launch {
            val count = withContext(Dispatchers.IO) {
                var n = 0
                for (dir in Drafts.pending(ctx)) {
                    val id = dir.name
                    if (id == sessionId || !busyIds.add(id)) continue
                    try {
                        if (recoverDraft(dir)) n++
                    } catch (e: Exception) {
                        // Left on disk; the next launch tries again.
                    } finally {
                        busyIds.remove(id)
                    }
                }
                n
            }
            if (count > 0) {
                val msg = if (count == 1) "Recovered your unfinished session" else "Recovered $count unfinished sessions"
                _state.update { it.copy(message = msg) }
            }
        }
    }

    private fun recoverDraft(dir: File): Boolean {
        val id = dir.name
        // Already saved (the app died just before cleaning up): only the leftovers go.
        if (SessionStore.get(id) != null) {
            dir.deleteRecursively()
            return false
        }
        val frames = FrameBuffer.load(File(dir, "frames"))
        val draft = Drafts.read(dir) ?: draftFromFrames(id, frames)
        if (draft == null || (draft.focusMs <= 0L && frames.size < 2)) {
            dir.deleteRecursively()
            return false
        }
        // The last frame can be a few seconds newer than the last draft write.
        val focusMs = maxOf(draft.focusMs, frames.lastOrNull()?.focusMs ?: 0L)
        val endedAt = maxOf(draft.updatedAt, frames.lastOrNull()?.file?.lastModified() ?: 0L)
        val video = makeVideo(id, frames, draft.landscape) { }
        SessionStore.add(
            Session(
                id = id,
                startedAt = draft.startedAt,
                endedAt = endedAt,
                focusMs = focusMs,
                mode = draft.mode,
                tag = draft.tag,
                goalMs = if (draft.mode == SessionMode.GOAL) draft.goalMin * 60_000L else null,
                goalReached = draft.goalReached || (draft.mode == SessionMode.GOAL && focusMs >= draft.goalMin * 60_000L),
                pomodoroRounds = draft.pomodoroRounds,
                videoPath = video?.path,
                thumbPath = video?.thumbPath,
                frameFocusMs = video?.frameFocusMs.orEmpty(),
                videoFps = video?.fps ?: 30,
                landscape = video != null && draft.landscape,
                frameAtMs = video?.frameAtMs(draft.startedAt).orEmpty(),
            )
        )
        dir.deleteRecursively()
        return true
    }

    /** For a session whose draft file is missing but whose frames survived. */
    private fun draftFromFrames(id: String, frames: List<FrameBuffer.Frame>): Draft? {
        if (frames.size < 2) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(frames.first().file.path, opts)
        return Draft(
            id = id,
            startedAt = frames.first().file.lastModified(),
            updatedAt = frames.last().file.lastModified(),
            focusMs = frames.last().focusMs,
            mode = SessionMode.STOPWATCH,
            tag = null,
            goalMin = 60,
            goalReached = false,
            pomodoroRounds = 0,
            landscape = opts.outWidth > opts.outHeight,
        )
    }

    override fun onCleared() {
        tickJob?.cancel()
        // The screen is going away mid-session: keep its progress so the next launch saves it.
        if (_state.value.active) saveDraft(now = true)
        FocusTools.restoreDnd(ctx)
        super.onCleared()
    }

    private companion object {
        const val DRAFT_EVERY_MS = 5_000L
    }
}
