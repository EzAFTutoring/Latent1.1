package com.pierre.lapse.ui.screens

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.focus.FocusTools
import com.pierre.lapse.focus.Reminders
import com.pierre.lapse.ui.SectionCard
import java.util.Locale

@Composable
fun SettingsScreen() {
    val s by AppSettings.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check Do Not Disturb access when coming back from system settings.
    var dndAccess by remember { mutableStateOf(FocusTools.hasDndAccess(context)) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) dndAccess = FocusTools.hasDndAccess(context)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        AppSettings.update { it.copy(reminderEnabled = granted) }
        Reminders.sync(context)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(top = 12.dp),
        )

        SectionCard("Pomodoro") {
            Column {
                IntSlider("Focus", s.pomoFocusMin, 5..90, "min") { v -> AppSettings.update { it.copy(pomoFocusMin = v) } }
                IntSlider("Short break", s.pomoBreakMin, 1..30, "min") { v -> AppSettings.update { it.copy(pomoBreakMin = v) } }
                IntSlider("Long break", s.pomoLongBreakMin, 5..45, "min") { v -> AppSettings.update { it.copy(pomoLongBreakMin = v) } }
                IntSlider("Rounds", s.pomoRounds, 1..12, "") { v -> AppSettings.update { it.copy(pomoRounds = v) } }
                IntSlider("Long break every", s.pomoLongBreakEvery, 2..6, "rounds") { v -> AppSettings.update { it.copy(pomoLongBreakEvery = v) } }
            }
        }

        SectionCard("Goals") {
            Column {
                IntSlider("Default session goal", s.goalMin, 5..240, "min") { v -> AppSettings.update { it.copy(goalMin = v) } }
                IntSlider("Daily focus goal", s.dailyGoalMin, 15..600, "min") { v -> AppSettings.update { it.copy(dailyGoalMin = v) } }
            }
        }

        SectionCard("Recording") {
            Column {
                Toggle("Start with the front camera", s.frontCamera) { v -> AppSettings.update { it.copy(frontCamera = v) } }
                Toggle("Show timer on shared videos", s.timerOverlay) { v -> AppSettings.update { it.copy(timerOverlay = v) } }
                Toggle("Timer counts up as the video plays (off: show the total)", s.liveTimer) { v -> AppSettings.update { it.copy(liveTimer = v) } }
            }
        }

        SectionCard("Focus mode") {
            Column {
                Toggle("Keep the screen on during a session", s.keepScreenOn) { v -> AppSettings.update { it.copy(keepScreenOn = v) } }
                Toggle("Dim the screen after 8 seconds", s.dimScreen) { v -> AppSettings.update { it.copy(dimScreen = v) } }
                Toggle("Do Not Disturb during sessions", s.dndDuringSession && dndAccess) { v ->
                    if (v && !dndAccess) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    }
                    AppSettings.update { it.copy(dndDuringSession = v) }
                }
                if (s.dndDuringSession && !dndAccess) {
                    Text(
                        "Allow Lapse in the Do Not Disturb access list, then come back.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SectionCard("Auto-save") {
            Column {
                IntSlider("Save the session after I'm away for", s.autoSaveAfterMin, 0..60, "min") { v ->
                    AppSettings.update { it.copy(autoSaveAfterMin = v) }
                }
                Text(
                    if (s.autoSaveAfterMin == 0) "Leaving the app ends and saves the session right away."
                    else "Leaving the app pauses the session. If you're not back within ${s.autoSaveAfterMin} min, it ends and saves itself.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }

        com.pierre.lapse.link.OtherAppsSection()

        com.pierre.lapse.remote.RemoteSection()

        SectionCard("Daily nudge") {
            Column {
                Toggle("Remind me if I haven't logged a session", s.reminderEnabled) { v ->
                    if (v && Build.VERSION.SDK_INT >= 33 && !Reminders.canNotify(context)) {
                        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        AppSettings.update { it.copy(reminderEnabled = v) }
                        Reminders.sync(context)
                    }
                }
                if (s.reminderEnabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "At " + String.format(Locale.getDefault(), "%02d:%02d", s.reminderHour, s.reminderMinute),
                            Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            TimePickerDialog(context, { _, h, m ->
                                AppSettings.update { it.copy(reminderHour = h, reminderMinute = m) }
                                Reminders.sync(context)
                            }, s.reminderHour, s.reminderMinute, false).show()
                        }) { Text("Change") }
                    }
                }
            }
        }

        SectionCard("Tags") {
            Column {
                s.tags.forEach { tag ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tag, Modifier.weight(1f))
                        IconButton(onClick = {
                            AppSettings.update { st -> st.copy(tags = st.tags.filterNot { it == tag }) }
                        }) { Icon(Icons.Filled.Close, contentDescription = "Remove $tag") }
                    }
                }
                var newTag by remember { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newTag,
                        onValueChange = { newTag = it.take(24) },
                        label = { Text("New tag") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = newTag.isNotBlank() && newTag.trim() !in s.tags,
                        onClick = {
                            val t = newTag.trim()
                            AppSettings.update { it.copy(tags = it.tags + t) }
                            newTag = ""
                        },
                    ) { Text("Add") }
                }
                Text(
                    "Removing a tag here keeps it on sessions that already use it.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }

        MoveSection()

        SectionCard("Privacy") {
            Column {
                Text(
                    "Videos, frames and stats stay on this phone. A session only leaves it when you share or save it, " +
                        "or for your own tablet, if you connect Unbound above.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                var confirm by remember { mutableIntStateOf(0) }
                Button(onClick = {
                    if (confirm == 0) confirm = 1
                    else {
                        SessionStore.sessions.value.map { it.id }.forEach { SessionStore.delete(it) }
                        confirm = 0
                    }
                }) { Text(if (confirm == 0) "Delete all sessions" else "Tap again to delete everything") }
            }
        }

        Text(
            "Lapse ${com.pierre.lapse.data.Mover.versionOf(context)}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        )
    }
}

@Composable
private fun IntSlider(label: String, value: Int, range: IntRange, unit: String, onChange: (Int) -> Unit) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Row {
            Text(label, Modifier.weight(1f))
            Text("$value ${unit}".trim(), fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt().coerceIn(range.first, range.last)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
