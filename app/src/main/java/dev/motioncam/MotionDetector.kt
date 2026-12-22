package dev.motioncam

import androidx.camera.core.ImageProxy
import kotlin.math.abs

/**
 * Cheap frame-difference motion detector.
 * Averages the brightness (Y plane) into a coarse grid and compares it with the previous frame.
 * Returns the fraction (0..1) of grid cells whose brightness changed noticeably.
 */
class MotionDetector(
    private val gridW: Int = 32,
    private val gridH: Int = 24,
    private val cellThreshold: Int = 18, // 0..255 change in a cell's average brightness
) {
    private var prev: IntArray? = null

    fun reset() { prev = null }

    fun process(img: ImageProxy): Float {
        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixStride = plane.pixelStride
        val cw = img.width / gridW
        val ch = img.height / gridH
        val step = maxOf(1, minOf(cw, ch) / 4) // sample ~16 pixels per cell
        val cur = IntArray(gridW * gridH)

        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                var sum = 0
                var n = 0
                var y = gy * ch
                val yEnd = y + ch
                while (y < yEnd) {
                    var x = gx * cw
                    val xEnd = x + cw
                    val row = y * rowStride
                    while (x < xEnd) {
                        sum += buf.get(row + x * pixStride).toInt() and 0xFF
                        n++
                        x += step
                    }
                    y += step
                }
                cur[gy * gridW + gx] = if (n > 0) sum / n else 0
            }
        }

        val p = prev
        prev = cur
        if (p == null) return 0f
        var changed = 0
        for (i in cur.indices) if (abs(cur[i] - p[i]) > cellThreshold) changed++
        return changed.toFloat() / cur.size
    }
}
