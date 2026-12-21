package dev.motioncam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.motioncam.CamService
import dev.motioncam.Ntfy
import dev.motioncam.NtfyMsg
import dev.motioncam.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class Kind { Clip, Motion, System, Warn }

private fun kindOf(m: NtfyMsg): Kind = when {
    m.attUrl != null -> Kind.Clip
    m.title.startsWith("Motion", ignoreCase = true) -> Kind.Motion
    m.tags.any { it == "warning" || it == "rotating_light" } -> Kind.Warn
    else -> Kind.System
}

@Composable
fun EventsScreen(onPlay: (PlayItem) -> Unit) {
    val ctx = LocalContext.current
    var msgs by remember { mutableStateOf<List<NtfyMsg>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var syncedAt by remember { mutableLongStateOf(0L) }
    var reload by remember { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf("All") }
    val topic = remember { Prefs(ctx).topic }

    LaunchedEffect(reload) {
        loading = true
        try {
            msgs = withContext(Dispatchers.IO) { Ntfy.fetchHistory(ctx) }
            error = null
            syncedAt = System.currentTimeMillis()
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
        loading = false
    }

    val shown = msgs.filter {
        when (filter) {
            "Motion" -> kindOf(it) == Kind.Motion
            "Clips" -> kindOf(it) == Kind.Clip
            "System" -> kindOf(it) == Kind.System || kindOf(it) == Kind.Warn
            else -> true
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ScreenTitle("Events") {
                    IconButton(
                        onClick = { reload++ }, enabled = !loading,
                        colors = IconButtonDefaults.iconButtonColors(containerColor = C.Surface, contentColor = C.Text),
                    ) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh from ntfy") }
                }
                val short = if (topic.length > 22) topic.take(14) + "…" + topic.takeLast(4) else topic
                Text(
                    "From ntfy · topic $short\n" + when {
                        loading -> "Loading…"
                        error != null -> "Couldn't reach ntfy: $error"
                        else -> "Synced ${hhmm(syncedAt)} · ntfy.sh keeps the last 12 h"
                    },
                    fontSize = 12.sp, color = if (error != null) C.Amber else C.Muted, lineHeight = 18.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "Motion", "Clips", "System").forEach { Chip(it, filter == it) { filter = it } }
                }
            }
        }
        if (!loading && error == null && shown.isEmpty()) {
            item { Text("Nothing in the last 12 hours.", color = C.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 24.dp)) }
        }
        items(shown, key = { it.id }) { m -> EventRow(m, onPlay) }
        item { Box(Modifier.heightIn(min = 16.dp)) }
    }
}

@Composable
private fun EventRow(m: NtfyMsg, onPlay: (PlayItem) -> Unit) {
    val ctx = LocalContext.current
    val kind = kindOf(m)
    val (tint, dot) = when (kind) {
        Kind.Clip, Kind.Motion -> Color(0xFF3A1D1F) to C.Red
        Kind.System -> Color(0xFF14302A) to C.Green
        Kind.Warn -> Color(0xFF3A2E14) to C.Amber
    }
    val local = m.attName?.let { File(CamService.clipDir(ctx), it) }?.takeIf { it.exists() }
    val expired = m.attExpires in 1..System.currentTimeMillis()

    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surface).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tint), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(m.title.ifBlank { "Message" }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = C.Text,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (isToday(m.time)) hhmm(m.time) else whenLabel(m.time), fontSize = 12.sp, fontFamily = C.Mono, color = C.Muted)
            }
            Text(m.message, fontSize = 13.sp, color = C.Muted)
            if (kind == Kind.Clip) {
                val item = when {
                    local != null -> PlayItem(whenLabel(local.lastModified()), local.name, file = local)
                    !expired && m.attUrl != null -> PlayItem(whenLabel(m.time), m.attName ?: "clip", url = m.attUrl)
                    else -> null
                }
                if (item != null) {
                    Row(
                        Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(C.Line)
                            .clickable { onPlay(item) }.heightIn(min = 36.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, tint = C.Text, modifier = Modifier.size(16.dp))
                        Text(if (local != null) " Play clip" else " Play from ntfy", fontSize = 13.sp, color = C.Text)
                    }
                }
                if (local == null && expired) {
                    Text("Attachment expired on ntfy, and no local copy", fontSize = 12.sp, color = C.Amber)
                }
            }
        }
    }
}
