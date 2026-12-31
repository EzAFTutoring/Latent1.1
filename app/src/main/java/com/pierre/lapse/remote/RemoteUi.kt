package com.pierre.lapse.remote

import android.Manifest
import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pierre.lapse.ui.Phase
import com.pierre.lapse.ui.RecordViewModel
import com.pierre.lapse.ui.SectionCard
import kotlinx.coroutines.delay

/**
 * Wraps Lapse's screens. With both switches for Unbound off it only shows [content] and does nothing else.
 * With it on: the link starts, the Record screen becomes the Ready screen while idle (preview on,
 * screen kept on and dimmed), and Pierre is asked before a new tablet may control Lapse.
 */
@Composable
fun RemoteLinkHost(
    recordVm: RecordViewModel,
    onRecordScreen: Boolean,
    onShowRecorder: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    RemoteLink.init(context)
    DriveRoad.init(context)
    val near by RemoteSettings.on.collectAsState()
    val drive by RemoteSettings.drive.collectAsState()
    val on = near || drive
    val state by recordVm.state.collectAsState()
    val connected by RemoteLink.connected.collectAsState()
    val approval by RemoteLink.approval.collectAsState()
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var dimmed by remember { mutableStateOf(false) }
    val ready = on && onRecordScreen && state.phase == Phase.IDLE
    val waiting = ready && connected.isNotEmpty()

    // Everything that runs is inside this check. [content] below is always drawn the same way, so
    // turning the setting on or off never resets a screen.
    if (on) {
        RemoteLinkEffects(recordVm, onShowRecorder, waiting, dimmed, lastTouch) { dimmed = it }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        lastTouch = System.currentTimeMillis()
                    }
                }
            }
    ) {
        content()
        if (ready) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    if (connected.isEmpty()) "Ready for Unbound, waiting for the tablet"
                    else "Ready for ${connected.joinToString()}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }

    if (!on) return
    approval?.let { request ->
        AlertDialog(
            onDismissRequest = { request.deny() },
            title = { Text("Let ${request.tabletName} control Lapse?") },
            text = {
                Text(
                    if (request.again) "This tablet was allowed before but lost its key. Allow it again only if you just reinstalled Unbound."
                    else "It will be able to start, pause and stop sessions, and get their videos to put your notes into them. You can remove it in Settings."
                )
            },
            confirmButton = { TextButton(onClick = { request.allow() }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { request.deny() }) { Text("Don't allow") } },
        )
    }
}

private fun onScreen(visible: Boolean) {
    RemoteLink.setVisible(visible)
    DriveRoad.setVisible(visible)
}

@Composable
private fun RemoteLinkEffects(
    recordVm: RecordViewModel,
    onShowRecorder: () -> Unit,
    waiting: Boolean,
    dimmed: Boolean,
    lastTouch: Long,
    setDimmed: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by recordVm.state.collectAsState()

    LaunchedEffect(Unit) { RemoteLink.turnOn() }
    DisposableEffect(recordVm) {
        RemoteLink.attach(recordVm, onShowRecorder)
        onDispose { RemoteLink.detach(recordVm) }
    }
    // "Visible" is what Android means by started: on screen, also side by side with another app.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) onScreen(true)
            if (event == Lifecycle.Event.ON_STOP) onScreen(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onScreen(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onScreen(false)
        }
    }
    LaunchedEffect(state.phase) { RemoteLink.stateChanged() }

    // The Ready screen: the phone stands on the desk and waits, so keep the screen on and dim it.
    val window = (context as? Activity)?.window
    DisposableEffect(waiting) {
        if (waiting) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // A session that just started keeps the screen on by its own setting, so leave the flag then.
        onDispose { if (waiting && !recordVm.state.value.active) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(waiting, lastTouch) {
        setDimmed(false)
        if (waiting) {
            delay(DIM_AFTER_MS)
            setDimmed(true)
        }
    }
    DisposableEffect(dimmed && waiting) {
        val attrs = window?.attributes
        if (attrs != null && dimmed && waiting) {
            attrs.screenBrightness = DIM_LEVEL
            window.attributes = attrs
        }
        onDispose {
            window?.attributes?.let { a ->
                if (a.screenBrightness == DIM_LEVEL) {
                    a.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = a
                }
            }
        }
    }
}

private const val DIM_LEVEL = 0.03f
private const val DIM_AFTER_MS = 20_000L

/** The Settings section: Connect to Unbound and the list of allowed tablets. */
@Composable
fun RemoteSection() {
    val context = LocalContext.current
    RemoteLink.init(context)
    val on by RemoteSettings.on.collectAsState()
    val tablets by RemoteTablets.of(context).list.collectAsState()
    val summary by RemoteLink.summary.collectAsState()
    DriveRoad.init(context)
    val drive by RemoteSettings.drive.collectAsState()
    val driveLine by DriveRoad.line.collectAsState()
    val signIn by DriveRoad.signIn.collectAsState()
    val sending by DriveRoad.sending.collectAsState()
    var denied by remember { mutableStateOf(false) }

    val askNearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) {
            RemoteSettings.set(context, true)
            RemoteLink.restart()
        }
    }
    val askGoogle = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { DriveRoad.answered(it.data) }
    fun signInToGoogle() = DriveRoad.turnOn { askGoogle.launch(IntentSenderRequest.Builder(it).build()) }

    SectionCard("Unbound on the tablet") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Connect to Unbound", Modifier.weight(1f))
                Switch(checked = on, onCheckedChange = { want ->
                    if (!want) {
                        RemoteSettings.set(context, false)
                        RemoteLink.restart()
                    } else if (RemoteLink.hasBluetoothPermission(context)) {
                        denied = false
                        RemoteSettings.set(context, true)
                        RemoteLink.restart()
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        askNearby.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                })
            }
            Text(
                when {
                    denied || (on && !RemoteLink.hasBluetoothPermission(context)) -> "Lapse needs Nearby devices to talk to the tablet over Bluetooth. You can allow it in Android's settings for Lapse."
                    !on -> "Off: Lapse opens no connection. Pair the phone and the tablet in Android's Bluetooth settings first."
                    else -> summary.ifBlank { "Starting." } + " Keep Lapse open on the Record screen to start sessions from the tablet."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Find each other through Google Drive", Modifier.weight(1f))
                Switch(checked = drive, onCheckedChange = { want -> if (want) signInToGoogle() else DriveRoad.turnOff() })
            }
            Text(
                sending ?: driveLine.ifBlank {
                    if (drive) "Starting." else "Off: Lapse never signs in or uses the internet. With it on, no Bluetooth pairing is needed, and videos also come through when the tablet is on another network. Use the same Google account as in Unbound."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            if (drive && signIn) TextButton(onClick = { signInToGoogle() }) { Text("Sign in to Google") }
            val alsoOwn by RemoteSettings.alsoOwn.collectAsState()
            if (on || drive) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Notes in sessions I start here too", Modifier.weight(1f))
                    Switch(checked = alsoOwn, onCheckedChange = { RemoteSettings.setAlsoOwn(context, it) })
                }
                Text(
                    "Unbound puts what you wrote during a session into its video, and it shows in Sessions by itself. If this is off, only sessions that you start from a note get it. The original video is always kept.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (tablets.isNotEmpty()) {
                Text("Allowed tablets", fontWeight = FontWeight.Medium)
                tablets.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(t.name, Modifier.weight(1f))
                        TextButton(onClick = { RemoteLink.removeTablet(t.address) }) { Text("Remove") }
                    }
                }
            }
        }
    }
}
