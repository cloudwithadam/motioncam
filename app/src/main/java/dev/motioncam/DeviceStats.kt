package dev.motioncam

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.StatFs
import java.util.Calendar

/** Battery reading from the sticky ACTION_BATTERY_CHANGED broadcast. */
data class Battery(val pct: Int, val plugged: Boolean, val tempC: Float?)

/** Phone health, appended as a one-line footer to every ntfy message. */
object DeviceStats {

    fun battery(ctx: Context): Battery? {
        val i = ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        return fromIntent(i)
    }

    fun fromIntent(i: Intent): Battery? {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return null
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return Battery(
            pct = level * 100 / scale,
            plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            tempC = if (temp == Int.MIN_VALUE) null else temp / 10f,
        )
    }

    /** "good" / "fair" / "weak", or null when not on Wi-Fi or unknown. */
    private fun wifi(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val rssi = caps.signalStrength
        return when {
            rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED -> null
            rssi >= -60 -> "good"
            rssi >= -70 -> "fair"
            else -> "weak"
        } + " ($rssi dBm)"
    }

    private fun freeBytes(ctx: Context): Long =
        runCatching { StatFs(CamService.clipDir(ctx).path).availableBytes }.getOrDefault(-1)

    private fun clipsToday(ctx: Context): Int {
        val midnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return CamService.clips(ctx).count { it.lastModified() >= midnight }
    }

    fun duration(ms: Long): String {
        val m = ms / 60_000
        return if (m < 60) "${m}m" else "${m / 60}h${"%02d".format(m % 60)}m"
    }

    /** e.g. "🔋 87% ⚡ plugged in · 🌡 34°C · 📶 good (-55 dBm) · 💾 41.2 GB free · armed 3h12m · 4 clips today" */
    fun footer(ctx: Context): String = runCatching {
        val parts = ArrayList<String>()
        battery(ctx)?.let { b ->
            parts += "🔋 ${b.pct}% " + if (b.plugged) "⚡ plugged in" else "⚠️ on battery"
            b.tempC?.let { parts += "🌡 ${"%.0f".format(it)}°C" }
        }
        wifi(ctx)?.let { parts += "📶 $it" }
        freeBytes(ctx).takeIf { it >= 0 }?.let { parts += "💾 ${"%.1f".format(it / 1_073_741_824.0)} GB free" }
        val st = CamStore.state.value
        if (st.mode != Mode.Stopped && st.startedAt > 0) parts += "armed ${duration(System.currentTimeMillis() - st.startedAt)}"
        parts += "${clipsToday(ctx)} clips today"
        parts.joinToString(" · ")
    }.getOrDefault("")
}
