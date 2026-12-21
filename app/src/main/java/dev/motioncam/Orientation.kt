package dev.motioncam

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import kotlin.math.atan2
import kotlin.math.roundToInt

/** Works out which way up the phone is standing, so video and pictures come out upright. */
object Orientation {

    /** Settings values. */
    const val AUTO = "auto"
    val MANUAL = listOf("portrait", "left", "right", "upside")

    fun label(pref: String) = when (pref) {
        "portrait" -> "Portrait"
        "left" -> "Top edge left"
        "right" -> "Top edge right"
        "upside" -> "Upside down"
        else -> "Auto"
    }

    fun rotationName(r: Int) = when (r) {
        Surface.ROTATION_90 -> "Landscape, top edge left"
        Surface.ROTATION_270 -> "Landscape, top edge right"
        Surface.ROTATION_180 -> "Upside down"
        else -> "Portrait"
    }

    /** Manual setting -> Surface.ROTATION_*, or null for Auto. */
    fun manualRotation(pref: String): Int? = when (pref) {
        "portrait" -> Surface.ROTATION_0
        "left" -> Surface.ROTATION_90
        "right" -> Surface.ROTATION_270
        "upside" -> Surface.ROTATION_180
        else -> null
    }

    /**
     * Samples the accelerometer briefly and calls back on the main thread with a Surface.ROTATION_*,
     * or null if the phone is lying flat (no up/down) or there is no sensor.
     */
    fun detect(ctx: Context, onResult: (Int?) -> Unit) {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) { onResult(null); return }
        val main = Handler(Looper.getMainLooper())
        var sx = 0f; var sy = 0f; var sz = 0f; var n = 0
        var done = false
        lateinit var listener: SensorEventListener
        lateinit var timeout: Runnable

        fun finish() {
            if (done) return
            done = true
            sm.unregisterListener(listener)
            main.removeCallbacks(timeout)
            onResult(if (n == 0) null else fromGravity(sx / n, sy / n, sz / n))
        }
        timeout = Runnable { finish() }
        listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                sx += e.values[0]; sy += e.values[1]; sz += e.values[2]
                if (++n >= 8) main.post { finish() }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, main)
        main.postDelayed(timeout, 1500)
    }

    /** Same maths as Android's OrientationEventListener, then the CameraX rotation mapping. */
    private fun fromGravity(x: Float, y: Float, z: Float): Int? {
        val gx = -x; val gy = -y; val gz = -z
        if ((gx * gx + gy * gy) * 4 < gz * gz) return null // lying flat
        var deg = 90 - Math.toDegrees(atan2(-gy, gx).toDouble()).roundToInt()
        while (deg >= 360) deg -= 360
        while (deg < 0) deg += 360
        return when (deg) {
            in 45..134 -> Surface.ROTATION_270
            in 135..224 -> Surface.ROTATION_180
            in 225..314 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
    }
}
