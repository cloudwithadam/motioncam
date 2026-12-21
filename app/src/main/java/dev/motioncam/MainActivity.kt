package dev.motioncam

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Single settings/control screen, built in code (no layouts, no AppCompat) to keep the APK tiny. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var server: EditText
    private lateinit var topic: EditText
    private lateinit var trigger: EditText
    private lateinit var landscape: CheckBox
    private lateinit var statusView: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() { refreshStatus(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val pad = dp(16)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, dp(12), 0, 0) }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; setOnClickListener { onClick() }
        }

        statusView = TextView(this).apply { textSize = 18f; setPadding(0, 0, 0, dp(8)) }
        col.addView(statusView)

        col.addView(button("Arm (starts in ${CamService.ARM_DELAY_MS / 1000}s)") { arm() })
        col.addView(button("Disarm") { stopService(Intent(this, CamService::class.java)) })

        col.addView(label("ntfy server"))
        server = EditText(this).apply { setText(prefs.server); setSingleLine(); inputType = InputType.TYPE_TEXT_VARIATION_URI }
        col.addView(server)

        col.addView(label("ntfy topic (subscribe to this in the ntfy app)"))
        topic = EditText(this).apply { setText(prefs.topic); setSingleLine() }
        col.addView(topic)

        col.addView(label("Trigger area % (lower = more sensitive)"))
        trigger = EditText(this).apply {
            setText(prefs.triggerPct.toString()); setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        col.addView(trigger)

        landscape = CheckBox(this).apply { text = "Phone stands in landscape"; isChecked = prefs.landscape }
        col.addView(landscape)

        col.addView(button("Save") { save(); toast("Saved (applies on next Arm)") })
        col.addView(button("Send test notification") {
            save(); Ntfy.send(this, "MotionCam test", "Notifications are working", 3, "white_check_mark"); toast("Sent")
        })
        col.addView(button("Allow running in background (battery)") { requestBatteryExemption() })
        col.addView(label(
            "Many phones also have their own app-killing battery settings - exclude MotionCam there too " +
            "(see dontkillmyapp.com for your brand). Keep the phone plugged in."
        ))

        val scroll = ScrollView(this).apply { addView(col) }
        // targetSdk 35 draws edge-to-edge; keep content clear of the status/nav bars.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            }
            insets
        }
        setContentView(scroll)
        requestPermissionsIfNeeded()
    }

    override fun onResume() { super.onResume(); ui.post(refresher) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(refresher) }

    private fun save() {
        prefs.server = server.text.toString().ifBlank { "https://ntfy.sh" }
        if (topic.text.isNotBlank()) prefs.topic = topic.text.toString()
        trigger.text.toString().toFloatOrNull()?.let { prefs.triggerPct = it }
        landscape.isChecked.let { prefs.landscape = it }
    }

    private fun arm() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissionsIfNeeded(); toast("Camera permission needed"); return
        }
        save()
        if (CamService.running) { toast("Already running"); return }
        startForegroundService(Intent(this, CamService::class.java))
    }

    private fun requestPermissionsIfNeeded() {
        val wanted = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    @SuppressLint("BatteryLife") // sideloaded single-purpose device; this exemption is the point
    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            toast("Already exempt. Check Battery = Unrestricted here.")
        } else {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun refreshStatus() {
        val files = CamService.clipDir(this).listFiles { f -> f.name.endsWith(".mp4") } ?: emptyArray()
        val mb = files.sumOf { it.length() } / 1_048_576
        val battery = if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "" else
            "\n⚠ Battery optimisation is ON - tap the battery button"
        statusView.text = "Status: ${CamService.status}\nClips stored: ${files.size} ($mb MB)$battery"
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

}
