@file:OptIn(ExperimentalMaterial3Api::class)

package com.pierre.lapse.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.SessionMode
import com.pierre.lapse.media.formatClock
import com.pierre.lapse.ui.Phase
import com.pierre.lapse.ui.PomoPhase
import com.pierre.lapse.ui.RecordState
import com.pierre.lapse.ui.RecordViewModel
import com.pierre.lapse.ui.theme.Accent
import com.pierre.lapse.ui.theme.ClockStyle
import com.pierre.lapse.ui.theme.Muted
import com.pierre.lapse.ui.theme.RecordRed
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

@Composable
fun RecordScreen(vm: RecordViewModel, onOpenSession: (String) -> Unit) {
    val state by vm.state.collectAsState()
    val settings by AppSettings.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        if (!granted) vm.setCameraOn(false)
    }

    // Leaving the app pauses the session, just like the recording. Coming back after the
    // auto-save limit ends and saves it.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.pause(byLeaving = true)
            if (event == Lifecycle.Event.ON_START) vm.onReturn()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Follow how the phone is held. The screen stays portrait; frames are captured upright.
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 60..119 -> Surface.ROTATION_270
                    in 241..300 -> Surface.ROTATION_90
                    in 150..209 -> Surface.ROTATION_180
                    in 0..30, in 330..359 -> Surface.ROTATION_0
                    else -> return // between positions: keep the last one
                }
                vm.setDeviceRotation(rotation)
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    val iconRotation by animateFloatAsState(
        targetValue = when (state.deviceRotation) {
            Surface.ROTATION_90 -> 90f
            Surface.ROTATION_270 -> -90f
            else -> 0f
        },
        animationSpec = tween(250),
        label = "iconRotation",
    )

    // Controls fade out a few seconds into a session; the screen dims a little later.
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var controlsVisible by remember { mutableStateOf(true) }
    var dimmed by remember { mutableStateOf(false) }
    val running = state.phase == Phase.RUNNING
    LaunchedEffect(running, lastTouch) {
        controlsVisible = true
        if (running) {
            delay(4_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(running, settings.dimScreen, lastTouch) {
        dimmed = false
        if (running && settings.dimScreen) {
            delay(8_000)
            dimmed = true
        }
    }
    val controlsAlpha by animateFloatAsState(if (controlsVisible || !running) 1f else 0f, tween(400), label = "controls")

    val activity = context as? Activity
    DisposableEffect(state.active, settings.keepScreenOn) {
        val window = activity?.window
        if (state.active && settings.keepScreenOn) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(dimmed && running) {
        val window = activity?.window
        if (window != null) {
            val attrs = window.attributes
            attrs.screenBrightness = if (dimmed && running) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = attrs
        }
        onDispose {
            val w = activity?.window
            if (w != null) {
                val a = w.attributes
                a.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = a
            }
        }
    }

    var confirmStop by remember { mutableStateOf(false) }
    val showCamera = state.cameraOn && hasCamera

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        lastTouch = System.currentTimeMillis()
                    }
                }
            }
    ) {
        // ---- Stage: camera or a plain timer ----
        if (showCamera) {
            CameraPreview(vm, state.frontCamera, state.captureRotation)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(320.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
            )
        }

        // ---- Top ----
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .alpha(controlsAlpha)
        ) {
            if (state.phase == Phase.IDLE) {
                IdleTopBar(state, settings.tags, vm, hasCamera, iconRotation) {
                    cameraPermission.launch(Manifest.permission.CAMERA)
                }
            } else if (state.capturing || state.phase == Phase.PAUSED) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.capturing) RecDot()
                    Spacer(Modifier.weight(1f))
                    if (state.cameraOn) {
                        Text(
                            if (state.landscape) "LANDSCAPE" else "PORTRAIT",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                }
            }
            if (state.cameraOn && !hasCamera && state.phase == Phase.IDLE) {
                Spacer(Modifier.height(24.dp))
                Text(
                    "Lapse needs the camera to film your timelapse. Frames stay on your phone.",
                    color = Muted,
                )
                Row {
                    TextButton(onClick = { cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                    TextButton(onClick = { vm.setCameraOn(false) }) { Text("Timer only", color = Muted) }
                }
            }
        }

        // ---- Bottom: clock, mode, controls ----
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.mode == SessionMode.POMODORO && state.active) {
                Text(
                    state.pomoPhase.label.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.pomoPhase == PomoPhase.FOCUS) Accent else Muted,
                )
            }
            Text(
                primaryClock(state),
                style = ClockStyle,
                fontSize = if (showCamera) 76.sp else 96.sp,
                color = Color.White,
            )
            secondaryLine(state)?.let {
                Text(it, color = Color.White.copy(alpha = 0.6f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            }
            if (state.mode == SessionMode.GOAL && state.active) {
                Spacer(Modifier.height(10.dp))
                val goal = state.goalMin * 60_000f
                LinearProgressIndicator(
                    progress = { (state.focusMs / goal).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .width(160.dp)
                        .height(2.dp),
                    color = Accent,
                    trackColor = Color.White.copy(alpha = 0.15f),
                )
            }

            Spacer(Modifier.height(20.dp))
            Column(Modifier.alpha(controlsAlpha), horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.phase == Phase.IDLE) {
                    ModeSwitcher(state, vm, settings.pomoFocusMin, settings.pomoBreakMin, settings.pomoRounds)
                    Spacer(Modifier.height(22.dp))
                }
                Controls(
                    state = state,
                    iconRotation = iconRotation,
                    onStart = { vm.start() },
                    onPause = { vm.pause() },
                    onResume = { vm.resume() },
                    onStop = { confirmStop = true },
                    onSkip = { vm.skipPomodoroPhase() },
                )
            }

            state.lastSavedId?.let { id ->
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.1f))
                        .padding(start = 18.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Session saved", color = Color.White)
                    TextButton(onClick = { vm.consumeSaved(); onOpenSession(id) }) { Text("View") }
                    TextButton(onClick = { vm.consumeSaved() }) { Text("✕", color = Muted) }
                }
            }
            state.message?.let { msg ->
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = Muted, modifier = Modifier.weight(1f, fill = false))
                    TextButton(onClick = { vm.clearMessage() }) { Text("OK") }
                }
            }
        }

        // ---- Overlays ----
        if (state.phase == Phase.PAUSED) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Paused", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                if (state.pausedByLeaving) {
                    Text(
                        "You left the app, so recording stopped.",
                        color = Color.White.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (state.phase == Phase.SAVING) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.85f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(48.dp)) {
                    Text("Making your timelapse", color = Color.White)
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { state.savingProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = Accent,
                        trackColor = Color.White.copy(alpha = 0.15f),
                    )
                }
            }
        }
        // While controls are hidden, the first tap only brings them back.
        if (running && !controlsVisible && !dimmed) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { } }
            )
        }
        AnimatedVisibility(visible = dimmed && running, enter = fadeIn(tween(800)), exit = fadeOut(tween(200))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.9f))
                    .pointerInput(Unit) { detectTapGestures { } },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    formatClock(state.focusMs),
                    style = ClockStyle,
                    fontSize = 56.sp,
                    color = Color.White.copy(alpha = 0.45f),
                    modifier = Modifier.rotate(iconRotation),
                )
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("End session?") },
            text = {
                Text(
                    if (state.focusMs < 10_000) "This session is under 10 seconds. Save it anyway?"
                    else "Save ${formatClock(state.focusMs)} of focus" + if (state.cameraOn && state.frames > 1) " and make the timelapse?" else "?"
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmStop = false; vm.finish(save = true) }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmStop = false; vm.finish(save = false) }) {
                        Text("Discard", color = RecordRed)
                    }
                    TextButton(onClick = { confirmStop = false }) { Text("Keep going", color = Muted) }
                }
            },
        )
    }
}

@Composable
private fun IdleTopBar(
    state: RecordState,
    tags: List<String>,
    vm: RecordViewModel,
    hasCamera: Boolean,
    iconRotation: Float,
    onRequestCamera: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Text(
                "#" + (state.tag ?: "tag"),
                color = if (state.tag != null) Color.White else Color.White.copy(alpha = 0.55f),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .border(0.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .clickable { menu = true }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("No tag") }, onClick = { vm.setTag(null); menu = false })
                tags.forEach { t ->
                    DropdownMenuItem(text = { Text(t) }, onClick = { vm.setTag(t); menu = false })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (state.cameraOn && hasCamera) {
            Text(
                if (state.landscape) "LANDSCAPE" else "PORTRAIT",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(end = 4.dp),
            )
            IconButton(onClick = { vm.flipCamera() }) {
                Icon(
                    Icons.Filled.Cameraswitch,
                    contentDescription = "Switch camera",
                    tint = Color.White,
                    modifier = Modifier.rotate(iconRotation),
                )
            }
        }
        IconButton(onClick = {
            if (!state.cameraOn && !hasCamera) {
                vm.setCameraOn(true)
                onRequestCamera()
            } else {
                vm.setCameraOn(!state.cameraOn)
            }
        }) {
            Icon(
                if (state.cameraOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                contentDescription = if (state.cameraOn) "Camera on" else "Camera off",
                tint = if (state.cameraOn) Color.White else Muted,
                modifier = Modifier.rotate(iconRotation),
            )
        }
    }
    if (state.cameraOn && hasCamera) {
        Text(
            "Hold your phone sideways before you start for a landscape video.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
        )
    }
}

@Composable
private fun CameraPreview(vm: RecordViewModel, front: Boolean, captureRotation: Int) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    var analysisUseCase by remember { mutableStateOf<ImageAnalysis?>(null) }

    // Frames are captured upright for however the phone is held (locked once a session starts).
    LaunchedEffect(captureRotation, analysisUseCase) {
        analysisUseCase?.targetRotation = captureRotation
    }

    DisposableEffect(front, lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        providerFuture.addListener({
            val p = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
            provider = p
            val selector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val preview = Preview.Builder().setResolutionSelector(selector).build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(selector)
                .setTargetRotation(vm.state.value.captureRotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                try {
                    if (vm.shouldCapture()) {
                        val raw = proxy.toBitmap()
                        val frame = uprightScaled(raw, proxy.imageInfo.rotationDegrees, 960)
                        vm.onFrame(frame)
                        if (frame !== raw) raw.recycle()
                        frame.recycle()
                    }
                } catch (e: Exception) {
                    // Skip a bad frame.
                } finally {
                    proxy.close()
                }
            }
            val hasFront = runCatching { p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
            val cameraSelector = if (front && hasFront) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, cameraSelector, preview, analysis)
                analysisUseCase = analysis
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            analysisUseCase = null
            provider?.unbindAll()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

/** Rotates a camera frame upright and scales it so its longer side is at most [maxLongSide]. */
private fun uprightScaled(src: Bitmap, rotation: Int, maxLongSide: Int): Bitmap {
    val m = Matrix()
    if (rotation != 0) m.postRotate(rotation.toFloat())
    val longSide = maxOf(src.width, src.height)
    val scale = if (longSide > maxLongSide) maxLongSide.toFloat() / longSide else 1f
    if (scale != 1f) m.postScale(scale, scale)
    return if (rotation == 0 && scale == 1f) src
    else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
}

@Composable
private fun RecDot() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(RecordRed)
        )
        Spacer(Modifier.width(6.dp))
        Text("REC", style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

private fun primaryClock(state: RecordState): String = when {
    !state.active -> when (state.mode) {
        SessionMode.STOPWATCH -> formatClock(0)
        SessionMode.GOAL -> formatClock(state.goalMin * 60_000L)
        SessionMode.POMODORO -> formatClock(AppSettings.current.pomoFocusMin * 60_000L)
    }
    state.mode == SessionMode.STOPWATCH -> formatClock(state.focusMs)
    state.mode == SessionMode.GOAL ->
        if (state.phaseRemainingMs >= 0) formatClock(state.phaseRemainingMs) else "+" + formatClock(-state.phaseRemainingMs)
    else -> formatClock(state.phaseRemainingMs)
}

private fun secondaryLine(state: RecordState): String? = when {
    !state.active -> null
    state.mode == SessionMode.GOAL ->
        if (state.goalReached) "Goal reached · ${formatClock(state.focusMs)} focused" else "${formatClock(state.focusMs)} focused"
    state.mode == SessionMode.POMODORO ->
        "Round ${state.pomoRound} of ${state.pomoRoundsTotal} · ${formatClock(state.focusMs)} focused"
    else -> null
}

@Composable
private fun ModeSwitcher(state: RecordState, vm: RecordViewModel, focusMin: Int, breakMin: Int, rounds: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        SessionMode.entries.forEach { m ->
            val selected = state.mode == m
            Text(
                m.label.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.45f),
                modifier = Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { vm.setMode(m) }
                    .padding(vertical = 6.dp),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    when (state.mode) {
        SessionMode.STOPWATCH -> Text("Counts up until you stop", color = Color.White.copy(alpha = 0.45f), style = MaterialTheme.typography.bodySmall)
        SessionMode.GOAL -> Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.setGoalMin(state.goalMin - 5) }) { Text("−", fontSize = 22.sp, color = Color.White) }
            Text("${state.goalMin} min", color = Color.White, modifier = Modifier.width(80.dp), textAlign = TextAlign.Center)
            TextButton(onClick = { vm.setGoalMin(state.goalMin + 5) }) { Text("+", fontSize = 22.sp, color = Color.White) }
        }
        SessionMode.POMODORO -> Text(
            "$rounds × $focusMin min · $breakMin min breaks",
            color = Color.White.copy(alpha = 0.45f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Controls(
    state: RecordState,
    iconRotation: Float,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onSkip: () -> Unit,
) {
    val side = 52.dp
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state.phase) {
            Phase.IDLE -> {
                Box(
                    Modifier
                        .size(80.dp)
                        .border(3.dp, Color.White, CircleShape)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(if (state.cameraOn) RecordRed else Color.White)
                        .clickable(onClick = onStart),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!state.cameraOn) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Start timer", tint = Color.Black, modifier = Modifier.rotate(iconRotation))
                    }
                }
            }
            Phase.RUNNING, Phase.PAUSED -> {
                RoundIcon(Icons.Filled.Stop, "Stop", side, iconRotation, onStop)
                Spacer(Modifier.width(28.dp))
                Box(
                    Modifier
                        .size(80.dp)
                        .border(3.dp, Color.White, CircleShape)
                        .clip(CircleShape)
                        .clickable(onClick = if (state.phase == Phase.RUNNING) onPause else onResume),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (state.phase == Phase.RUNNING) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (state.phase == Phase.RUNNING) "Pause" else "Resume",
                        tint = Color.White,
                        modifier = Modifier
                            .size(34.dp)
                            .rotate(iconRotation),
                    )
                }
                Spacer(Modifier.width(28.dp))
                if (state.mode == SessionMode.POMODORO) {
                    RoundIcon(Icons.Filled.SkipNext, "Skip phase", side, iconRotation, onSkip)
                } else {
                    Spacer(Modifier.size(side))
                }
            }
            Phase.SAVING -> Spacer(Modifier.size(80.dp))
        }
    }
}

@Composable
private fun RoundIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    size: androidx.compose.ui.unit.Dp,
    rotation: Float,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.rotate(rotation))
    }
}
