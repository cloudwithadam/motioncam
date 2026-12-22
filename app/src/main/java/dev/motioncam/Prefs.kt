package dev.motioncam

import android.content.Context
import java.security.SecureRandom

/** All user settings. Read by both the UI and the service. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("motioncam", Context.MODE_PRIVATE)

    init {
        // First launch: generate a long random topic so it can't be guessed.
        if (!sp.contains("topic")) {
            val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val rnd = bytes.joinToString("") { "%02x".format(it) }
            sp.edit().putString("topic", "motioncam-$rnd").apply()
        }
    }

    var server: String
        get() = sp.getString("server", "https://ntfy.sh")!!.trimEnd('/')
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()

    var topic: String
        get() = sp.getString("topic", "")!!
        set(v) = sp.edit().putString("topic", v.trim()).apply()

    /** Percent of the picture that must change to count as motion. Lower = more sensitive. */
    var triggerPct: Float
        get() = sp.getFloat("triggerPct", 3f)
        set(v) = sp.edit().putFloat("triggerPct", v.coerceIn(0.2f, 50f)).apply()

    /** "auto" (detect when armed) or a manual position: portrait / left / right / upside. */
    var orientation: String
        get() = sp.getString("orientation", Orientation.AUTO)!!
        set(v) = sp.edit().putString("orientation", v).apply()

    var armDelaySec: Int
        get() = sp.getInt("armDelaySec", 30)
        set(v) = sp.edit().putInt("armDelaySec", v).apply()

    /** Capped at 45 s so a clip stays under the ntfy.sh attachment size limit. */
    var clipMaxSec: Int
        get() = sp.getInt("clipMaxSec", 45).coerceIn(10, 45)
        set(v) = sp.edit().putInt("clipMaxSec", v.coerceIn(10, 45)).apply()

    var keepDays: Int
        get() = sp.getInt("keepDays", 14)
        set(v) = sp.edit().putInt("keepDays", v).apply()

    var storageGb: Int
        get() = sp.getInt("storageGb", 10)
        set(v) = sp.edit().putInt("storageGb", v).apply()

    /** What goes to ntfy after a clip: "sheet" (contact sheet image) or "clip" (the MP4 itself). */
    var sendMode: String
        get() = sp.getString("sendMode", "sheet")!!
        set(v) = sp.edit().putString("sendMode", v).apply()

    /** Largest attachment the ntfy server accepts. Free ntfy.sh = 2 MB. */
    var attachLimitMb: Int
        get() = sp.getInt("attachLimitMb", 2)
        set(v) = sp.edit().putInt("attachLimitMb", v).apply()

    /** "Still running" message every this many hours while armed. 0 = off. */
    var heartbeatHours: Int
        get() = sp.getInt("heartbeatHours", 4)
        set(v) = sp.edit().putInt("heartbeatHours", v).apply()

    val attachLimitBytes: Long get() = attachLimitMb * 1024L * 1024L

    companion object {
        /** Sensitivity 1..10 (UI slider) mapped to trigger area %. */
        val SENSITIVITY_PCT = floatArrayOf(20f, 15f, 10f, 7f, 5f, 4f, 3f, 2f, 1.5f, 1f)

        fun sensitivityFor(pct: Float): Int {
            var best = 0
            for (i in SENSITIVITY_PCT.indices) {
                if (kotlin.math.abs(SENSITIVITY_PCT[i] - pct) < kotlin.math.abs(SENSITIVITY_PCT[best] - pct)) best = i
            }
            return best + 1
        }
    }
}
