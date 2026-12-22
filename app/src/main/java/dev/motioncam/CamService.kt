package dev.motioncam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.lifecycle.LifecycleService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CamService : LifecycleService() {

    companion object {
        private const val TAG = "CamService"
        private const val CHANNEL = "motioncam"
        private const val NOTIF_ID = 1

        const val ANALYZE_EVERY_MS = 250L       // ~4 motion checks per second
        const val HITS_TO_TRIGGER = 2           // consecutive motion checks needed (~0.5 s)
        const val POST_MOTION_MS = 10_000L      // keep recording this long after motion stops
        const val CLIP_MAX_BYTES = 200_000_000L // safety cap per local clip file
        const val VIDEO_BITRATE = 1_500_000     // ~11 MB per 60 s at 720p
        const val ALERT_COOLDOWN_MS = 60_000L   // at most one "motion detected" text per minute
        const val POWER_DEBOUNCE_MS = 5_000L    // ignore cable wiggles shorter than this
        val LOW_BATTERY_STEPS = intArrayOf(50, 20, 10, 5) // warn once at each level while unplugged

        fun clipDir(ctx: Context): File =
            (ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "clips")).also { it.mkdirs() }

        fun clips(ctx: Context): List<File> =
            clipDir(ctx).listFiles { f -> f.name.endsWith(".mp4") && f.length() > 0 }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()

        val running: Boolean get() = CamStore.state.value.mode != Mode.Stopped
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var analysisExec: ExecutorService
    private val detector = MotionDetector()
    private lateinit var prefs: Prefs

    private var started = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var analysisUc: ImageAnalysis? = null
    private var recording: Recording? = null
    private var stopping = false

    private var armAtElapsed = 0L
    private var lastFrame = 0L
    private var lastMotionElapsed = 0L
    private var lastAlert = 0L
    private var lastCamError = 0L
    private var hits = 0
    private var notifText = ""

    /** Set on the main thread when motion triggers; the analyzer turns the next frame into a snapshot. */
    private class SnapRequest(val file: File, val clipName: String)
    @Volatile private var snapRequest: SnapRequest? = null

    // Power alerts
    private var plugged: Boolean? = null       // last reported state
    private var pendingPlugged: Boolean? = null
    private var lowWarnedAt = 101              // lowest step already warned about since unplugging
    private var lastPct = 100
    private val powerCheck = Runnable { reportPower() }
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { onBattery(i) }
    }

    // Heartbeat
    private var clipsSinceBeat = 0
    private var lastBeatAt = 0L
    private val heartbeat = Runnable { sendHeartbeat() }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        analysisExec = Executors.newSingleThreadExecutor()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "MotionCam", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        try {
            startForeground(NOTIF_ID, buildNotif("Starting..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } catch (e: Exception) {
            // Android blocks starting the camera from the background (e.g. a restart after the
            // system killed us). Tell the user rather than dying silently.
            Log.e(TAG, "startForeground failed", e)
            Ntfy.send(this, "MotionCam could not start", "Open the app and press Arm. ($e)", 4, "warning")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            acquireLocks()
            val delayMs = prefs.armDelaySec * 1000L
            armAtElapsed = SystemClock.elapsedRealtime() + delayMs
            val now = System.currentTimeMillis()
            CamStore.update { CamState(mode = Mode.Arming, startedAt = now, armAt = now + delayMs, lastMotion = it.lastMotion) }
            updateNotif()
            startCamera()
            Ntfy.send(this, "MotionCam arming", "Armed in ${prefs.armDelaySec}s", 2, "lock")
            // Sticky broadcast: delivers the current state at once, then every change.
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            lastBeatAt = now
            scheduleHeartbeat()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(heartbeat)
        main.removeCallbacks(powerCheck)
        if (started) runCatching { unregisterReceiver(batteryReceiver) }
        recording?.stop()
        recording = null
        analysisExec.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        val lastMotion = CamStore.state.value.lastMotion
        CamStore.update { CamState(lastMotion = lastMotion) }
        if (started) Ntfy.send(this, "MotionCam disarmed", "Monitoring stopped", 2, "unlock")
        super.onDestroy()
    }

    /** Every battery change. Power changes are reported after they've held for a few seconds. */
    private fun onBattery(i: Intent) {
        val b = DeviceStats.fromIntent(i) ?: return
        lastPct = b.pct
        if (plugged == null) { plugged = b.plugged; return } // state at arm time: no alert
        if (b.plugged != plugged) {
            if (pendingPlugged != b.plugged) {
                pendingPlugged = b.plugged
                main.removeCallbacks(powerCheck)
                main.postDelayed(powerCheck, POWER_DEBOUNCE_MS)
            }
        } else if (pendingPlugged != null) {
            pendingPlugged = null // flipped back within the debounce window
            main.removeCallbacks(powerCheck)
        }
        if (!b.plugged) {
            val step = LOW_BATTERY_STEPS.firstOrNull { b.pct <= it && it < lowWarnedAt }
            if (step != null && plugged == false) {
                lowWarnedAt = LOW_BATTERY_STEPS.filter { b.pct <= it }.min()
                Ntfy.send(this, "MotionCam battery ${b.pct}%", "Running on battery. Plug the phone back in.",
                    if (b.pct <= 20) 5 else 4, "battery,warning")
            }
        }
    }

    private fun reportPower() {
        val now = pendingPlugged ?: return
        pendingPlugged = null
        if (now == plugged) return
        plugged = now
        if (now) {
            lowWarnedAt = 101
            Ntfy.send(this, "MotionCam power restored", "Charger connected again.", 3, "electric_plug,white_check_mark")
        } else {
            // The unplug alert already shows the level: only warn at the next step down.
            lowWarnedAt = LOW_BATTERY_STEPS.filter { lastPct <= it }.minOrNull() ?: 101
            Ntfy.send(this, "MotionCam unplugged!", "Power was disconnected. Running on battery.", 5, "electric_plug,warning")
        }
    }

    private fun scheduleHeartbeat() {
        main.removeCallbacks(heartbeat)
        val h = prefs.heartbeatHours
        if (h > 0) main.postDelayed(heartbeat, h * 3_600_000L)
    }

    private fun sendHeartbeat() {
        val now = System.currentTimeMillis()
        val n = clipsSinceBeat
        clipsSinceBeat = 0
        val since = DeviceStats.duration(now - lastBeatAt)
        lastBeatAt = now
        val events = when (n) { 0 -> "No motion"; 1 -> "1 motion clip"; else -> "$n motion clips" }
        Ntfy.send(this, "MotionCam OK", "Still armed. $events in the last $since.", 2, "white_check_mark")
        scheduleHeartbeat()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MotionCam::cam").apply { acquire() }
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MotionCam::wifi").apply { acquire() }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                // Manual setting, or portrait until Auto has read the sensor (just below).
                val manual = Orientation.manualRotation(prefs.orientation)
                val rotation = manual ?: Surface.ROTATION_0

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                    )
                    .setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExec) { img ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastFrame < ANALYZE_EVERY_MS) { img.close(); return@setAnalyzer }
                    lastFrame = now
                    val motion = try {
                        val f = detector.process(img)
                        snapRequest?.let { req -> snapRequest = null; sendSnapshot(img, req) }
                        f
                    } finally { img.close() }
                    main.post { onFrame(motion, now) }
                }

                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                    .setTargetVideoEncodingBitRate(VIDEO_BITRATE)
                    .build()
                val vc = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()

                provider.unbindAll()
                val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis, vc)
                videoCapture = vc
                analysisUc = analysis
                if (manual != null) {
                    CamStore.update { it.copy(orientation = Orientation.rotationName(manual)) }
                } else {
                    applyAutoOrientation() // first guess now; detected again when the countdown ends
                }

                camera.cameraInfo.cameraState.observe(this) { st ->
                    val err = st.error
                    CamStore.update { it.copy(error = err?.let { e -> "Camera error ${e.code}" }) }
                    if (err == null) return@observe
                    val now = SystemClock.elapsedRealtime()
                    Log.w(TAG, "Camera error ${err.code}")
                    if (now - lastCamError > 10 * 60_000L) {
                        lastCamError = now
                        Ntfy.send(this, "MotionCam camera error", "Camera error code ${err.code} (CameraX will retry)", 4, "warning")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Camera setup failed", e)
                CamStore.update { it.copy(error = "Camera failed: ${e.message}") }
                Ntfy.send(this, "MotionCam camera failed", e.toString(), 5, "rotating_light")
            }
        }, mainExecutor)
    }

    /** Runs on the main thread for every analysed frame. */
    private fun onFrame(motion: Motion, now: Long) {
        val frac = motion.frac
        // Motion timeline of the clip being recorded, used to pick the summary frames.
        clipTrack?.let { tr ->
            if (tr.samples.size < 1000) tr.samples += Moment(now - tr.t0Elapsed, frac, motion.boxes, motion.aspect)
        }
        if (!started || CamStore.state.value.mode == Mode.Stopped) return
        CamStore.update { it.copy(motionLevel = frac) }
        if (now < armAtElapsed) return
        if (CamStore.state.value.mode == Mode.Arming) {
            CamStore.update { it.copy(mode = Mode.Armed) }
            updateNotif()
            // The phone has been put down by now: lock in its final position for this session.
            if (prefs.orientation == Orientation.AUTO) applyAutoOrientation()
        }
        // Read every frame so sensitivity changes in Settings apply immediately.
        val triggerFrac = prefs.triggerPct / 100f
        hits = if (frac >= triggerFrac) hits + 1 else 0
        if (hits >= HITS_TO_TRIGGER) {
            lastMotionElapsed = now
            CamStore.update { it.copy(lastMotion = System.currentTimeMillis()) }
            if (recording == null) startClip(now)
        }
        if (recording != null && !stopping && now - lastMotionElapsed > POST_MOTION_MS) {
            stopping = true
            recording?.stop()
        }
    }

    /** Reads the motion sensor and points the camera outputs the right way up. */
    private fun applyAutoOrientation() {
        Orientation.detect(this) { detected ->
            if (CamStore.state.value.mode == Mode.Stopped) return@detect
            val r = detected ?: Surface.ROTATION_0
            analysisUc?.targetRotation = r
            if (recording == null) videoCapture?.targetRotation = r
            val name = if (detected == null) "Portrait (phone is flat, can't tell)" else "${Orientation.rotationName(r)} (auto)"
            Log.i(TAG, "Orientation: $name")
            CamStore.update { it.copy(orientation = name) }
        }
    }

    /** Motion samples for one clip. Times are re-based when the video actually starts. */
    private class ClipTrack(var t0Elapsed: Long, var t0Wall: Long) {
        val samples = ArrayList<Moment>()
    }
    private var clipTrack: ClipTrack? = null

    private fun startClip(now: Long) {
        val vc = videoCapture ?: return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(clipDir(this), "clip_$stamp.mp4")
        val startMs = System.currentTimeMillis()
        val track = ClipTrack(now, startMs)
        val opts = FileOutputOptions.Builder(file)
            .setDurationLimitMillis(prefs.clipMaxSec * 1000L)
            .setFileSizeLimit(CLIP_MAX_BYTES)
            .build()
        try {
            recording = vc.output.prepareRecording(this, opts).start(mainExecutor) { ev ->
                val tr = track
                if (ev is VideoRecordEvent.Start) {
                    // Video time 0 is now: shift samples taken while the recorder was starting.
                    val shift = SystemClock.elapsedRealtime() - tr.t0Elapsed
                    for (i in tr.samples.indices) tr.samples[i] = tr.samples[i].copy(tMs = tr.samples[i].tMs - shift)
                    tr.t0Elapsed += shift
                    tr.t0Wall = System.currentTimeMillis()
                }
                if (ev is VideoRecordEvent.Finalize) {
                    if (clipTrack === tr) clipTrack = null
                    onClipDone(file, tr, ev)
                }
            }
            stopping = false
            clipTrack = track
            clipsSinceBeat++
            CamStore.update { it.copy(mode = Mode.Recording, recordingSince = System.currentTimeMillis(), recordingFile = file.name) }
            updateNotif()
        } catch (e: Exception) {
            Log.e(TAG, "start recording failed", e)
            recording = null
            return
        }
        if (now - lastAlert > ALERT_COOLDOWN_MS) {
            lastAlert = now
            // The analyzer grabs the next frame (~0.25 s) and sends it with the alert.
            snapRequest = SnapRequest(File(cacheDir, "${file.nameWithoutExtension}_snap.jpg"), file.name)
        }
    }

    /** Runs on the analysis thread with a live frame. Falls back to a text alert if the image fails. */
    private fun sendSnapshot(img: androidx.camera.core.ImageProxy, req: SnapRequest) {
        val now = System.currentTimeMillis()
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))
        val msg = "Motion at $time - summary to follow"
        try {
            Images.snapshot(img, now, req.file)
            Ntfy.sendFile(this, req.file, "Motion detected", msg, "rotating_light", priority = 5, deleteAfter = true)
        } catch (e: Exception) {
            Log.w(TAG, "snapshot failed", e)
            Ntfy.send(this, "Motion detected", msg, 5, "rotating_light")
        }
    }

    private fun onClipDone(file: File, track: ClipTrack, ev: VideoRecordEvent.Finalize) {
        val startMs = track.t0Wall
        val samples = track.samples.toList()
        val minFrac = prefs.triggerPct / 100f * 0.3f
        recording = null
        stopping = false
        val okErrors = setOf(
            VideoRecordEvent.Finalize.ERROR_NONE,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
        )
        if (ev.error in okErrors && file.length() > 0) {
            val secs = ev.recordingStats.recordedDurationNanos / 1_000_000_000
            val mb = "%.1f".format(file.length() / 1_048_576.0)
            val limit = prefs.attachLimitBytes
            if (prefs.sendMode == "clip" && file.length() <= limit) {
                Ntfy.sendFile(this, file, "Motion clip", "${file.name} (${secs}s, $mb MB)", "movie_camera")
            } else {
                // Contact sheet: built off the main thread (decoding 9 frames takes a moment).
                val app = applicationContext
                Thread {
                    val sheet = Images.contactSheet(
                        file, startMs, File(app.cacheDir, "${file.nameWithoutExtension}_sheet.jpg"), limit, samples, minFrac,
                    )
                    if (sheet != null) {
                        Ntfy.sendFile(app, sheet, "Motion summary", "${secs}s clip saved on phone: ${file.name}", "movie_camera", deleteAfter = true)
                    } else {
                        Ntfy.send(app, "Motion summary", "${secs}s clip saved on phone: ${file.name} (summary image failed)", 4, "movie_camera")
                    }
                }.start()
            }
        } else {
            Log.w(TAG, "Recording failed: error=${ev.error} ${ev.cause}")
            if (file.length() == 0L) file.delete()
        }
        if (started && CamStore.state.value.mode == Mode.Recording) {
            CamStore.update { it.copy(mode = Mode.Armed, recordingSince = 0, recordingFile = null) }
            updateNotif()
        }
        val keepMs = prefs.keepDays * 24L * 3600 * 1000
        val maxBytes = prefs.storageGb * 1024L * 1024 * 1024
        Thread { prune(keepMs, maxBytes) }.start()
    }

    /** Delete clips older than keepMs, then the oldest until under maxBytes. */
    private fun prune(keepMs: Long, maxBytes: Long) {
        val files = clipDir(this).listFiles { f -> f.name.endsWith(".mp4") }?.sortedBy { it.lastModified() } ?: return
        val cutoff = System.currentTimeMillis() - keepMs
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (f.lastModified() < cutoff || total > maxBytes) {
                total -= f.length()
                f.delete()
            }
        }
    }

    private fun updateNotif() {
        val text = when (CamStore.state.value.mode) {
            Mode.Arming -> "Arming"
            Mode.Armed -> "Armed - watching"
            Mode.Recording -> "Recording"
            Mode.Stopped -> "Stopped"
        }
        if (text != notifText) {
            notifText = text
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text))
        }
    }

    private fun buildNotif(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("MotionCam")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }
}
