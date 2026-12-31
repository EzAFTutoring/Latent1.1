@file:OptIn(ExperimentalMaterial3Api::class)

package com.pierre.lapse.ui.screens

import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.pierre.lapse.media.OverlayRenderer
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.NotesVideo
import com.pierre.lapse.data.Session
import com.pierre.lapse.data.SessionMode
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.data.Stats
import com.pierre.lapse.media.Corner
import com.pierre.lapse.media.OverlaySpec
import com.pierre.lapse.media.ShareCard
import com.pierre.lapse.media.ShareUtils
import com.pierre.lapse.media.VideoExporter
import com.pierre.lapse.media.formatClock
import com.pierre.lapse.media.formatTimeRange
import com.pierre.lapse.remote.RemoteNotes
import com.pierre.lapse.ui.theme.RecordRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SessionDetailScreen(sessionId: String, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val sessions by SessionStore.sessions.collectAsState()
    val notes by RemoteNotes.of(LocalContext.current).collectAsState()
    val saved = sessions.firstOrNull { it.id == sessionId }
    if (saved == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This session no longer exists.")
                TextButton(onClick = onBack) { Text("Back") }
            }
        }
        return
    }

    // The video with his notes in it, if there is one and he wants to see it.
    val shown = remember(saved, notes[sessionId]) { NotesVideo.shown(saved, notes[sessionId], SessionStore.sessionsDir()) }
    val session = shown.session

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var confirmDelete by remember { mutableStateOf(false) }
    var tagDialog by remember { mutableStateOf(false) }

    fun defaultExport(after: (File) -> Unit) {
        if (busy != null) return
        busy = "Preparing video"
        progress = 0f
        scope.launch {
            val file = withContext(Dispatchers.Default) {
                runCatching {
                    VideoExporter.export(
                        context, session,
                        spec = OverlaySpec(
                            showTimer = AppSettings.current.timerOverlay,
                            corner = shown.corner,
                            tag = session.tag,
                            live = AppSettings.current.liveTimer,
                            totalMs = session.focusMs,
                            timeRange = formatTimeRange(session.startedAt, session.endedAt),
                        ),
                        onProgress = { progress = it },
                    )
                }.getOrNull()
            }
            busy = null
            if (file != null) after(file)
            else Toast.makeText(context, "Couldn't export the video", Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(session.startedAt))) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            },
            actions = {
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = RecordRed)
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            if (session.videoPath != null && File(session.videoPath).exists()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(if (session.landscape) 4f / 3f else 3f / 4f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    key(session.videoPath) { LoopingVideo(session, shown.corner) }
                }
                if (shown.hasNotes) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = shown.showsNotes, onClick = { RemoteNotes.change(sessionId) { it.copy(showsOriginal = false) } }, label = { Text("With my notes") })
                        FilterChip(selected = !shown.showsNotes, onClick = { RemoteNotes.change(sessionId) { it.copy(showsOriginal = true) } }, label = { Text("Original") })
                    }
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Timer-only session", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(formatClock(session.focusMs), style = com.pierre.lapse.ui.theme.ClockStyle, fontSize = 56.sp)
            Text(describe(session), color = MaterialTheme.colorScheme.onSurfaceVariant)

            busy?.let { label ->
                Spacer(Modifier.height(12.dp))
                Text(label)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(20.dp))
            if (session.hasVideo) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { defaultExport { ShareUtils.share(context, it, "video/mp4") } }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Share video")
                    }
                    OutlinedButton(onClick = { onEdit(session.id) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Edit, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Edit")
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        defaultExport { f ->
                            val ok = ShareUtils.saveToGallery(context, f, "video/mp4")
                            Toast.makeText(context, if (ok) "Saved to Movies/Lapse" else "Couldn't save", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Save video to gallery")
                }
                Spacer(Modifier.height(12.dp))
            }
            com.pierre.lapse.link.SessionNoteLink(session.id)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val card = withContext(Dispatchers.IO) {
                                runCatching { ShareCard.render(context, session, Stats.currentStreak(sessions)) }.getOrNull()
                            }
                            if (card != null) ShareUtils.share(context, card, "image/png")
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Image, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Share sticker")
                }
                OutlinedButton(onClick = { tagDialog = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Tag, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(session.tag ?: "Add tag")
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this session?") },
            text = { Text("The video and its focus time are removed from your stats. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    SessionStore.delete(session.id)
                    onBack()
                }) { Text("Delete", color = RecordRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    if (tagDialog) {
        val tags = AppSettings.current.tags
        AlertDialog(
            onDismissRequest = { tagDialog = false },
            title = { Text("Tag") },
            text = {
                Column {
                    TextButton(onClick = { SessionStore.update(saved.copy(tag = null)); tagDialog = false }) { Text("No tag") }
                    tags.forEach { t ->
                        TextButton(onClick = { SessionStore.update(saved.copy(tag = t)); tagDialog = false }) { Text(t) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { tagDialog = false }) { Text("Close") } },
        )
    }
}

private fun describe(s: Session): String {
    val time = SimpleDateFormat("h:mm a", Locale.getDefault())
    val parts = mutableListOf<String>()
    s.tag?.let { parts.add(it) }
    parts.add(s.mode.label)
    if (s.mode == SessionMode.GOAL && s.goalMs != null) {
        parts.add(if (s.goalReached) "goal of ${s.goalMs / 60_000} min reached" else "goal of ${s.goalMs / 60_000} min")
    }
    if (s.mode == SessionMode.POMODORO) parts.add("${s.pomodoroRounds} rounds")
    parts.add("${time.format(Date(s.startedAt))} to ${time.format(Date(s.endedAt))}")
    return parts.joinToString(" · ")
}

/** Plays the timelapse on a loop with the study timer counting up on top, in sync with the video. */
@Composable
private fun LoopingVideo(session: Session, corner: Corner) {
    val path = session.videoPath ?: return
    var player by remember { mutableStateOf<VideoView?>(null) }
    var focusNow by remember(session.id) { mutableLongStateOf(session.frameFocusMs.firstOrNull() ?: 0L) }

    LaunchedEffect(player) {
        val v = player ?: return@LaunchedEffect
        val frames = session.frameFocusMs
        val fps = session.videoFps.coerceIn(1, 30)
        while (isActive) {
            val pos = runCatching { v.currentPosition }.getOrDefault(0).toLong()
            val dur = runCatching { v.duration }.getOrDefault(-1).toLong()
            focusNow = when {
                frames.isNotEmpty() -> frames[(pos * fps / 1000).toInt().coerceIn(0, frames.lastIndex)]
                dur > 0 -> session.focusMs * pos.coerceAtMost(dur) / dur
                else -> session.focusMs
            }
            delay(40)
        }
    }

    val live by AppSettings.state.collectAsState()
    val spec = OverlaySpec(
        showTimer = true,
        corner = corner,
        tag = session.tag,
        live = live.liveTimer,
        totalMs = session.focusMs,
        timeRange = formatTimeRange(session.startedAt, session.endedAt),
    )
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    setVideoPath(path)
                    setOnPreparedListener { mp ->
                        mp.isLooping = true
                        mp.setVolume(0f, 0f)
                        start()
                    }
                    player = this
                }
            },
            onRelease = {
                it.stopPlayback()
                player = null
            },
            modifier = Modifier.fillMaxSize(),
        )
        Canvas(Modifier.fillMaxSize()) {
            drawIntoCanvas { c -> OverlayRenderer.draw(c.nativeCanvas, size.width, size.height, spec, focusNow) }
        }
    }
}
