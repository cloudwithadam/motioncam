package dev.motioncam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object C {
    val Bg = Color(0xFF0E1113)
    val Surface = Color(0xFF171B1E)
    val Line = Color(0xFF242A2E)
    val Border = Color(0xFF2C3337)
    val Text = Color(0xFFE8ECEE)
    val Muted = Color(0xFF9AA4AB)
    val Green = Color(0xFF2BD4A4)
    val Red = Color(0xFFFF5A5A)
    val Amber = Color(0xFFF5B23D)
    val Grey = Color(0xFF5B666D)
    val Mono = FontFamily.Monospace
}

@Composable
fun MotionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Green, onPrimary = Color(0xFF06231B),
            background = C.Bg, surface = C.Surface, onBackground = C.Text, onSurface = C.Text,
            surfaceVariant = C.Line, onSurfaceVariant = C.Muted, outline = C.Border, error = C.Red,
        ),
        content = content,
    )
}

@Composable
fun ScreenTitle(text: String, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = C.Text)
        trailing()
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, padding: Int = 16, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surface).padding(horizontal = padding.dp, vertical = 6.dp),
        content = content,
    )
}

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = C.Muted, letterSpacing = 0.5.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

/** One label / value row inside a Card. */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = C.Muted, divider: Boolean = true, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).let { if (onClick != null) it.clickable(onClick = onClick) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 14.sp, color = C.Text)
        Text(value, fontSize = 14.sp, color = valueColor)
    }
    if (divider) HorizontalDivider(color = C.Line)
}

/** Pill-shaped option button used for filters and choice rows. */
@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(50))
            .border(1.dp, C.Border, RoundedCornerShape(50))
            .background(if (selected) C.Text else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (selected) C.Bg else C.Text)
    }
}

fun hhmm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

fun isToday(ms: Long): Boolean {
    val a = Calendar.getInstance().apply { timeInMillis = ms }
    val b = Calendar.getInstance()
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

fun dayLabel(ms: Long): String {
    if (isToday(ms)) return "Today"
    if (isToday(ms + 24L * 3600 * 1000)) return "Yesterday"
    return SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(ms))
}

/** "Today 14:12", "Yesterday 22:31", "Mon 3 Dec 09:40". */
fun whenLabel(ms: Long): String = "${dayLabel(ms)} ${hhmm(ms)}"

fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s >= 86400 -> "${s / 86400}d ${(s % 86400) / 3600}h"
        s >= 3600 -> "${s / 3600}h ${(s % 3600) / 60}m"
        else -> "%d:%02d".format(s / 60, s % 60)
    }
}

fun mb(bytes: Long): String = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / 1073741824.0) else "%.1f MB".format(bytes / 1048576.0)
