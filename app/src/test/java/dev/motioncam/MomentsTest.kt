package dev.motioncam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentsTest {

    /** Samples every 250 ms over [durMs]; motion between [from] and [to] with the given level. */
    private fun samples(durMs: Long, from: Long, to: Long, level: (Long) -> Float = { 0.05f }) =
        (0..durMs step 250).map { t ->
            Moment(t, if (t in from..to) level(t) else 0f)
        }

    @Test fun shortEventFillsAllSlotsInsideMotionWindow() {
        // 2 s of motion at the start of a 12 s clip (10 s quiet tail).
        val picked = Moments.pick(samples(12_000, 0, 2_000), 12_000)
        assertEquals(9, picked.size)
        assertTrue(picked.all { it.tMs <= 4_000 }) // motion + at most 2 s of lead-out, never deep in the tail
        assertTrue(picked.count { it.frac > 0f } >= 7)
        assertEquals(picked.sortedBy { it.tMs }, picked)
    }

    @Test fun longEventSpreadsPicksAndPrefersPeaks() {
        // Motion through 40 s, with a strong burst at 20 s.
        val picked = Moments.pick(samples(45_000, 0, 40_000) { t -> if (t in 19_500..20_500) 0.4f else 0.02f }, 45_000)
        assertEquals(9, picked.size)
        assertTrue(picked.any { it.tMs in 19_500..20_500 })
        // Spaced: no two picks closer than the minimum gap.
        val gaps = picked.zipWithNext { a, b -> b.tMs - a.tMs }
        assertTrue(gaps.all { it >= 500 })
        // Not all bunched into the burst.
        assertTrue(picked.count { it.tMs in 19_000..21_000 } <= 2)
    }

    @Test fun noMotionFallsBackToEvenSpacing() {
        val picked = Moments.pick(samples(10_000, -1, -1), 10_000)
        assertEquals(9, picked.size)
        assertTrue(picked.first().tMs < 1_000 && picked.last().tMs > 9_000)
        assertTrue(picked.all { it.frac == 0f })
    }

    @Test fun ignoresNoiseBelowMinFrac() {
        val s = samples(10_000, 0, 10_000) { t -> if (t == 5_000L) 0.1f else 0.001f }
        val picked = Moments.pick(s, 10_000, minFrac = 0.01f)
        assertTrue(picked.any { it.tMs == 5_000L && it.frac > 0.01f })
        assertEquals(1, picked.count { it.frac >= 0.01f })
    }
}
