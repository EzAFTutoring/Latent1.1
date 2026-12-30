package com.pierre.lapse.link

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pierre.lapse.data.UnboundLinks

/** On a session's page: open the note it was for, and copy a link to this session for Unbound. */
@Composable
fun SessionNoteLink(sessionId: String) {
    val context = LocalContext.current
    UnboundLinks.init(context)
    val links by UnboundLinks.links.collectAsState()
    val note = links[sessionId]
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            if (note != null) {
                OutlinedButton(onClick = { openNote(context, note) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.EditNote, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(note.title ?: "Open note", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(onClick = { copySessionLink(context, sessionId) }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Copy link")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun openNote(context: android.content.Context, note: NoteRef) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(StudyLinks.note(note.copy(title = null))))
        .setPackage(StudyLinks.UNBOUND_PACKAGE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "This Unbound version can't open links yet", Toast.LENGTH_SHORT).show()
    }
}

private fun copySessionLink(context: android.content.Context, sessionId: String) {
    if (!StudyLinks.isId(sessionId)) return
    val link = StudyLinks.session(sessionId)
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Lapse session", link))
    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
}
