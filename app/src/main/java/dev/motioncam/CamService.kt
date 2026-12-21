package dev.motioncam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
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

        const val ARM_DELAY_MS = 30_000L        // time to leave the room after pressing Arm
        const val ANALYZE_EVERY_MS = 250L       // ~4 motion checks per second
        const val HITS_TO_TRIGGER = 2           // consecutive motion checks needed (~0.5 s)
        const val POST_MOTION_MS = 10_000L      // keep recording this long after motion stops
        const val CLIP_MAX_MS = 45_000L         // keeps each clip under the ntfy.sh 15 MB limit
        const val CLIP_MAX_BYTES = 14_000_000L
        const val VIDEO_BITRATE = 1_500_000     // ~11 MB per 60 s at 720p
        const val ALERT_COOLDOWN_MS = 60_000L   // at most one "motion detected" text per minute
        const val MAX_STORAGE_BYTES = 10L * 1024 * 1024 * 1024
        const val MAX_AGE_MS = 14L * 24 * 3600 * 1000

        @Volatile var status: String = "Stopped"
            private set
        @Volatile var running = false
            private set

        fun clipDir(ctx: Context): File =
            (ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "clips")).also { it.mkdirs() }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var analysisExec: ExecutorService
    private val detector = MotionDetector()
    private lateinit var prefs: Prefs

    private var started = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var stopping = false

    private var armAt = 0L
    private var lastFrame = 0L
    private var lastMotion = 0L
    private var lastAlert = 0L
    private var lastCamError = 0L
    private var hits = 0
    private var triggerFrac = 0.03f
    private var notifText = ""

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
            running = true
            acquireLocks()
            triggerFrac = prefs.triggerPct / 100f
            armAt = SystemClock.elapsedRealtime() + ARM_DELAY_MS
            setStatus("Arming in ${ARM_DELAY_MS / 1000}s")
            startCamera()
            Ntfy.send(this, "MotionCam arming", "Armed in ${ARM_DELAY_MS / 1000}s", 2, "lock")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        recording?.stop()
        recording = null
        analysisExec.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        status = "Stopped"
        if (started) Ntfy.send(this, "MotionCam disarmed", "Monitoring stopped", 2, "unlock")
        super.onDestroy()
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
                val rotation = if (prefs.landscape) Surface.ROTATION_90 else Surface.ROTATION_0

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExec) { img ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastFrame < ANALYZE_EVERY_MS) { img.close(); return@setAnalyzer }
                    lastFrame = now
                    val frac = try { detector.process(img) } finally { img.close() }
                    main.post { onFrame(frac, now) }
                }

                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                    .setTargetVideoEncodingBitRate(VIDEO_BITRATE)
                    .build()
                val vc = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()

                provider.unbindAll()
                val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis, vc)
                videoCapture = vc

                camera.cameraInfo.cameraState.observe(this) { st ->
                    val err = st.error ?: return@observe
                    val now = SystemClock.elapsedRealtime()
                    Log.w(TAG, "Camera error ${err.code}")
                    if (now - lastCamError > 10 * 60_000L) {
                        lastCamError = now
                        Ntfy.send(this, "MotionCam camera error", "Camera error code ${err.code} (CameraX will retry)", 4, "warning")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Camera setup failed", e)
                setStatus("Camera failed: ${e.message}")
                Ntfy.send(this, "MotionCam camera failed", e.toString(), 5, "rotating_light")
            }
        }, mainExecutor)
    }

    /** Runs on the main thread for every analysed frame. */
    private fun onFrame(frac: Float, now: Long) {
        if (!running) return
        if (now < armAt) {
            setStatus("Arming in ${(armAt - now) / 1000 + 1}s")
            return
        }
        hits = if (frac >= triggerFrac) hits + 1 else 0
        if (hits >= HITS_TO_TRIGGER) {
            lastMotion = now
            if (recording == null) startClip(now)
        }
        if (recording != null && !stopping && now - lastMotion > POST_MOTION_MS) {
            stopping = true
            recording?.stop()
        }
        if (recording == null) setStatus("Armed - watching")
    }

    private fun startClip(now: Long) {
        val vc = videoCapture ?: return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(clipDir(this), "clip_$stamp.mp4")
        val opts = FileOutputOptions.Builder(file)
            .setDurationLimitMillis(CLIP_MAX_MS)
            .setFileSizeLimit(CLIP_MAX_BYTES)
            .build()
        try {
            recording = vc.output.prepareRecording(this, opts).start(mainExecutor) { ev ->
                if (ev is VideoRecordEvent.Finalize) onClipDone(file, ev)
            }
            stopping = false
            setStatus("Recording ${file.name}")
        } catch (e: Exception) {
            Log.e(TAG, "start recording failed", e)
            recording = null
            return
        }
        if (now - lastAlert > ALERT_COOLDOWN_MS) {
            lastAlert = now
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            Ntfy.send(this, "Motion detected", "Motion at $time - clip to follow", 5, "rotating_light")
        }
    }

    private fun onClipDone(file: File, ev: VideoRecordEvent.Finalize) {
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
            Ntfy.sendFile(this, file, "Motion clip", "${file.name} (${secs}s, $mb MB)", "movie_camera")
        } else {
            Log.w(TAG, "Recording failed: error=${ev.error} ${ev.cause}")
            if (file.length() == 0L) file.delete()
        }
        if (running) setStatus("Armed - watching")
        Thread { prune() }.start()
    }

    /** Delete clips older than MAX_AGE_MS, then the oldest until under MAX_STORAGE_BYTES. */
    private fun prune() {
        val files = clipDir(this).listFiles { f -> f.name.endsWith(".mp4") }?.sortedBy { it.lastModified() } ?: return
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (f.lastModified() < cutoff || total > MAX_STORAGE_BYTES) {
                total -= f.length()
                f.delete()
            }
        }
    }

    private fun setStatus(s: String) {
        status = s
        // Only touch the notification when the coarse state changes, not every countdown tick.
        val coarse = s.substringBefore(" in ").substringBefore(" clip_")
        if (coarse != notifText) {
            notifText = coarse
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(coarse))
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
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }
}
