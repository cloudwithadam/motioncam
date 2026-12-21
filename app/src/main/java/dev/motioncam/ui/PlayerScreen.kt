package dev.motioncam.ui

import android.content.Intent
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.io.File

/** A clip to play: a local file, or an ntfy attachment URL. */
data class PlayItem(val title: String, val subtitle: String, val file: File? = null, val url: String? = null)

@Composable
fun PlayerScreen(items: List<PlayItem>, startIndex: Int, onBack: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    var index by remember { mutableIntStateOf(startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))) }
    val item = items.getOrNull(index) ?: run { onBack(); return }
    var video by remember { mutableStateOf<VideoView?>(null) }
    var playing by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(0) }
    var pos by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    // Load the current item into the VideoView whenever it changes.
    LaunchedEffect(video, index) {
        val v = video ?: return@LaunchedEffect
        error = null; durationMs = 0; pos = 0f
        if (item.file != null) v.setVideoPath(item.file.path) else v.setVideoPath(item.url)
        v.start(); playing = true
    }
    LaunchedEffect(playing, video) {
        while (playing) {
            video?.let { v -> if (!dragging && v.duration > 0) { durationMs = v.duration; pos = v.currentPosition.toFloat() } }
            delay(200)
        }
    }
    DisposableEffect(Unit) { onDispose { video?.stopPlayback() } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IconButton(onClick = onBack, colors = IconButtonDefaults.iconButtonColors(containerColor = C.Surface, contentColor = C.Text)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Column {
                Text(item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = C.Text)
                Text(item.subtitle, fontSize = 12.sp, fontFamily = C.Mono, color = C.Muted)
            }
        }

        Box(Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        setOnPreparedListener { mp -> durationMs = mp.duration }
                        setOnCompletionListener { playing = false; pos = durationMs.toFloat() }
                        setOnErrorListener { _, what, _ -> error = "Can't play this clip ($what)"; playing = false; true }
                        video = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            error?.let { Text(it, color = C.Amber, fontSize = 14.sp) }
        }

        Column {
            Slider(
                value = pos, valueRange = 0f..(durationMs.coerceAtLeast(1)).toFloat(),
                onValueChange = { dragging = true; pos = it },
                onValueChangeFinished = { video?.seekTo(pos.toInt()); dragging = false },
                colors = SliderDefaults.colors(thumbColor = C.Text, activeTrackColor = C.Text, inactiveTrackColor = C.Line),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(duration(pos.toLong()), fontSize = 12.sp, fontFamily = C.Mono, color = C.Muted)
                Text(duration(durationMs.toLong()), fontSize = 12.sp, fontFamily = C.Mono, color = C.Muted)
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (index < items.size - 1) index++ }, enabled = index < items.size - 1,
                modifier = Modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(containerColor = C.Surface, contentColor = C.Text)) {
                Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = "Older clip")
            }
            Spacer(Modifier.width(28.dp))
            IconButton(
                onClick = {
                    val v = video ?: return@IconButton
                    if (playing) { v.pause(); playing = false } else { v.start(); playing = true }
                },
                modifier = Modifier.size(64.dp),
                colors = IconButtonDefaults.iconButtonColors(containerColor = C.Text, contentColor = C.Bg),
            ) {
                if (playing) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(6.dp, 20.dp).background(C.Bg)); Box(Modifier.size(6.dp, 20.dp).background(C.Bg))
                } else Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.width(28.dp))
            IconButton(onClick = { if (index > 0) index-- }, enabled = index > 0,
                modifier = Modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(containerColor = C.Surface, contentColor = C.Text)) {
                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = "Newer clip")
            }
        }

        val f = item.file
        Card {
            InfoRow("Length", if (durationMs > 0) duration(durationMs.toLong()) else "…")
            if (f != null) {
                InfoRow("Size", mb(f.length()))
                InfoRow("Stored", "On this phone", divider = false)
            } else {
                InfoRow("Stored", "ntfy attachment (temporary)", C.Amber, divider = false)
            }
        }

        if (f != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(Intent.createChooser(send, "Share clip"))
                },
                modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.Line, contentColor = C.Text),
            ) { Text("Share", fontWeight = FontWeight.SemiBold) }
            Button(
                onClick = { confirmDelete = true },
                modifier = Modifier.weight(1f).height(52.dp).border(1.dp, Color(0xFF5A2A2C), RoundedCornerShape(14.dp)),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color(0xFFFF7A7A)),
            ) { Text("Delete", fontWeight = FontWeight.SemiBold) }
        }
    }

    if (confirmDelete && item.file != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this clip?") },
            text = { Text(item.file.name) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    video?.stopPlayback()
                    item.file.delete()
                    onDeleted()
                }) { Text("Delete", color = C.Red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

