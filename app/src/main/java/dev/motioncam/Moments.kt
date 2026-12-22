package dev.motioncam

/** A motion check during a recording. [tMs] is the time into the video. */
data class Moment(val tMs: Long, val frac: Float)

/** Chooses which frames of a clip go into the summary image. */
object Moments {

    /**
     * Picks [n] moments of [durMs] video, in time order:
     * 1. the busiest moments, spaced apart so one burst doesn't take every slot;
     * 2. then the busiest remaining ones regardless of spacing (short events);
     * 3. then even fill-ins around the motion (or across the clip if there was none).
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
                    if (picked.none { kotlin.math.abs(it.tMs - t) < 150 }) picked += Moment(t, 0f)
                }
                k *= 2
                tries++
            }
        }
        return picked.sortedBy { it.tMs }
    }
}
