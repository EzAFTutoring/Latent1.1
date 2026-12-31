@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pierre.lapse.ui.screens

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.NotesVideo
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.media.Corner
import com.pierre.lapse.media.OverlayRenderer
import com.pierre.lapse.media.OverlaySpec
import com.pierre.lapse.media.ShareUtils
import com.pierre.lapse.media.Sticker
import com.pierre.lapse.media.TimerStyle
import com.pierre.lapse.media.VideoExporter
import com.pierre.lapse.media.formatClock
import com.pierre.lapse.remote.RemoteNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

private val EMOJI = listOf("🔥", "📚", "💻", "🎯", "☕", "✅", "🧠", "⏱️", "💪", "🎧", "✍️", "🌙")

@Composable
fun EditorScreen(sessionId: String, onBack: () -> Unit) {
    val notes = RemoteNotes.of(LocalContext.current)
    val shown = remember(sessionId) { SessionStore.get(sessionId)?.let { NotesVideo.shown(it, notes.value[sessionId], SessionStore.sessionsDir()) } }
    val session = shown?.session
    val path = session?.videoPath
    if (session == null || path == null || !File(path).exists()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This session has no video to edit.")
                TextButton(onClick = onBack) { Text("Back") }
            }
        }
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val total = remember(path) { VideoExporter.frameCount(path, session.frameFocusMs.size).coerceAtLeast(1) }
    val retriever = remember(path) {
        MediaMetadataRetriever().apply { runCatching { setDataSource(path) } }
    }
    val retrieverLock = remember { Mutex() }
    DisposableEffect(retriever) { onDispose { runCatching { retriever.release() } } }

    var trim by remember { mutableStateOf(0f..1f) }
    var speed by remember { mutableFloatStateOf(1f) }
    var position by remember { mutableFloatStateOf(0.5f) }
    var showTimer by remember { mutableStateOf(AppSettings.current.timerOverlay) }
    var showTag by remember { mutableStateOf(true) }
    var corner by remember { mutableStateOf(shown?.corner ?: Corner.BOTTOM_LEFT) }
    var style by remember { mutableStateOf(TimerStyle.CLASSIC) }
    var live by remember { mutableStateOf(AppSettings.current.liveTimer) }
    val stickers = remember { mutableStateListOf<Sticker>() }
    var selected by remember { mutableIntStateOf(-1) }
    var addDialog by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var result by remember { mutableStateOf<File?>(null) }

    val frameIndex = ((total - 1) * position).toInt().coerceIn(0, total - 1)
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(frameIndex) {
        val bmp = withContext(Dispatchers.IO) {
            retrieverLock.withLock { runCatching { retriever.getFrameAtIndex(frameIndex) }.getOrNull() }
        }
        if (bmp != null) frame = bmp
    }

    val spec = OverlaySpec(
        showTimer = showTimer,
        corner = corner,
        style = style,
        tag = session.tag,
        showTag = showTag,
        stickers = stickers.toList(),
        live = live,
        totalMs = session.focusMs,
        timeRange = com.pierre.lapse.media.formatTimeRange(session.startedAt, session.endedAt),
    )
    val focusAtFrame = session.frameFocusMs.getOrNull(frameIndex) ?: session.focusMs

    val outFrames = VideoExporter.sourceIndices(total, trim.start, trim.endInclusive, speed).size
    val outSeconds = outFrames / session.videoFps.coerceIn(1, 30).toFloat()

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Edit") },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            },
            actions = {
                TextButton(
                    enabled = !exporting,
                    onClick = {
                        exporting = true
                        progress = 0f
                        val exportSpec = spec
                        val t = trim
                        val sp = speed
                        scope.launch {
                            val file = withContext(Dispatchers.Default) {
                                runCatching {
                                    VideoExporter.export(context, session, t.start, t.endInclusive, sp, exportSpec) { progress = it }
                                }.getOrNull()
                            }
                            exporting = false
                            if (file != null) result = file
                            else Toast.makeText(context, "Export failed", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text("Export", fontWeight = FontWeight.Bold) }
            },
        )

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (session.landscape) 4f / 3f else 3f / 4f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
            ) {
                val wPx = constraints.maxWidth.toFloat()
                val hPx = constraints.maxHeight.toFloat()
                frame?.let {
                    Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(stickers.size) {
                            detectTapGestures { tap ->
                                selected = nearestSticker(stickers, tap.x / wPx, tap.y / hPx, wPx, hPx)
                            }
                        }
                        .pointerInput(stickers.size) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    selected = nearestSticker(stickers, start.x / wPx, start.y / hPx, wPx, hPx)
                                },
                                onDrag = { change, drag ->
                                    val i = selected
                                    if (i in stickers.indices) {
                                        change.consume()
                                        val s = stickers[i]
                                        stickers[i] = s.copy(
                                            x = (s.x + drag.x / wPx).coerceIn(0f, 1f),
                                            y = (s.y + drag.y / hPx).coerceIn(0f, 1f),
                                        )
                                    }
                                },
                            )
                        }
                ) {
                    drawIntoCanvas { c ->
                        OverlayRenderer.draw(c.nativeCanvas, size.width, size.height, spec, focusAtFrame)
                    }
                    val i = selected
                    if (i in stickers.indices) {
                        val s = stickers[i]
                        drawCircle(
                            color = Color.White,
                            radius = s.size * size.width * 0.75f,
                            center = androidx.compose.ui.geometry.Offset(s.x * size.width, s.y * size.height),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text("Preview at ${formatClock(focusAtFrame)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(value = position, onValueChange = { position = it })

            if (exporting) {
                Text("Exporting…")
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }

            EditorSection("Trim") {
                RangeSlider(
                    value = trim,
                    onValueChange = { r ->
                        val startMoved = r.start != trim.start
                        trim = r
                        position = if (startMoved) r.start else r.endInclusive
                    },
                )
                Text(
                    "Clip length about ${"%.1f".format(outSeconds)} s",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            EditorSection("Speed") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.5f, 1f, 1.5f, 2f, 4f).forEach { v ->
                        FilterChip(
                            selected = speed == v,
                            onClick = { speed = v },
                            label = { Text(if (v % 1f == 0f) "${v.toInt()}x" else "${v}x") },
                        )
                    }
                }
            }

            EditorSection("Timer") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show timer", Modifier.weight(1f))
                    Switch(checked = showTimer, onCheckedChange = { showTimer = it })
                }
                if (session.tag != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Show tag", Modifier.weight(1f))
                        Switch(checked = showTag, onCheckedChange = { showTag = it })
                    }
                }
                if (showTimer && style == TimerStyle.CLASSIC) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Count up as it plays", Modifier.weight(1f))
                        Switch(checked = live, onCheckedChange = { live = it })
                    }
                }
                if (showTimer) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimerStyle.entries.forEach { st ->
                            FilterChip(selected = style == st, onClick = { style = st }, label = { Text(st.label) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            Corner.TOP_LEFT to "Top left",
                            Corner.TOP_RIGHT to "Top right",
                            Corner.BOTTOM_LEFT to "Bottom left",
                            Corner.BOTTOM_RIGHT to "Bottom right",
                        ).forEach { (c, label) ->
                            FilterChip(selected = corner == c, onClick = { corner = c }, label = { Text(label) })
                        }
                    }
                }
            }

            EditorSection("Stickers") {
                Text(
                    "Tap a sticker to select it, drag to move it.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { addDialog = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                    if (selected in stickers.indices) {
                        OutlinedButton(onClick = {
                            stickers.removeAt(selected)
                            selected = -1
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Remove")
                        }
                    }
                }
                val sel = selected
                if (sel in stickers.indices) {
                    Text("Size")
                    Slider(
                        value = stickers[sel].size,
                        onValueChange = { v -> if (sel in stickers.indices) stickers[sel] = stickers[sel].copy(size = v) },
                        valueRange = 0.04f..0.35f,
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (addDialog) {
        var custom by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("Add sticker") },
            text = {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        EMOJI.forEach { e ->
                            TextButton(onClick = {
                                stickers.add(Sticker(e, 0.5f, 0.4f, 0.14f))
                                selected = stickers.lastIndex
                                addDialog = false
                            }) { Text(e, style = MaterialTheme.typography.headlineSmall) }
                        }
                    }
                    OutlinedTextField(
                        value = custom,
                        onValueChange = { custom = it.take(40) },
                        label = { Text("Or type text") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = custom.isNotBlank(),
                    onClick = {
                        stickers.add(Sticker(custom.trim(), 0.5f, 0.3f, 0.08f))
                        selected = stickers.lastIndex
                        addDialog = false
                    },
                ) { Text("Add text") }
            },
            dismissButton = { TextButton(onClick = { addDialog = false }) { Text("Cancel") } },
        )
    }

    result?.let { file ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = { Text("Video ready") },
            text = { Text("Share it or save it to your gallery.") },
            confirmButton = {
                Button(onClick = { ShareUtils.share(context, file, "video/mp4") }) { Text("Share") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val ok = ShareUtils.saveToGallery(context, file, "video/mp4")
                        Toast.makeText(context, if (ok) "Saved to Movies/Lapse" else "Couldn't save", Toast.LENGTH_SHORT).show()
                    }) { Text("Save") }
                    TextButton(onClick = { result = null }) { Text("Done") }
                }
            },
        )
    }
}

private fun nearestSticker(list: List<Sticker>, x: Float, y: Float, w: Float, h: Float): Int {
    var best = -1
    var bestDist = Float.MAX_VALUE
    list.forEachIndexed { i, s ->
        val d = hypot((s.x - x) * w, (s.y - y) * h)
        val reach = maxOf(s.size * w, 60f)
        if (d < reach && d < bestDist) {
            best = i
            bestDist = d
        }
    }
    return best
}

@Composable
private fun EditorSection(title: String, content: @Composable () -> Unit) {
    Spacer(Modifier.height(12.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
        Spacer(Modifier.height(12.dp))
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        content()
    }
}
