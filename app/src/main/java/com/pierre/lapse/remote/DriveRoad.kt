package com.pierre.lapse.remote

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import com.pierre.lapse.drive.AppUnknownException
import com.pierre.lapse.drive.DrivePlace
import com.pierre.lapse.drive.GoogleAccess
import com.pierre.lapse.drive.JavaWeb
import com.pierre.lapse.drive.PlaceFullException
import com.pierre.lapse.drive.SignInNeededException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Runs the road through his Google Drive, only while its switch is on and Lapse is on screen. The
 * work itself is [DriveHost]. With the switch off, nothing here signs in or uses the internet.
 */
@SuppressLint("StaticFieldLeak") // Only the application's own context.
object DriveRoad {
    private const val TAG = "LapseDrive"
    private lateinit var app: Context
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** One thing at a time, in order. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val work = Dispatchers.IO.limitedParallelism(1)
    private lateinit var google: GoogleAccess
    private var host: DriveHost? = null
    private var loop: Job? = null
    private var visible = false

    /** One plain line for Settings. */
    private val _line = MutableStateFlow("")
    val line: StateFlow<String> = _line.asStateFlow()

    /** He has to sign in again, which Google asks for about once a week while the project is in testing. */
    private val _signIn = MutableStateFlow(false)
    val signIn: StateFlow<Boolean> = _signIn.asStateFlow()

    /** What is on its way, in a sentence. */
    private val _sending = MutableStateFlow<String?>(null)
    val sending: StateFlow<String?> = _sending.asStateFlow()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        google = GoogleAccess(app)
    }

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
        run()
    }

    /** Asks Google. [ask] shows its question to him, if there is one. */
    fun turnOn(ask: (IntentSender) -> Unit) {
        _line.value = "Asking Google."
        main.launch {
            try {
                val question = withContext(work) { google.question() }
                if (question != null) ask(question) else signedIn()
            } catch (e: Exception) {
                refused(e)
            }
        }
    }

    /** He has answered the question. */
    fun answered(data: Intent?) = try {
        if (google.answered(data)) signedIn() else _line.value = "Google gave no permission, so this is still off."
    } catch (e: Exception) {
        refused(e)
    }

    private fun refused(e: Exception) {
        Log.w(TAG, "Could not sign in", e)
        _line.value = if (e is AppUnknownException) "Google does not know Lapse yet. It has to be added to the Google project of Unbound first."
        else "Signing in did not work. ${e.message.orEmpty()}"
    }

    private fun signedIn() {
        _signIn.value = false
        _line.value = "Signed in."
        if (!RemoteSettings.drive.value) {
            RemoteSettings.setDrive(app, true)
            RemoteLink.restart()
        }
        host = null
        loop?.cancel()
        loop = null
        run()
    }

    /** Also takes what this phone left in his Drive out of it, if there is a connection. */
    fun turnOff() {
        RemoteSettings.setDrive(app, false)
        RemoteLink.restart()
        loop?.cancel()
        loop = null
        _line.value = ""
        _signIn.value = false
        val last = host
        host = null
        main.launch {
            withContext(work) {
                runCatching { (last ?: made()).leave() }
                google.forget()
            }
        }
    }

    private fun made(): DriveHost {
        val place = DrivePlace(JavaWeb(), google::key)
        return DriveHost(
            RemoteSettings.phoneId(app), place, { place.refresh() }, RemoteLink.Recorder, RemoteLink::finishedSessions, RemoteTablets.of(app),
            RemoteLink::ask, DriveVideos(app), sending = { t -> _sending.value = t?.let { "Sending the video of $it to your Drive." } },
            taking = { t -> _sending.value = t?.let { "Getting the video of $it with your notes." } },
        )
    }

    private fun run() {
        if (!visible || !::app.isInitialized || !RemoteSettings.drive.value) {
            // What is on its way up still gets there: only the waiting for the next turn is cut short.
            loop?.cancel()
            loop = null
            return
        }
        if (loop?.isActive == true) return
        loop = main.launch {
            while (true) {
                val wait = try {
                    withContext(work) { (host ?: made().also { host = it }).turn() }
                    _signIn.value = false
                    _line.value = if (RemoteTablets.of(app).all().isEmpty()) "Waiting for Unbound. On the tablet: Settings, Lapse on the phone." else "Ready. A video goes to your Drive only when you ask for it on the tablet."
                    if (RemoteLink.Recorder.status().state == LinkState.RECORDING) WHILE_RECORDING_MS else LOOK_MS
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Drive did not work", e)
                    _signIn.value = e is SignInNeededException || e is AppUnknownException
                    _line.value = when (e) {
                        is SignInNeededException, is AppUnknownException -> "Sign in to Google again."
                        is PlaceFullException -> "Your Google Drive is full, so the video could not be sent."
                        is IOException -> "No connection to Google. Trying again."
                        else -> e.message ?: "Google Drive did not answer."
                    }
                    AFTER_TROUBLE_MS
                }
                delay(wait)
            }
        }
    }

    private const val LOOK_MS = 6_000L
    private const val WHILE_RECORDING_MS = 30_000L
    private const val AFTER_TROUBLE_MS = 20_000L
}
