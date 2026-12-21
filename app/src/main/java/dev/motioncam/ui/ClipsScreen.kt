package dev.motioncam.ui

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.motioncam.CamService
import dev.motioncam.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Small in-memory cache so scrolling back doesn't re-decode thumbnails. */
private object Thumbs {
    private val cache = LruCache<String, Bitmap>(60)
    fun get(f: File): Bitmap? {
        val key = f.path + f.lastModified()
        cache.get(key)?.let { return it }
        return runCatching { ThumbnailUtils.createVideoThumbnail(f, Size(320, 240), null) }.getOrNull()
            ?.also { cache.put(key, it) }
    }
}

fun clipLengthMs(f: File): Long = runCatching {
    android.media.MediaMetadataRetriever().use {
        it.setDataSource(f.path)
        it.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
    }
}.getOrDefault(0L)

fun playItemsFor(files: List<File>) = files.map { PlayItem(whenLabel(it.lastModified()), it.name, file = it) }

@Composable
fun ClipsScreen(refreshKey: Int, onPlay: (List<PlayItem>, Int) -> Unit) {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    LaunchedEffect(refreshKey) { files = withContext(Dispatchers.IO) { CamService.clips(ctx) } }
    val prefs = remember { Prefs(ctx) }
    val total = files.sumOf { it.length() }
    val limit = prefs.storageGb * 1073741824L
    val groups = files.groupBy { dayLabel(it.lastModified()) }
    val items = playItemsFor(files)

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ScreenTitle("Clips") { Text("On this phone", fontSize = 13.sp, color = C.Muted) }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surface).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${files.size} clips · ${mb(total)} of ${prefs.storageGb} GB", fontSize = 13.sp, color = C.Text)
                        Text("Kept ${prefs.keepDays} days", fontSize = 13.sp, color = C.Muted)
                    }
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(C.Line)) {
                        Box(Modifier.fillMaxWidth((total.toFloat() / limit).coerceIn(0.01f, 1f)).height(8.dp)
                            .clip(RoundedCornerShape(4.dp)).background(C.Green))
                    }
                }
                if (files.isEmpty()) Text("No clips yet. They appear here when motion is recorded.", fontSize = 14.sp, color = C.Muted)
            }
        }
        groups.forEach { (day, dayFiles) ->
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("$day · ${dayFiles.size} clip${if (dayFiles.size == 1) "" else "s"}",
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = C.Muted, modifier = Modifier.padding(top = 4.dp))
            }
            items(dayFiles, key = { it.path }) { f ->
                ClipTile(f) { onPlay(items, files.indexOf(f)) }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(8.dp)) }
    }
}

@Composable
private fun ClipTile(f: File, onClick: () -> Unit) {
    val thumb by produceState<Bitmap?>(null, f) { value = withContext(Dispatchers.IO) { Thumbs.get(f) } }
    val len by produceState(0L, f) { value = withContext(Dispatchers.IO) { clipLengthMs(f) } }
    Column(Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1E2427))) {
            thumb?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.size(36.dp).align(Alignment.Center).clip(CircleShape).background(Color(0xB30E1113)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = C.Text, modifier = Modifier.size(18.dp))
            }
            if (len > 0) Text(
                duration(len), fontSize = 11.sp, fontFamily = C.Mono, color = C.Text,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC0E1113)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(hhmm(f.lastModified()), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = C.Text)
            Text(mb(f.length()), fontSize = 13.sp, color = C.Muted)
        }
    }
}
