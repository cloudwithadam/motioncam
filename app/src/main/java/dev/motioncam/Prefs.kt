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

    var landscape: Boolean
        get() = sp.getBoolean("landscape", false)
        set(v) = sp.edit().putBoolean("landscape", v).apply()
}
