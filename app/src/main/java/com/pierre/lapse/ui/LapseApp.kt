package com.pierre.lapse.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pierre.lapse.ui.screens.EditorScreen
import com.pierre.lapse.ui.screens.GalleryScreen
import com.pierre.lapse.ui.screens.RecordScreen
import com.pierre.lapse.ui.screens.SessionDetailScreen
import com.pierre.lapse.ui.screens.SettingsScreen
import com.pierre.lapse.ui.screens.StatsScreen

private data class Tab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("Record", Icons.Filled.Videocam),
    Tab("Sessions", Icons.Filled.Collections),
    Tab("Progress", Icons.Filled.BarChart),
    Tab("Settings", Icons.Filled.Settings),
)

@Composable
fun LapseApp() {
    val recordVm: RecordViewModel = viewModel()
    val recordState by recordVm.state.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openSession by rememberSaveable { mutableStateOf<String?>(null) }
    var editSession by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = editSession != null) { editSession = null }
    BackHandler(enabled = editSession == null && openSession != null) { openSession = null }

    // A session in progress keeps you on the Record tab, since leaving it stops the camera.
    val locked = recordState.active || recordState.phase == Phase.SAVING
    val showBar = editSession == null && openSession == null && !locked

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                    TABS.forEachIndexed { i, t ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Icon(t.icon, contentDescription = t.label) },
                            label = { Text(t.label) },
                            alwaysShowLabel = false,
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color.Transparent,
                                selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val showRecorder = {
                editSession = null
                openSession = null
                tab = 0
            }
            // Connect to Unbound. With it off (the default), this only shows the screens below.
            com.pierre.lapse.remote.RemoteLinkHost(
                recordVm,
                onRecordScreen = editSession == null && openSession == null && (locked || tab == 0),
                onShowRecorder = showRecorder,
            ) {
                com.pierre.lapse.link.LinkHandler(
                    recordVm,
                    onOpenSession = { openSession = it },
                    onShowRecorder = {
                        editSession = null
                        openSession = null
                        tab = 0
                    },
                )
                val edit = editSession
                val open = openSession
                when {
                    edit != null -> EditorScreen(edit, onBack = { editSession = null })
                    open != null -> SessionDetailScreen(
                        sessionId = open,
                        onBack = { openSession = null },
                        onEdit = { editSession = it },
                    )
                    locked -> RecordScreen(recordVm, onOpenSession = { openSession = it })
                    else -> when (tab) {
                        0 -> RecordScreen(recordVm, onOpenSession = { openSession = it })
                        1 -> GalleryScreen(onOpen = { openSession = it })
                        2 -> StatsScreen()
                        else -> SettingsScreen()
                    }
                }
            }
        }
    }
}
