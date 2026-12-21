package dev.motioncam.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.motioncam.CamService
import dev.motioncam.CamStore
import dev.motioncam.Mode
import dev.motioncam.Ntfy
import dev.motioncam.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class Health(
    val charging: Boolean = false, val batteryPct: Int = 0,
    val wifi: Boolean = false, val batteryExempt: Boolean = false,
    val clipsToday: Int = 0, val clipCount: Int = 0, val clipBytes: Long = 0,
)

private fun readHealth(ctx: Context): Health {
    val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val plugged = (bat?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    val exempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    val clips = CamService.clips(ctx)
    return Health(
        charging = plugged, batteryPct = if (scale > 0) level * 100 / scale else 0, wifi = wifi, batteryExempt = exempt,
        clipsToday = clips.count { isToday(it.lastModified()) }, clipCount = clips.size, clipBytes = clips.sumOf { it.length() },
    )
}

@Composable
fun StatusScreen(onArm: () -> Unit, onStop: () -> Unit, onOpenSettings: () -> Unit, onOpenLatest: (() -> Unit)?) {
    val ctx = LocalContext.current
    val st by CamStore.state.collectAsStateWithLifecycle()
    val ntfy by Ntfy.status.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var health by remember { mutableStateOf(Health()) }

    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            now = System.currentTimeMillis()
            if (n++ % 5 == 0) health = withContext(Dispatchers.IO) { readHealth(ctx) }
            delay(1000)
        }
    }

    val ring = when (st.mode) {
        Mode.Stopped -> C.Grey; Mode.Arming -> C.Amber; Mode.Armed -> C.Green; Mode.Recording -> C.Red
    }
    val clipMax = Prefs(ctx).clipMaxSec
    val (label, big, sub) = when (st.mode) {
        Mode.Stopped -> Triple("STOPPED", "Not watching", "Tap Arm, then leave within ${Prefs(ctx).armDelaySec} s")
        Mode.Arming -> Triple("ARMING", duration(st.armAt - now + 999), "Leave now. Watching starts when this reaches 0")
        Mode.Armed -> Triple("ARMED", "Watching",
            if (st.lastMotion > 0) "Last motion ${whenLabel(st.lastMotion)}" else "No motion yet")
        Mode.Recording -> Triple("RECORDING", "${duration(now - st.recordingSince)} / ${duration(clipMax * 1000L)}",
            "Motion now · alert sent to ntfy")
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenTitle("MotionCam") {
            val ok = ntfy.lastOk > 0 && ntfy.lastOk >= ntfy.lastErrorAt
            val failed = ntfy.lastErrorAt > ntfy.lastOk
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(C.Surface).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (failed) C.Red else if (ok) C.Green else C.Grey))
                Text(
                    when { failed -> "  ntfy failing"; ok -> "  ntfy OK · ${hhmm(ntfy.lastOk)}"; else -> "  ntfy: nothing sent yet" },
                    fontSize = 12.sp, color = C.Muted,
                )
            }
        }

        // Big state card
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.Surface)
                .border(1.dp, ring, RoundedCornerShape(20.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(112.dp).border(6.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(if (st.mode == Mode.Recording) 40.dp else 28.dp).clip(CircleShape)
                    .background(if (st.mode == Mode.Recording) C.Red else ring.copy(alpha = 0.45f)))
            }
            Text(label, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, color = ring)
            Text(big, fontSize = 16.sp, fontFamily = C.Mono, color = C.Text)
            Text(sub, fontSize = 13.sp, color = C.Muted, textAlign = TextAlign.Center)
            st.error?.let { Text(it, fontSize = 13.sp, color = C.Amber, textAlign = TextAlign.Center) }
        }

        // Stats
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Clips today", health.clipsToday.toString(), Modifier.weight(1f))
            Stat("Clips stored", health.clipCount.toString(), Modifier.weight(1f), mb(health.clipBytes))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Last motion", if (st.lastMotion > 0) hhmm(st.lastMotion) else "—", Modifier.weight(1f),
                if (st.lastMotion > 0 && !isToday(st.lastMotion)) dayLabel(st.lastMotion) else null)
            Stat("Running for", if (st.mode != Mode.Stopped) duration(now - st.startedAt) else "—", Modifier.weight(1f))
        }

        Card {
            if (st.mode != Mode.Stopped && st.orientation != null) InfoRow("Orientation", st.orientation!!)
            InfoRow("Power", if (health.charging) "Charging · ${health.batteryPct}%" else "On battery · ${health.batteryPct}%",
                if (health.charging) C.Green else C.Amber)
            InfoRow("Wi-Fi", if (health.wifi) "Connected" else "No internet", if (health.wifi) C.Green else C.Red)
            val ntfyFailing = ntfy.lastErrorAt > ntfy.lastOk
            InfoRow("ntfy", when {
                ntfyFailing -> "Problem at ${hhmm(ntfy.lastErrorAt)}"
                ntfy.lastOk > 0 -> "Last sent ${hhmm(ntfy.lastOk)}"
                else -> "Nothing sent yet"
            }, if (ntfyFailing) C.Amber else if (ntfy.lastOk > 0) C.Green else C.Muted)
            InfoRow("Battery restrictions", if (health.batteryExempt) "Off" else "Check settings",
                if (health.batteryExempt) C.Green else C.Amber, divider = false, onClick = onOpenSettings)
        }

        if (ntfy.lastErrorAt > ntfy.lastOk && ntfy.lastError != null) {
            Text("ntfy: ${ntfy.lastError}", fontSize = 13.sp, color = C.Amber, lineHeight = 18.sp)
        }

        if (onOpenLatest != null && st.mode != Mode.Recording) {
            Button(
                onClick = onOpenLatest, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.Surface, contentColor = C.Text),
            ) { Text("Play latest clip", fontSize = 15.sp) }
        }

        val (btn, bg, fg) = when (st.mode) {
            Mode.Stopped -> Triple("Arm", C.Green, Color(0xFF06231B))
            Mode.Arming -> Triple("Cancel", C.Line, C.Text)
            else -> Triple("Disarm", C.Line, C.Text)
        }
        Button(
            onClick = { if (st.mode == Mode.Stopped) onArm() else onStop() },
            modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg),
        ) { Text(btn, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier, extra: String? = null) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(C.Surface).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(label, fontSize = 12.sp, color = C.Muted)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = C.Text)
            if (extra != null) Text("  $extra", fontSize = 13.sp, color = C.Muted, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
}
