package com.pierre.lapse.ui.screens

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pierre.lapse.data.Mover
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.ui.SectionCard
import com.pierre.lapse.ui.theme.RecordRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Settings section that takes all sessions to another phone, in one file. */
@Composable
fun MoveSection() {
    val context = LocalContext.current
    val sessions by SessionStore.sessions.collectAsState()
    val state by Mover.state.collectAsState()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { if (it != null) Mover.save(context, it) }
    val bring = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) Mover.bring(context, it) }

    // A phone that falls asleep half way would only make it take longer.
    val window = (context as? Activity)?.window
    val working = state.working != null
    DisposableEffect(working) {
        if (working) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { if (working) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    SectionCard("Move to a new phone") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Your sessions are only on this phone. Save them all into one file, for example in your Google Drive, and bring that file in on the new phone. It is also a good backup. Bringing sessions in never replaces or deletes any.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !working && sessions.isNotEmpty(),
                    onClick = { save.launch("Lapse sessions ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.zip") },
                ) { Text("Save all to a file") }
                OutlinedButton(enabled = !working, onClick = { bring.launch(arrayOf("*/*")) }) { Text("Bring sessions in") }
            }
            state.working?.let {
                Text("$it. Keep Lapse open.")
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            }
            state.said?.let { Text(it, color = if (state.failed) RecordRed else MaterialTheme.colorScheme.onSurface) }
        }
    }
}
