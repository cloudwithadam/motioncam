package dev.motioncam

import androidx.camera.core.ImageProxy
import kotlin.math.abs

/** A rectangle in normalized (0..1) picture coordinates. */
data class Box(val l: Float, val t: Float, val r: Float, val b: Float)

/**
 * One motion check: the fraction (0..1) of grid cells that changed, and where.
 * [boxes] are in the upright picture (rotation applied), largest area of change first.
 * [aspect] is the upright analysis picture's width / height, needed to map boxes onto video frames.
 */
class Motion(val frac: Float, val boxes: List<Box>, val aspect: Float)

/**
 * Cheap frame-difference motion detector.
 * Averages the brightness (Y plane) into a coarse grid and compares it with the previous frame.
 */
class MotionDetector(
    private val gridW: Int = 32,
    private val gridH: Int = 24,
    private val cellThreshold: Int = 18, // 0..255 change in a cell's average brightness
) {
    companion object {
        const val MIN_BOX_CELLS = 2 // lone changed cells are usually noise
        const val MAX_BOXES = 3

        /** Maps a box in the sensor picture to the upright picture, for a clockwise rotation of [deg]. */
        fun rotate(b: Box, deg: Int): Box {
            fun pt(x: Float, y: Float): Pair<Float, Float> = when (deg) {
                90 -> (1 - y) to x
                180 -> (1 - x) to (1 - y)
                270 -> y to (1 - x)
                else -> x to y
            }
            val (x0, y0) = pt(b.l, b.t)
            val (x1, y1) = pt(b.r, b.b)
            return Box(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
        }
    }

    private var prev: IntArray? = null

    fun reset() { prev = null }

    fun process(img: ImageProxy): Motion {
        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixStride = plane.pixelStride
        val cw = img.width / gridW
        val ch = img.height / gridH
        val step = maxOf(1, minOf(cw, ch) / 4) // sample ~16 pixels per cell
        val cur = IntArray(gridW * gridH)
        val rot = img.imageInfo.rotationDegrees
        val aspect = if (rot == 90 || rot == 270) img.height.toFloat() / img.width else img.width.toFloat() / img.height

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
        if (p == null) return Motion(0f, emptyList(), aspect)
        val mask = BooleanArray(cur.size) { abs(cur[it] - p[it]) > cellThreshold }
        val changed = mask.count { it }
        val boxes = if (changed > 0) boxes(mask).map { rotate(it, rot) } else emptyList()
        return Motion(changed.toFloat() / cur.size, boxes, aspect)
    }

    /** Bounding boxes of the largest clusters of changed cells (8-connected), in sensor coordinates. */
    private fun boxes(mask: BooleanArray): List<Box> {
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val found = ArrayList<Pair<Int, Box>>()
        for (i in mask.indices) {
            if (!mask[i] || seen[i]) continue
            var sp = 0
            stack[sp++] = i
            seen[i] = true
            var n = 0
            var x0 = gridW; var y0 = gridH; var x1 = -1; var y1 = -1
            while (sp > 0) {
                val c = stack[--sp]
                n++
                val cx = c % gridW
                val cy = c / gridW
                if (cx < x0) x0 = cx; if (cx > x1) x1 = cx
                if (cy < y0) y0 = cy; if (cy > y1) y1 = cy
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx !in 0 until gridW || ny !in 0 until gridH) continue
                    val j = ny * gridW + nx
                    if (mask[j] && !seen[j]) { seen[j] = true; stack[sp++] = j }
                }
            }
            if (n >= MIN_BOX_CELLS) {
                found += n to Box(
                    x0.toFloat() / gridW, y0.toFloat() / gridH,
                    (x1 + 1).toFloat() / gridW, (y1 + 1).toFloat() / gridH,
                )
            }
        }
        return found.sortedByDescending { it.first }.take(MAX_BOXES).map { it.second }
    }
}
