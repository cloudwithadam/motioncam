package dev.motioncam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import dev.motioncam.CamService

enum class Tab(val label: String, val icon: ImageVector) {
    Status("Status", Icons.Filled.Home),
    Events("Events", Icons.Filled.Notifications),
    @Suppress("DEPRECATION") Clips("Clips", Icons.Filled.List),
    Settings("Settings", Icons.Filled.Settings),
}

private data class Playing(val items: List<PlayItem>, val index: Int)

@Composable
fun App(onArm: () -> Unit, onStop: () -> Unit) {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(Tab.Status) }
    var playing by remember { mutableStateOf<Playing?>(null) }
    var clipsVersion by remember { mutableIntStateOf(0) }

    BackHandler(enabled = playing != null || tab != Tab.Status) {
        if (playing != null) playing = null else tab = Tab.Status
    }

    Column(Modifier.fillMaxSize().background(C.Bg).safeDrawingPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val p = playing
            if (p != null) {
                PlayerScreen(p.items, p.index, onBack = { playing = null }, onDeleted = { playing = null; clipsVersion++ })
            } else when (tab) {
                Tab.Status -> {
                    val latest = remember(clipsVersion, tab) { CamService.clips(ctx).firstOrNull() }
                    StatusScreen(
                        onArm = onArm, onStop = onStop, onOpenSettings = { tab = Tab.Settings },
                        onOpenLatest = latest?.let { f -> { playing = Playing(playItemsFor(listOf(f)), 0) } },
                    )
                }
                Tab.Events -> EventsScreen(onPlay = { playing = Playing(listOf(it), 0) })
                Tab.Clips -> ClipsScreen(clipsVersion) { items, i -> playing = Playing(items, i) }
                Tab.Settings -> SettingsScreen()
            }
        }
        if (playing == null) {
            HorizontalDivider(color = C.Line)
            NavigationBar(containerColor = C.Bg) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = { tab = t; if (t == Tab.Clips) clipsVersion++ },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = C.Text, selectedTextColor = C.Text, indicatorColor = C.Line,
                            unselectedIconColor = C.Muted, unselectedTextColor = C.Muted,
                        ),
                    )
                }
            }
        }
    }
}
