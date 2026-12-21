package dev.motioncam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.motioncam.CamStore
import dev.motioncam.Mode
import dev.motioncam.Ntfy
import dev.motioncam.Prefs
import kotlinx.coroutines.delay

@SuppressLint("BatteryLife") // single-purpose sideloaded device; this exemption is the point
@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val st by CamStore.state.collectAsStateWithLifecycle()

    var server by remember { mutableStateOf(prefs.server) }
    var topic by remember { mutableStateOf(prefs.topic) }
    var sens by remember { mutableIntStateOf(Prefs.sensitivityFor(prefs.triggerPct)) }
    var landscape by remember { mutableStateOf(prefs.landscape) }
    var armDelay by remember { mutableIntStateOf(prefs.armDelaySec) }
    var clipMax by remember { mutableIntStateOf(prefs.clipMaxSec) }
    var keepDays by remember { mutableIntStateOf(prefs.keepDays) }
    var storageGb by remember { mutableIntStateOf(prefs.storageGb) }
    var exempt by remember { mutableStateOf(false) }
    var notifOk by remember { mutableStateOf(false) }

    // Re-check permission state while visible (the user may come back from system settings).
    LaunchedEffect(Unit) {
        while (true) {
            exempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
            notifOk = Build.VERSION.SDK_INT < 33 ||
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            delay(1500)
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = C.Green, unfocusedBorderColor = C.Border,
        focusedContainerColor = C.Bg, unfocusedContainerColor = C.Bg,
        focusedTextColor = C.Text, unfocusedTextColor = C.Text, focusedLabelColor = C.Green, unfocusedLabelColor = C.Muted,
    )
    val running = st.mode != Mode.Stopped

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle("Settings")

        SectionLabel("Notifications")
        Card(padding = 16) {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = server, onValueChange = { server = it; prefs.server = it.ifBlank { "https://ntfy.sh" } },
                    label = { Text("ntfy server") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = topic, onValueChange = { topic = it; if (it.isNotBlank()) prefs.topic = it },
                    label = { Text("Topic (subscribe to this in the ntfy app)") }, singleLine = true, colors = fieldColors,
                    textStyle = TextStyle(fontFamily = C.Mono, fontSize = 13.sp), modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Copy topic", Modifier.weight(1f)) {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ntfy topic", topic))
                        Toast.makeText(ctx, "Topic copied", Toast.LENGTH_SHORT).show()
                    }
                    SecondaryButton("Send test", Modifier.weight(1f)) {
                        Ntfy.send(ctx, "MotionCam test", "Notifications are working", 3, "white_check_mark")
                        Toast.makeText(ctx, "Sent", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        SectionLabel("Detection")
        Card {
            Column(Modifier.padding(vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Sensitivity", fontSize = 14.sp, color = C.Text)
                    Text(sensLabel(sens), fontSize = 14.sp, color = C.Muted)
                }
                Slider(
                    value = sens.toFloat(), valueRange = 1f..10f, steps = 8,
                    onValueChange = { sens = it.toInt(); prefs.triggerPct = Prefs.SENSITIVITY_PCT[sens - 1] },
                )
                // Live meter: picture change right now vs. the trigger line.
                val trigger = Prefs.SENSITIVITY_PCT[sens - 1] / 100f
                val scale = 0.25f // meter spans 0..25 % of the picture
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (running) "Motion now (live)" else "Motion now: arm to see it live", fontSize = 12.sp, color = C.Muted)
                    Text("trigger line", fontSize = 12.sp, color = C.Amber)
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(18.dp)) {
                    Box(Modifier.fillMaxWidth().height(10.dp).align(Alignment.Center).clip(RoundedCornerShape(5.dp)).background(C.Line))
                    Box(
                        Modifier.fillMaxWidth((st.motionLevel / scale).coerceIn(0f, 1f)).height(10.dp).align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(5.dp)).background(if (st.motionLevel >= trigger) C.Red else C.Muted),
                    )
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp)) {
                        Box(Modifier.offset(x = maxWidth * (trigger / scale).coerceIn(0f, 1f)).width(2.dp).height(18.dp).background(C.Amber))
                    }
                }
                Text("Wave a hand in front of the camera: if the bar passes the line, it triggers.", fontSize = 12.sp, color = C.Muted)
                HorizontalDivider(color = C.Line, modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Phone stands in landscape", fontSize = 14.sp, color = C.Text, modifier = Modifier.weight(1f))
                    Switch(checked = landscape, onCheckedChange = { landscape = it; prefs.landscape = it })
                }
                HorizontalDivider(color = C.Line)
                Choice("Arm delay", listOf(10, 30, 60, 120), armDelay, { "${it}s" }) { armDelay = it; prefs.armDelaySec = it }
            }
        }
        if (running) Text("Orientation and arm delay apply the next time you arm. Sensitivity applies now.", fontSize = 12.sp, color = C.Muted)

        SectionLabel("Recording & storage")
        Card {
            Column(Modifier.padding(vertical = 4.dp)) {
                Choice("Max clip length", listOf(15, 30, 45), clipMax, { "${it}s" }) { clipMax = it; prefs.clipMaxSec = it }
                HorizontalDivider(color = C.Line)
                Choice("Keep clips for", listOf(3, 7, 14, 30), keepDays, { "${it}d" }) { keepDays = it; prefs.keepDays = it }
                HorizontalDivider(color = C.Line)
                Choice("Storage limit", listOf(2, 5, 10, 20), storageGb, { "${it} GB" }) { storageGb = it; prefs.storageGb = it }
            }
        }

        SectionLabel("Keep it running")
        Card {
            ActionRow("Battery optimisation off", exempt) {
                ctx.startActivity(
                    if (exempt) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                )
            }
            HorizontalDivider(color = C.Line)
            ActionRow("Notifications allowed", notifOk) {
                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            }
            HorizontalDivider(color = C.Line)
            ActionRow("Phone maker's app-sleeping settings", null) {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
            }
        }
        Text(
            "Many phones put background apps to sleep on top of standard Android. Exclude MotionCam there too " +
                "(for example a \"never sleeping apps\" list). dontkillmyapp.com has steps for each brand.",
            fontSize = 12.sp, color = C.Muted, lineHeight = 17.sp,
        )
    }
}

private fun sensLabel(s: Int) = when (s) {
    in 1..2 -> "Very low"; in 3..4 -> "Low"; in 5..6 -> "Medium"; in 7..8 -> "High"; else -> "Very high"
}

@Composable
private fun SecondaryButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier.height(44.dp), shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = C.Line, contentColor = C.Text),
    ) { Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun <T> Choice(label: String, options: List<T>, value: T, fmt: (T) -> String, onPick: (T) -> Unit) {
    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 14.sp, color = C.Text)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> Chip(fmt(o), o == value) { onPick(o) } }
        }
    }
}

/** A checklist row. done=null means "can't detect, just offer the button". */
@Composable
private fun ActionRow(label: String, done: Boolean?, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = C.Text, modifier = Modifier.weight(1f))
        if (done == true) Text("Done", fontSize = 14.sp, color = C.Green)
        else TextButton(onClick = onOpen) { Text("Open", color = C.Amber, fontWeight = FontWeight.SemiBold) }
    }
}

