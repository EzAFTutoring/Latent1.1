package com.pierre.lapse

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.pierre.lapse.data.AppSettings
import com.pierre.lapse.data.SessionStore
import com.pierre.lapse.focus.Reminders
import com.pierre.lapse.ui.LapseApp
import com.pierre.lapse.ui.theme.LapseTheme
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        SessionStore.init(this)
        AppSettings.init(this)
        com.pierre.lapse.media.Fonts.init(this)
        super.onCreate(savedInstanceState)
        Reminders.sync(this)
        if (savedInstanceState == null) cleanUpStaleFiles()
        setContent {
            LapseTheme { LapseApp() }
        }
    }

    /** Frames from a session that was never finished (app killed) and old exports are removed. */
    private fun cleanUpStaleFiles() {
        Thread {
            runCatching {
                val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                File(cacheDir, "exports").listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
                File(cacheDir, "frames").listFiles()?.forEach { dir ->
                    if (dir.lastModified() < System.currentTimeMillis() - 6 * 60 * 60 * 1000L) dir.deleteRecursively()
                }
            }
        }.start()
    }
}
