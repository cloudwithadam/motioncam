package dev.motioncam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentsTest {

    private val box = listOf(Box(0.4f, 0.4f, 0.6f, 0.6f))

    /** Samples every 250 ms over [durMs]; motion between [from] and [to] with the given level. */
    private fun samples(durMs: Long, from: Long, to: Long, level: (Long) -> Float = { 0.05f }) =
        (0..durMs step 250).map { t ->
            if (t in from..to) Moment(t, level(t), box, 4f / 3) else Moment(t, 0f, emptyList(), 4f / 3)
        }

    @Test fun shortEventFillsAllSlotsInsideMotionWindow() {
        // 2 s of motion at the start of a 12 s clip (10 s quiet tail).
        val picked = Moments.pick(samples(12_000, 0, 2_000), 12_000)
        assertEquals(9, picked.size)
        assertTrue(picked.all { it.tMs <= 4_000 }) // motion + at most 2 s of lead-out, never deep in the tail
        assertTrue(picked.count { it.boxes.isNotEmpty() } >= 7)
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
        assertTrue(picked.all { it.boxes.isEmpty() })
    }

    @Test fun ignoresNoiseBelowMinFrac() {
        val s = samples(10_000, 0, 10_000) { t -> if (t == 5_000L) 0.1f else 0.001f }
        val picked = Moments.pick(s, 10_000, minFrac = 0.01f)
        assertTrue(picked.any { it.tMs == 5_000L && it.boxes.isNotEmpty() })
        assertEquals(1, picked.count { it.boxes.isNotEmpty() })
    }

    @Test fun rotateMapsCornersClockwise() {
        val topLeft = Box(0f, 0f, 0.25f, 0.25f)
        assertEquals(Box(0.75f, 0f, 1f, 0.25f), MotionDetector.rotate(topLeft, 90))   // -> top right
        assertEquals(Box(0.75f, 0.75f, 1f, 1f), MotionDetector.rotate(topLeft, 180))  // -> bottom right
        assertEquals(Box(0f, 0.75f, 0.25f, 1f), MotionDetector.rotate(topLeft, 270))  // -> bottom left
        assertEquals(topLeft, MotionDetector.rotate(topLeft, 0))
    }

    @Test fun toVideoCropsToWiderVideo() {
        // 4:3 analysis, 16:9 video: the video shows the middle 75 % of the height.
        val b = Moments.toVideo(Box(0f, 0.125f, 1f, 0.875f), 4f / 3, 16f / 9)!!
        assertEquals(0f, b.t, 1e-4f); assertEquals(1f, b.b, 1e-4f)
        assertNull(Moments.toVideo(Box(0f, 0f, 1f, 0.1f), 4f / 3, 16f / 9)) // above the video's crop
        // Portrait: 3:4 analysis, 9:16 video -> video shows the middle 75 % of the width.
        val p = Moments.toVideo(Box(0.125f, 0f, 0.875f, 1f), 3f / 4, 9f / 16)!!
        assertEquals(0f, p.l, 1e-4f); assertEquals(1f, p.r, 1e-4f)
    }
}
