package com.pierre.lapse.link

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.pierre.lapse.ui.SectionCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Kept apart from the other settings, so this feature can never change them. */
object LinkSettings {
    private const val FILE = "lapse_links"
    private const val KEY_OTHER_APPS = "other_apps_start"

    private val _choice = MutableStateFlow(OtherAppsChoice.ASK)
    val choice: StateFlow<OtherAppsChoice> = _choice.asStateFlow()
    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        val saved = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_OTHER_APPS, null)
        _choice.value = OtherAppsChoice.entries.firstOrNull { it.name == saved } ?: OtherAppsChoice.ASK
        loaded = true
    }

    fun set(context: Context, choice: OtherAppsChoice) {
        _choice.value = choice
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_OTHER_APPS, choice.name).apply()
    }
}

/** The Settings section. */
@Composable
fun OtherAppsSection() {
    val context = LocalContext.current
    LinkSettings.init(context)
    val choice by LinkSettings.choice.collectAsState()
    SectionCard("Start from Unbound") {
        Column {
            Text("When Unbound (or another app) asks Lapse to start or stop a session:")
            OtherAppsChoice.entries.forEach { option ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = choice == option, onClick = { LinkSettings.set(context, option) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = choice == option, onClick = { LinkSettings.set(context, option) })
                    Text(option.label)
                }
            }
            Text(
                when (choice) {
                    OtherAppsChoice.OFF -> "Links can still open a session to watch, but never start or stop one."
                    OtherAppsChoice.ASK -> "Lapse opens and asks before it starts or stops."
                    OtherAppsChoice.UNBOUND_RIGHT_AWAY -> "Lapse checks that the request really came from Unbound. Any other app still gets the question."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
