package dev.motioncam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.YuvImage
import android.media.MediaMetadataRetriever
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Builds the images sent to ntfy: a snapshot at trigger time and a contact sheet per clip. */
object Images {

    private val stampFmt get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val timeFmt get() = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Converts a YUV_420_888 camera frame to an upright JPEG with a timestamp. Call before img.close(). */
    fun snapshot(img: ImageProxy, takenAt: Long, out: File) {
        val w = img.width
        val h = img.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val yP = img.planes[0]
        val uP = img.planes[1]
        val vP = img.planes[2]
        val yb = yP.buffer
        var pos = 0
        for (row in 0 until h) {
            val base = row * yP.rowStride
            for (col in 0 until w) nv21[pos++] = yb.get(base + col * yP.pixelStride)
        }
        val ub = uP.buffer
        val vb = vP.buffer
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[pos++] = vb.get(row * vP.rowStride + col * vP.pixelStride)
                nv21[pos++] = ub.get(row * uP.rowStride + col * uP.pixelStride)
            }
        }
        val raw = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 90, raw)
        var bmp = BitmapFactory.decodeByteArray(raw.toByteArray(), 0, raw.size())
            .copy(Bitmap.Config.ARGB_8888, true)
        val rot = img.imageInfo.rotationDegrees
        if (rot != 0) {
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        label(Canvas(bmp), stampFmt.format(Date(takenAt)), 8f, bmp.height - 8f, bmp.width / 28f)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp.recycle()
    }

    /**
     * A 3x3 grid of the clip's busiest moments (see [Moments.pick]), each labelled with its time and with
     * red boxes around what moved, plus a header line. About 1456x1136 (landscape) or 1096x1496 (portrait).
     * Re-encoded smaller until it fits [limitBytes]. Returns null if no frames could be read.
     */
    fun contactSheet(
        clip: File, startMs: Long, out: File, limitBytes: Long,
        samples: List<Moment> = emptyList(), minFrac: Float = 0.003f,
    ): File? {
        val r = MediaMetadataRetriever()
        val frames = ArrayList<Pair<Moment, Bitmap?>>()
        try {
            r.setDataSource(clip.path)
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            if (durMs <= 0) return null
            for (m in Moments.pick(samples, durMs, 9, minFrac)) {
                val bmp = runCatching {
                    r.getScaledFrameAtTime(m.tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 480, 480)
                }.getOrNull()
                frames += m to bmp
            }
            val first = frames.firstNotNullOfOrNull { it.second } ?: return null
            val portrait = first.height > first.width
            val cw = if (portrait) 360 else 480
            val ch = if (portrait) 480 else 360
            val gap = 4
            val header = 56
            val sheet = Bitmap.createBitmap(cw * 3 + gap * 4, header + ch * 3 + gap * 4, Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(Color.rgb(14, 17, 19))

            val title = "MotionCam  ·  ${stampFmt.format(Date(startMs))}  ·  ${durMs / 1000} s"
            val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(232, 236, 238); textSize = 28f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            c.drawText(title, gap + 12f, header / 2f + 10f, hp)

            val black = Paint().apply { color = Color.BLACK }
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 64, 64); style = Paint.Style.STROKE; strokeWidth = 3f
            }
            val filter = Paint(Paint.FILTER_BITMAP_FLAG)
            frames.forEachIndexed { i, (m, bmp) ->
                val x = gap + (i % 3) * (cw + gap)
                val y = header + gap + (i / 3) * (ch + gap)
                val cell = RectF(x.toFloat(), y.toFloat(), (x + cw).toFloat(), (y + ch).toFloat())
                c.drawRect(cell, black)
                if (bmp != null) {
                    val s = minOf(cw / bmp.width.toFloat(), ch / bmp.height.toFloat())
                    val dw = bmp.width * s
                    val dh = bmp.height * s
                    val dst = RectF(cell.centerX() - dw / 2, cell.centerY() - dh / 2, cell.centerX() + dw / 2, cell.centerY() + dh / 2)
                    c.drawBitmap(bmp, null, dst, filter)
                    val va = bmp.width.toFloat() / bmp.height
                    for (b in m.boxes) {
                        val v = Moments.toVideo(b, m.aspect, va) ?: continue
                        c.drawRect(
                            dst.left + v.l * dw, dst.top + v.t * dh, dst.left + v.r * dw, dst.top + v.b * dh, boxPaint,
                        )
                    }
                }
                label(c, timeFmt.format(Date(startMs + m.tMs)), cell.left + 6f, cell.bottom - 6f, 22f)
            }
            frames.forEach { it.second?.recycle() }

            // Fit under the attachment limit: lower quality first, then shrink.
            var img = sheet
            for (pass in 0 until 3) {
                for (q in intArrayOf(82, 70, 55, 40)) {
                    out.outputStream().use { img.compress(Bitmap.CompressFormat.JPEG, q, it) }
                    if (out.length() <= limitBytes) { if (img !== sheet) img.recycle(); sheet.recycle(); return out }
                }
                val smaller = Bitmap.createScaledBitmap(img, (img.width * 0.75f).toInt(), (img.height * 0.75f).toInt(), true)
                if (img !== sheet) img.recycle()
                img = smaller
            }
            if (img !== sheet) img.recycle()
            sheet.recycle()
            return out.takeIf { it.length() <= limitBytes }
        } catch (e: Exception) {
            android.util.Log.w("Images", "contact sheet failed", e)
            return null
        } finally {
            r.release()
        }
    }

    /** White text on a dark box, anchored at its bottom-left corner. */
    private fun label(c: Canvas, text: String, x: Float, bottom: Float, size: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = size.coerceAtLeast(14f); typeface = Typeface.MONOSPACE
        }
        val pad = p.textSize * 0.3f
        val w = p.measureText(text)
        val bg = Paint().apply { color = Color.argb(170, 0, 0, 0) }
        c.drawRect(x, bottom - p.textSize - pad * 2, x + w + pad * 2, bottom, bg)
        c.drawText(text, x + pad, bottom - pad - p.descent() / 2, p)
    }
}
