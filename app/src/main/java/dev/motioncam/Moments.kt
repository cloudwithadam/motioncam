package dev.motioncam

/** A motion check during a recording. [tMs] is the time into the video. */
data class Moment(val tMs: Long, val frac: Float, val boxes: List<Box>, val aspect: Float)

/** Chooses which frames of a clip go into the summary image. */
object Moments {

    /**
     * Picks [n] moments of [durMs] video, in time order:
     * 1. the busiest moments, spaced apart so one burst doesn't take every slot;
     * 2. then the busiest remaining ones regardless of spacing (short events);
     * 3. then even fill-ins around the motion (or across the clip if there was none), without boxes.
     * The quiet tail after motion stops is only used when nothing else is left.
     */
    fun pick(samples: List<Moment>, durMs: Long, n: Int = 9, minFrac: Float = 0.003f): List<Moment> {
        if (durMs <= 0 || n <= 0) return emptyList()
        val active = samples.filter { it.tMs in 0..durMs && it.frac >= minFrac }
        val picked = ArrayList<Moment>()

        if (active.isNotEmpty()) {
            val first = active.minOf { it.tMs }
            val last = active.maxOf { it.tMs }
            val gap = maxOf(500L, (last - first) / (2L * n))
            val byFrac = active.sortedByDescending { it.frac }
            for (m in byFrac) {
                if (picked.size >= n) break
                if (picked.all { kotlin.math.abs(it.tMs - m.tMs) >= gap }) picked += m
            }
            for (m in byFrac) {
                if (picked.size >= n) break
                if (m !in picked) picked += m
            }
        }

        // Fill-ins: spread over the motion (plus a little either side), else the whole clip.
        if (picked.size < n) {
            val (from, to) = if (active.isEmpty()) 0L to durMs else {
                maxOf(0L, active.minOf { it.tMs } - 1000) to minOf(durMs, active.maxOf { it.tMs } + 2000)
            }
            val slots = n - picked.size
            var tries = 0
            var k = slots
            while (picked.size < n && tries < 4) {
                for (i in 0 until k) {
                    if (picked.size >= n) break
                    val t = from + (to - from) * (2 * i + 1) / (2L * k)
                    if (picked.none { kotlin.math.abs(it.tMs - t) < 150 }) picked += Moment(t, 0f, emptyList(), 1f)
                }
                k *= 2
                tries++
            }
        }
        return picked.sortedBy { it.tMs }
    }

    /**
     * Maps a box from the analysis picture onto a video frame of aspect [videoAspect] (width / height).
     * The two streams share the sensor's centre but are cropped to different shapes. Null if it falls outside.
     */
    fun toVideo(b: Box, analysisAspect: Float, videoAspect: Float): Box? {
        var (l, t, r, bt) = b
        if (videoAspect > analysisAspect) {
            val h = analysisAspect / videoAspect // video shows this middle band of the analysis height
            val off = (1 - h) / 2
            t = (t - off) / h; bt = (bt - off) / h
        } else if (videoAspect < analysisAspect) {
            val w = videoAspect / analysisAspect
            val off = (1 - w) / 2
            l = (l - off) / w; r = (r - off) / w
        }
        l = l.coerceIn(0f, 1f); r = r.coerceIn(0f, 1f); t = t.coerceIn(0f, 1f); bt = bt.coerceIn(0f, 1f)
        return if (r - l < 0.01f || bt - t < 0.01f) null else Box(l, t, r, bt)
    }
}
