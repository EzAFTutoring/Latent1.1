package com.pierre.lapse.link

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.pierre.lapse.data.UnboundLinks
import com.pierre.lapse.ui.Phase
import com.pierre.lapse.ui.RecordViewModel

/**
 * Acts on links that [LinkActivity] passed in: opens a session, or starts or stops one when the
 * choice in Settings allows it, asking first unless Unbound itself sent it and you chose "right away".
 */
@Composable
fun LinkHandler(recordVm: RecordViewModel, onOpenSession: (String) -> Unit, onShowRecorder: () -> Unit) {
    val context = LocalContext.current
    LinkSettings.init(context)
    UnboundLinks.init(context)
    val arrived by LinkInbox.arrived.collectAsState()
    var asking by remember { mutableStateOf<LinkDecision.Ask?>(null) }

    fun phase() = recordVm.state.value.let {
        when {
            it.phase == Phase.SAVING -> RecorderPhase.SAVING
            it.active -> RecorderPhase.ACTIVE
            else -> RecorderPhase.IDLE
        }
    }

    fun carryOut(decision: LinkDecision) {
        when (decision) {
            is LinkDecision.Start -> {
                // The camera only runs on the Record screen, so go there first.
                onShowRecorder()
                recordVm.start()
                val id = recordVm.currentSessionId
                if (id != null && decision.note != null) UnboundLinks.set(id, decision.note)
                Toast.makeText(context, decision.note?.title?.let { "Session started for $it" } ?: "Session started", Toast.LENGTH_SHORT).show()
            }
            LinkDecision.Stop -> {
                onShowRecorder()
                recordVm.finish(save = true)
            }
            is LinkDecision.OpenSession -> onOpenSession(decision.sessionId)
            is LinkDecision.Ask -> asking = decision
            is LinkDecision.Ignore -> Toast.makeText(context, decision.message, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(arrived) {
        val link = LinkInbox.take() ?: return@LaunchedEffect
        asking = null
        carryOut(FocusRequests.decide(link.link, LinkSettings.choice.value, link.fromUnbound, phase()))
    }

    asking?.let { ask ->
        val title = ask.note?.title
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(if (ask.start) "Start a focus session?" else "Stop and save this session?") },
            text = {
                Text(
                    if (ask.start) (title?.let { "For \"$it\" in Unbound. The camera starts recording." } ?: "The camera starts recording.")
                    else "Another app asked Lapse to end the session.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    carryOut(FocusRequests.confirmed(ask, phase()))
                }) { Text(if (ask.start) "Start" else "Stop and save") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Not now") } },
        )
    }
}
