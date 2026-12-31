package com.pierre.lapse.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.pierre.lapse.remote.RemoteNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** What the settings show about moving to another phone. */
data class MoveState(val working: String? = null, val progress: Float = 0f, val said: String? = null, val failed: Boolean = false)

/**
 * Saves all sessions into a file that he picks a place for, and brings them in from one. It goes on when he looks at
 * another screen of Lapse meanwhile. The file itself is [Moving].
 */
object Mover {
    private const val TAG = "LapseMove"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(MoveState())
    val state: StateFlow<MoveState> = _state.asStateFlow()

    private fun run(label: String, work: () -> String) {
        if (_state.value.working != null) return
        _state.value = MoveState(working = label)
        scope.launch {
            _state.value = try {
                MoveState(said = work())
            } catch (e: MoveException) {
                MoveState(said = e.message, failed = true)
            } catch (e: Exception) {
                Log.w(TAG, "Moving did not work", e)
                MoveState(said = "That did not work. ${e.message.orEmpty()}".trim(), failed = true)
            }
        }
    }

    private fun step(label: String): (Float) -> Unit = { part -> _state.value = MoveState(working = label, progress = part) }

    fun save(context: Context, to: Uri) {
        val app = context.applicationContext
        run("Saving your sessions") {
            RemoteNotes.init(app)
            UnboundLinks.init(app)
            val all = Moving.Everything(SessionStore.sessions.value, RemoteNotes.toMove(), UnboundLinks.toMove(), AppSettings.current.tags, versionOf(app))
            val saved = (app.contentResolver.openOutputStream(to) ?: throw MoveException("That place cannot be written to. Pick another one."))
                .use { Moving.write(all, SessionStore.sessionsDir(), it, step("Saving your sessions")) }
            val what = count(saved.sessions, saved.videos)
            // Read again from where it was saved, so he knows that it is whole before he lets go of the old phone.
            val checked = try {
                app.contentResolver.openInputStream(to)?.use { Moving.check(it, step("Checking the file")) }
            } catch (e: MoveException) {
                throw MoveException("The file did not get there in one piece. Save it again, or pick another place.")
            } catch (e: Exception) {
                Log.w(TAG, "The file could not be read back", e)
                null
            }
            if (checked == null) "Saved $what, but the file could not be read back to check it. Bring it in on the new phone before you reset this one."
            else if (checked.sessions != saved.sessions || checked.videos != saved.videos) throw MoveException("The file did not get there in one piece. Save it again, or pick another place.")
            else "Saved and checked: $what, ${size(saved.bytes)}. On the new phone, install Lapse and use Bring sessions in with this file. Look at them there before you reset this phone."
        }
    }

    fun bring(context: Context, from: Uri) {
        val app = context.applicationContext
        run("Bringing your sessions in") {
            RemoteNotes.init(app)
            UnboundLinks.init(app)
            val folder = SessionStore.sessionsDir()
            val incoming = File(app.filesDir, "incoming")
            incoming.deleteRecursively()
            incoming.mkdirs()
            try {
                val unpacked = (app.contentResolver.openInputStream(from) ?: throw MoveException("That file cannot be opened."))
                    .use { Moving.read(it, incoming, step("Bringing your sessions in")) }
                val here = SessionStore.sessions.value.mapTo(HashSet()) { it.id }
                val missing = unpacked.everything.sessions.filter { it.id !in here }.distinctBy { it.id }
                // The videos first and the list last, so that a session never shows without its video.
                for (session in missing) for (file in incoming.listFiles { f -> f.name.startsWith("${session.id}.") || f.name.startsWith("${session.id}-notes") }.orEmpty()) {
                    val target = File(folder, file.name)
                    if (!file.renameTo(target)) file.copyTo(target, overwrite = true)
                }
                RemoteNotes.addMissing(unpacked.everything.notes)
                UnboundLinks.addMissing(unpacked.everything.links)
                AppSettings.update { it.copy(tags = (it.tags + unpacked.everything.tags).distinct()) }
                val settled = missing.map { Moving.settled(it, folder) }
                SessionStore.addMissing(settled)
                val old = unpacked.everything.sessions.size - missing.size
                when {
                    missing.isEmpty() -> "All ${unpacked.everything.sessions.size} sessions were here already."
                    else -> "Brought in ${count(settled.size, settled.count { it.hasVideo })}." + if (old > 0) " $old were here already." else ""
                }
            } finally {
                incoming.deleteRecursively()
            }
        }
    }

    private fun count(sessions: Int, videos: Int) = "$sessions ${if (sessions == 1) "session" else "sessions"} with $videos ${if (videos == 1) "video" else "videos"}"

    private fun size(bytes: Long) = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "${(bytes + 999_999) / 1_000_000} MB"

    fun versionOf(context: Context): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}
