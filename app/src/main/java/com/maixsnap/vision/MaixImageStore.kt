package com.maixsnap.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native Android Bitmap-backed Image store for MaixPy's `maix.image.Image`.
 * Keeps pixel buffers in native memory and exposes integer handles to embedded Python,
 * avoiding costly byte-copy overhead between Camera2, Drawing, Classical CV, NPU, and Display.
 */
object MaixImageStore {

    // Matches MaixPy image.Format enum values
    const val FMT_RGB888 = 0
    const val FMT_BGR888 = 1
    const val FMT_RGBA8888 = 2
    const val FMT_BGRA8888 = 3
    const val FMT_GRAYSCALE = 4
    const val FMT_JPEG = 5

    // Matches MaixPy image.Fit enum values
    const val FIT_FILL = 0
    const val FIT_CONTAIN = 1
    const val FIT_COVER = 2

    data class ManagedImage(
        val id: Int,
        @Volatile var bitmap: Bitmap,
        @Volatile var format: Int = FMT_RGB888,
        @Volatile var lastAccessMs: Long = System.currentTimeMillis()
    )

    data class BlobResult(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val cx: Int,
        val cy: Int,
        val pixels: Int,
        val area: Int,
        val code: Int
    )

    data class CodeResult(
        val payload: String,
        val format: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val corners: List<Pair<Int, Int>>
    )

    data class LineResult(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val length: Int,
        val theta: Int
    )

    data class StatsResult(
        val lMean: Int, val lMin: Int, val lMax: Int, val lStdev: Int,
        val aMean: Int, val aMin: Int, val aMax: Int, val aStdev: Int,
        val bMean: Int, val bMin: Int, val bMax: Int, val bStdev: Int,
        val rMean: Int, val gMean: Int, val bRgbMean: Int
    )

    private const val MAX_IMAGES = 128
    private val nextId = AtomicInteger(1)
    private val images = ConcurrentHashMap<Int, ManagedImage>()

    private fun register(bitmap: Bitmap, format: Int = FMT_RGB888): Int {
        evictIfNeeded()
        val id = nextId.getAndIncrement()
        images[id] = ManagedImage(id, bitmap, format)
        return id
    }

    private fun evictIfNeeded() {
        if (images.size < MAX_IMAGES) return
        val oldest = images.values.sortedBy { it.lastAccessMs }.take(images.size - MAX_IMAGES + 16)
        for (entry in oldest) {
            images.remove(entry.id)
        }
    }

    fun get(id: Int): ManagedImage? {
        val m = images[id] ?: return null
        m.lastAccessMs = System.currentTimeMillis()
        return m
    }

    fun getBitmap(id: Int): Bitmap? = get(id)?.bitmap

    @JvmStatic
    fun wrapBitmap(bitmap: Bitmap, format: Int = FMT_RGB888): Int {
        val mutable = if (bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true)
        }
        return register(mutable, format)
    }

    @JvmStatic
    fun create(width: Int, height: Int, format: Int, r: Int, g: Int, b: Int, a: Int): Int {
        val w = max(1, width)
        val h = max(1, height)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (r != 0 || g != 0 || b != 0 || a != 255) {
            bmp.eraseColor(Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)))
        } else {
            bmp.eraseColor(Color.BLACK)
        }
        return register(bmp, format)
    }

    @JvmStatic
    fun cloneImage(id: Int): Int {
        val src = get(id) ?: return -1
        val copy = src.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        return register(copy, src.format)
    }

    @JvmStatic
    fun release(id: Int) {
        images.remove(id)
    }

    @JvmStatic
    fun releaseAll() {
        images.clear()
    }

    @JvmStatic
    fun width(id: Int): Int = get(id)?.bitmap?.width ?: 0

    @JvmStatic
    fun height(id: Int): Int = get(id)?.bitmap?.height ?: 0

    @JvmStatic
    fun format(id: Int): Int = get(id)?.format ?: FMT_RGB888

    @JvmStatic
    fun load(path: String): Int {
        val resolved = VirtualFs.resolvePath(path)
        val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmp = BitmapFactory.decodeFile(resolved.absolutePath, opts)
            ?: throw IllegalArgumentException("Failed to load image: $path (resolved: ${resolved.absolutePath})")
        return wrapBitmap(bmp, FMT_RGB888)
    }

    @JvmStatic
    fun save(id: Int, path: String, quality: Int): Boolean {
        val bmp = getBitmap(id) ?: return false
        val outFile = VirtualFs.resolvePath(path)
        outFile.parentFile?.mkdirs()
        val fmt = when {
            path.endsWith(".png", ignoreCase = true) -> Bitmap.CompressFormat.PNG
            path.endsWith(".webp", ignoreCase = true) -> Bitmap.CompressFormat.WEBP_LOSSY
            else -> Bitmap.CompressFormat.JPEG
        }
        FileOutputStream(outFile).use { fos ->
            return bmp.compress(fmt, quality.coerceIn(1, 100), fos)
        }
    }

    @JvmStatic
    fun toJpegBytes(id: Int, quality: Int): ByteArray {
        val bmp = getBitmap(id) ?: return ByteArray(0)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), baos)
        return baos.toByteArray()
    }

    @JvmStatic
    fun toBytes(id: Int): ByteArray {
        val m = get(id) ?: return ByteArray(0)
        val bmp = m.bitmap
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        return when (m.format) {
            FMT_GRAYSCALE -> {
                val out = ByteArray(w * h)
                for (i in pixels.indices) {
                    val c = pixels[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    out[i] = ((77 * r + 150 * g + 29 * b) shr 8).toByte()
                }
                out
            }
            FMT_BGR888 -> {
                val out = ByteArray(w * h * 3)
                var j = 0
                for (c in pixels) {
                    out[j++] = (c and 0xFF).toByte()
                    out[j++] = ((c shr 8) and 0xFF).toByte()
                    out[j++] = ((c shr 16) and 0xFF).toByte()
                }
                out
            }
            FMT_RGBA8888 -> {
                val out = ByteArray(w * h * 4)
                var j = 0
                for (c in pixels) {
                    out[j++] = ((c shr 16) and 0xFF).toByte()
                    out[j++] = ((c shr 8) and 0xFF).toByte()
                    out[j++] = (c and 0xFF).toByte()
                    out[j++] = ((c ushr 24) and 0xFF).toByte()
                }
                out
            }
            else -> {
                val out = ByteArray(w * h * 3)
                var j = 0
                for (c in pixels) {
                    out[j++] = ((c shr 16) and 0xFF).toByte()
                    out[j++] = ((c shr 8) and 0xFF).toByte()
                    out[j++] = (c and 0xFF).toByte()
                }
                out
            }
        }
    }

    @JvmStatic
    fun fromBytes(width: Int, height: Int, format: Int, data: ByteArray): Int {
        val w = max(1, width)
        val h = max(1, height)
        if (format == FMT_JPEG) {
            val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size, opts)
                ?: throw IllegalArgumentException("Invalid JPEG data")
            return wrapBitmap(bmp, FMT_RGB888)
        }
        val pixels = IntArray(w * h)
        when (format) {
            FMT_GRAYSCALE -> {
                val n = min(pixels.size, data.size)
                for (i in 0 until n) {
                    val v = data[i].toInt() and 0xFF
                    pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
            FMT_BGR888 -> {
                val n = min(pixels.size, data.size / 3)
                var j = 0
                for (i in 0 until n) {
                    val b = data[j++].toInt() and 0xFF
                    val g = data[j++].toInt() and 0xFF
                    val r = data[j++].toInt() and 0xFF
                    pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            FMT_RGBA8888 -> {
                val n = min(pixels.size, data.size / 4)
                var j = 0
                for (i in 0 until n) {
                    val r = data[j++].toInt() and 0xFF
                    val g = data[j++].toInt() and 0xFF
                    val b = data[j++].toInt() and 0xFF
                    val a = data[j++].toInt() and 0xFF
                    pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            else -> {
                val n = min(pixels.size, data.size / 3)
                var j = 0
                for (i in 0 until n) {
                    val r = data[j++].toInt() and 0xFF
                    val g = data[j++].toInt() and 0xFF
                    val b = data[j++].toInt() and 0xFF
                    pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return register(bmp, format)
    }

    // ---- Drawing primitives ----

    private fun makePaint(r: Int, g: Int, b: Int, a: Int, thickness: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        if (thickness < 0) {
            style = Paint.Style.FILL
        } else {
            style = Paint.Style.STROKE
            strokeWidth = max(1, thickness).toFloat()
        }
    }

    @JvmStatic
    fun drawRect(id: Int, x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, thickness)
        canvas.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), paint)
    }

    @JvmStatic
    fun drawLine(id: Int, x1: Int, y1: Int, x2: Int, y2: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, max(1, thickness))
        canvas.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), paint)
    }

    @JvmStatic
    fun drawCircle(id: Int, x: Int, y: Int, radius: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, thickness)
        canvas.drawCircle(x.toFloat(), y.toFloat(), radius.toFloat(), paint)
    }

    @JvmStatic
    fun drawEllipse(id: Int, x: Int, y: Int, rx: Int, ry: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, thickness)
        canvas.drawOval(RectF((x - rx).toFloat(), (y - ry).toFloat(), (x + rx).toFloat(), (y + ry).toFloat()), paint)
    }

    @JvmStatic
    fun drawCross(id: Int, x: Int, y: Int, size: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, max(1, thickness))
        canvas.drawLine((x - size).toFloat(), y.toFloat(), (x + size).toFloat(), y.toFloat(), paint)
        canvas.drawLine(x.toFloat(), (y - size).toFloat(), x.toFloat(), (y + size).toFloat(), paint)
    }

    @JvmStatic
    fun drawArrow(id: Int, x1: Int, y1: Int, x2: Int, y2: Int, r: Int, g: Int, b: Int, a: Int, thickness: Int) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = makePaint(r, g, b, a, max(1, thickness))
        canvas.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), paint)
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val headLen = max(8.0, thickness * 4.0)
        val a1 = angle - Math.PI / 6.0
        val a2 = angle + Math.PI / 6.0
        canvas.drawLine(x2.toFloat(), y2.toFloat(), (x2 - headLen * cos(a1)).toFloat(), (y2 - headLen * sin(a1)).toFloat(), paint)
        canvas.drawLine(x2.toFloat(), y2.toFloat(), (x2 - headLen * cos(a2)).toFloat(), (y2 - headLen * sin(a2)).toFloat(), paint)
    }

    @JvmStatic
    fun drawString(
        id: Int,
        x: Int,
        y: Int,
        text: String,
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        scale: Float,
        thickness: Int
    ) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
            textSize = (18f * max(0.3f, scale))
            typeface = Typeface.MONOSPACE
            isFakeBoldText = thickness > 1
            style = Paint.Style.FILL
            setShadowLayer(2f, 1f, 1f, Color.argb(180, 0, 0, 0))
        }
        val fm = paint.fontMetrics
        val lineHeight = fm.descent - fm.ascent
        var curY = y.toFloat() - fm.ascent
        for (line in text.split('\n')) {
            canvas.drawText(line, x.toFloat(), curY, paint)
            curY += lineHeight
        }
    }

    @JvmStatic
    fun stringSize(text: String, scale: Float): IntArray {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 18f * max(0.3f, scale)
            typeface = Typeface.MONOSPACE
        }
        val lines = text.split('\n')
        var maxW = 0f
        for (line in lines) {
            maxW = max(maxW, paint.measureText(line))
        }
        val fm = paint.fontMetrics
        val totalH = (fm.descent - fm.ascent) * max(1, lines.size)
        return intArrayOf(maxW.roundToInt(), totalH.roundToInt())
    }

    @JvmStatic
    fun drawImage(dstId: Int, x: Int, y: Int, srcId: Int) {
        val dst = getBitmap(dstId) ?: return
        val src = getBitmap(srcId) ?: return
        Canvas(dst).drawBitmap(src, x.toFloat(), y.toFloat(), null)
    }

    @JvmStatic
    fun drawKeypoints(
        id: Int,
        points: IntArray,
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        radius: Int,
        thickness: Int
    ) {
        val bmp = getBitmap(id) ?: return
        val canvas = Canvas(bmp)
        val dotPaint = makePaint(r, g, b, a, -1)
        val rad = max(2, radius).toFloat()
        var i = 0
        while (i + 1 < points.size) {
            val px = points[i]
            val py = points[i + 1]
            if (px >= 0 && py >= 0) {
                canvas.drawCircle(px.toFloat(), py.toFloat(), rad, dotPaint)
            }
            i += 2
        }
        // Standard COCO-17 skeleton connections when 17 keypoints are provided
        if (points.size == 34) {
            val skeleton = arrayOf(
                0 to 1, 0 to 2, 1 to 3, 2 to 4,
                5 to 6, 5 to 7, 7 to 9, 6 to 8, 8 to 10,
                5 to 11, 6 to 12, 11 to 12,
                11 to 13, 13 to 15, 12 to 14, 14 to 16
            )
            val linePaint = makePaint(r, g, b, a, max(1, thickness))
            for ((p1, p2) in skeleton) {
                val x1 = points[p1 * 2]
                val y1 = points[p1 * 2 + 1]
                val x2 = points[p2 * 2]
                val y2 = points[p2 * 2 + 1]
                if (x1 > 0 && y1 > 0 && x2 > 0 && y2 > 0) {
                    canvas.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), linePaint)
                }
            }
        }
    }

    // ---- Geometric & Pixel Operations ----

    @JvmStatic
    fun resize(id: Int, width: Int, height: Int, fit: Int): Int {
        val src = get(id) ?: return -1
        val bmp = src.bitmap
        val dstW = max(1, width)
        val dstH = max(1, height)
        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        when (fit) {
            FIT_CONTAIN -> {
                val scale = min(dstW.toFloat() / bmp.width, dstH.toFloat() / bmp.height)
                val nw = bmp.width * scale
                val nh = bmp.height * scale
                val left = (dstW - nw) / 2f
                val top = (dstH - nh) / 2f
                canvas.drawBitmap(bmp, null, RectF(left, top, left + nw, top + nh), paint)
            }
            FIT_COVER -> {
                val scale = max(dstW.toFloat() / bmp.width, dstH.toFloat() / bmp.height)
                val nw = bmp.width * scale
                val nh = bmp.height * scale
                val left = (dstW - nw) / 2f
                val top = (dstH - nh) / 2f
                canvas.drawBitmap(bmp, null, RectF(left, top, left + nw, top + nh), paint)
            }
            else -> {
                canvas.drawBitmap(bmp, null, Rect(0, 0, dstW, dstH), paint)
            }
        }
        return register(out, src.format)
    }

    @JvmStatic
    fun crop(id: Int, x: Int, y: Int, w: Int, h: Int): Int {
        val src = get(id) ?: return -1
        val bmp = src.bitmap
        val cx = x.coerceIn(0, bmp.width - 1)
        val cy = y.coerceIn(0, bmp.height - 1)
        val cw = w.coerceIn(1, bmp.width - cx)
        val ch = h.coerceIn(1, bmp.height - cy)
        val cropped = Bitmap.createBitmap(bmp, cx, cy, cw, ch).copy(Bitmap.Config.ARGB_8888, true)
        return register(cropped, src.format)
    }

    @JvmStatic
    fun rotate(id: Int, angle: Float): Int {
        val src = get(id) ?: return -1
        val m = Matrix().apply { postRotate(angle) }
        val rotated = Bitmap.createBitmap(src.bitmap, 0, 0, src.bitmap.width, src.bitmap.height, m, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        return register(rotated, src.format)
    }

    @JvmStatic
    fun flip(id: Int, horizontal: Boolean, vertical: Boolean): Int {
        val src = get(id) ?: return -1
        val sx = if (horizontal) -1f else 1f
        val sy = if (vertical) -1f else 1f
        val m = Matrix().apply { postScale(sx, sy, src.bitmap.width / 2f, src.bitmap.height / 2f) }
        val flipped = Bitmap.createBitmap(src.bitmap, 0, 0, src.bitmap.width, src.bitmap.height, m, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        return register(flipped, src.format)
    }

    @JvmStatic
    fun toFormat(id: Int, targetFormat: Int): Int {
        val src = get(id) ?: return -1
        val copy = src.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        if (targetFormat == FMT_GRAYSCALE) {
            val canvas = Canvas(copy)
            val paint = Paint().apply {
                colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
            }
            canvas.drawBitmap(src.bitmap, 0f, 0f, paint)
        }
        return register(copy, targetFormat)
    }

    @JvmStatic
    fun getPixel(id: Int, x: Int, y: Int): IntArray {
        val bmp = getBitmap(id) ?: return intArrayOf(0, 0, 0)
        if (x < 0 || y < 0 || x >= bmp.width || y >= bmp.height) return intArrayOf(0, 0, 0)
        val c = bmp.getPixel(x, y)
        return intArrayOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
    }

    @JvmStatic
    fun setPixel(id: Int, x: Int, y: Int, r: Int, g: Int, b: Int) {
        val bmp = getBitmap(id) ?: return
        if (x < 0 || y < 0 || x >= bmp.width || y >= bmp.height) return
        bmp.setPixel(x, y, Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)))
    }

    @JvmStatic
    fun invert(id: Int) {
        val bmp = getBitmap(id) ?: return
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = c and (0xFF shl 24)
            val r = 255 - ((c shr 16) and 0xFF)
            val g = 255 - ((c shr 8) and 0xFF)
            val b = 255 - (c and 0xFF)
            pixels[i] = a or (r shl 16) or (g shl 8) or b
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    @JvmStatic
    fun findEdges(id: Int, thresholdLow: Int, thresholdHigh: Int) {
        val bmp = getBitmap(id) ?: return
        val w = bmp.width
        val h = bmp.height
        val src = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        val gray = IntArray(w * h)
        for (i in src.indices) {
            val c = src[i]
            gray[i] = (77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8
        }
        val out = IntArray(w * h) { Color.BLACK }
        val th = max(1, thresholdLow)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val gx = -gray[row - w + x - 1] + gray[row - w + x + 1] -
                    2 * gray[row + x - 1] + 2 * gray[row + x + 1] -
                    gray[row + w + x - 1] + gray[row + w + x + 1]
                val gy = -gray[row - w + x - 1] - 2 * gray[row - w + x] - gray[row - w + x + 1] +
                    gray[row + w + x - 1] + 2 * gray[row + w + x] + gray[row + w + x + 1]
                val mag = abs(gx) + abs(gy)
                val v = if (mag >= thresholdHigh) 255 else if (mag >= th) (mag * 255 / max(1, thresholdHigh)).coerceIn(0, 255) else 0
                out[row + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(out, 0, w, 0, 0, w, h)
    }

    // ---- Classical CV: LAB Color Blob Detection (MaixPy / OpenMV compatible) ----

    private fun rgbToLab(r: Int, g: Int, b: Int, outLab: IntArray) {
        var rf = r / 255.0
        var gf = g / 255.0
        var bf = b / 255.0
        rf = if (rf > 0.04045) ((rf + 0.055) / 1.055).pow(2.4) else rf / 12.92
        gf = if (gf > 0.04045) ((gf + 0.055) / 1.055).pow(2.4) else gf / 12.92
        bf = if (bf > 0.04045) ((bf + 0.055) / 1.055).pow(2.4) else bf / 12.92

        val x = (rf * 0.4124564 + gf * 0.3575761 + bf * 0.1804375) / 0.95047
        val y = (rf * 0.2126729 + gf * 0.7151522 + bf * 0.0721750)
        val z = (rf * 0.0193339 + gf * 0.1191920 + bf * 0.9503041) / 1.08883

        val fx = if (x > 0.008856) cbrt(x) else 7.787 * x + 16.0 / 116.0
        val fy = if (y > 0.008856) cbrt(y) else 7.787 * y + 16.0 / 116.0
        val fz = if (z > 0.008856) cbrt(z) else 7.787 * z + 16.0 / 116.0

        outLab[0] = (116.0 * fy - 16.0).roundToInt().coerceIn(0, 100)
        outLab[1] = (500.0 * (fx - fy)).roundToInt().coerceIn(-128, 127)
        outLab[2] = (200.0 * (fy - fz)).roundToInt().coerceIn(-128, 127)
    }

    /**
     * thresholdsFlat: array of 6*N ints: [lMin, lMax, aMin, aMax, bMin, bMax, ...]
     * Returns flat int array of 9 ints per blob: [x, y, w, h, cx, cy, pixels, area, code]
     */
    @JvmStatic
    fun findBlobs(
        id: Int,
        thresholdsFlat: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        xStride: Int,
        yStride: Int,
        areaThreshold: Int,
        pixelsThreshold: Int,
        merge: Boolean,
        margin: Int
    ): IntArray {
        val bmp = getBitmap(id) ?: return IntArray(0)
        val numTh = thresholdsFlat.size / 6
        if (numTh <= 0) return IntArray(0)

        val rx = roiX.coerceIn(0, bmp.width - 1)
        val ry = roiY.coerceIn(0, bmp.height - 1)
        val rw = (if (roiW <= 0) bmp.width - rx else roiW).coerceIn(1, bmp.width - rx)
        val rh = (if (roiH <= 0) bmp.height - ry else roiH).coerceIn(1, bmp.height - ry)
        val xs = max(1, xStride)
        val ys = max(1, yStride)

        val gw = (rw + xs - 1) / xs
        val gh = (rh + ys - 1) / ys
        val pixels = IntArray(rw * rh)
        bmp.getPixels(pixels, 0, rw, rx, ry, rw, rh)

        val mask = IntArray(gw * gh)
        val lab = IntArray(3)
        for (gy in 0 until gh) {
            val py = gy * ys
            val rowOff = py * rw
            for (gx in 0 until gw) {
                val px = gx * xs
                val c = pixels[rowOff + px]
                rgbToLab((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF, lab)
                var code = 0
                for (t in 0 until numTh) {
                    val base = t * 6
                    if (lab[0] in thresholdsFlat[base]..thresholdsFlat[base + 1] &&
                        lab[1] in thresholdsFlat[base + 2]..thresholdsFlat[base + 3] &&
                        lab[2] in thresholdsFlat[base + 4]..thresholdsFlat[base + 5]
                    ) {
                        code = code or (1 shl t)
                    }
                }
                mask[gy * gw + gx] = code
            }
        }

        // BFS connected components
        val visited = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        val blobs = mutableListOf<BlobResult>()
        val strideArea = xs * ys

        for (idx in mask.indices) {
            val code = mask[idx]
            if (code == 0 || visited[idx]) continue
            var head = 0
            var tail = 0
            queue[tail++] = idx
            visited[idx] = true

            var minX = gw
            var maxX = 0
            var minY = gh
            var maxY = 0
            var sumX = 0L
            var sumY = 0L
            var count = 0
            var mergedCode = code

            while (head < tail) {
                val cur = queue[head++]
                val cy = cur / gw
                val cx = cur % gw
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                sumX += cx
                sumY += cy
                count++
                mergedCode = mergedCode or mask[cur]

                val neighbors = intArrayOf(cur - 1, cur + 1, cur - gw, cur + gw)
                for (nb in neighbors) {
                    if (nb < 0 || nb >= mask.size || visited[nb]) continue
                    val nbx = nb % gw
                    val nby = nb / gw
                    if (abs(nbx - cx) + abs(nby - cy) != 1) continue
                    if ((mask[nb] and code) != 0) {
                        visited[nb] = true
                        queue[tail++] = nb
                    }
                }
            }

            val bx = rx + minX * xs
            val by = ry + minY * ys
            val bw = max(xs, (maxX - minX + 1) * xs)
            val bh = max(ys, (maxY - minY + 1) * ys)
            val estPixels = count * strideArea
            val boxArea = bw * bh
            if (estPixels >= pixelsThreshold && boxArea >= areaThreshold) {
                val bcx = rx + ((sumX.toDouble() / count) * xs).roundToInt()
                val bcy = ry + ((sumY.toDouble() / count) * ys).roundToInt()
                blobs.add(BlobResult(bx, by, bw, bh, bcx, bcy, estPixels, boxArea, mergedCode))
            }
        }

        val finalBlobs = if (merge && blobs.size > 1) mergeBlobs(blobs, margin) else blobs
        val out = IntArray(finalBlobs.size * 9)
        for (i in finalBlobs.indices) {
            val b = finalBlobs[i]
            val o = i * 9
            out[o] = b.x
            out[o + 1] = b.y
            out[o + 2] = b.w
            out[o + 3] = b.h
            out[o + 4] = b.cx
            out[o + 5] = b.cy
            out[o + 6] = b.pixels
            out[o + 7] = b.area
            out[o + 8] = b.code
        }
        return out
    }

    private fun mergeBlobs(input: List<BlobResult>, margin: Int): List<BlobResult> {
        val list = input.toMutableList()
        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            outer@ for (i in 0 until list.size) {
                for (j in i + 1 until list.size) {
                    val a = list[i]
                    val b = list[j]
                    val overlapX = a.x - margin <= b.x + b.w && b.x - margin <= a.x + a.w
                    val overlapY = a.y - margin <= b.y + b.h && b.y - margin <= a.y + a.h
                    if (overlapX && overlapY) {
                        val nx = min(a.x, b.x)
                        val ny = min(a.y, b.y)
                        val nx2 = max(a.x + a.w, b.x + b.w)
                        val ny2 = max(a.y + a.h, b.y + b.h)
                        val nw = nx2 - nx
                        val nh = ny2 - ny
                        val totalPix = a.pixels + b.pixels
                        val ncx = (a.cx * a.pixels + b.cx * b.pixels) / max(1, totalPix)
                        val ncy = (a.cy * a.pixels + b.cy * b.pixels) / max(1, totalPix)
                        list[i] = BlobResult(nx, ny, nw, nh, ncx, ncy, totalPix, nw * nh, a.code or b.code)
                        list.removeAt(j)
                        mergedAny = true
                        break@outer
                    }
                }
            }
        }
        return list
    }

    @JvmStatic
    fun getStatistics(id: Int, roiX: Int, roiY: Int, roiW: Int, roiH: Int): IntArray {
        val bmp = getBitmap(id) ?: return IntArray(15)
        val rx = roiX.coerceIn(0, bmp.width - 1)
        val ry = roiY.coerceIn(0, bmp.height - 1)
        val rw = (if (roiW <= 0) bmp.width - rx else roiW).coerceIn(1, bmp.width - rx)
        val rh = (if (roiH <= 0) bmp.height - ry else roiH).coerceIn(1, bmp.height - ry)
        val pixels = IntArray(rw * rh)
        bmp.getPixels(pixels, 0, rw, rx, ry, rw, rh)

        val step = max(1, pixels.size / 16384)
        var lSum = 0.0; var aSum = 0.0; var bSum = 0.0
        var lSq = 0.0; var aSq = 0.0; var bSq = 0.0
        var rSum = 0L; var gSum = 0L; var bRgbSum = 0L
        var lMin = 100; var lMax = 0
        var aMin = 127; var aMax = -128
        var bMin = 127; var bMax = -128
        var count = 0
        val lab = IntArray(3)
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            rSum += r; gSum += g; bRgbSum += b
            rgbToLab(r, g, b, lab)
            val lv = lab[0]; val av = lab[1]; val bv = lab[2]
            lSum += lv; aSum += av; bSum += bv
            lSq += lv * lv; aSq += av * av; bSq += bv * bv
            if (lv < lMin) lMin = lv; if (lv > lMax) lMax = lv
            if (av < aMin) aMin = av; if (av > aMax) aMax = av
            if (bv < bMin) bMin = bv; if (bv > bMax) bMax = bv
            count++
            i += step
        }
        val n = max(1, count).toDouble()
        val lMean = lSum / n; val aMean = aSum / n; val bMean = bSum / n
        val lStd = sqrt(max(0.0, lSq / n - lMean * lMean)).roundToInt()
        val aStd = sqrt(max(0.0, aSq / n - aMean * aMean)).roundToInt()
        val bStd = sqrt(max(0.0, bSq / n - bMean * bMean)).roundToInt()
        return intArrayOf(
            lMean.roundToInt(), lMin, lMax, lStd,
            aMean.roundToInt(), aMin, aMax, aStd,
            bMean.roundToInt(), bMin, bMax, bStd,
            (rSum / max(1, count)).toInt(), (gSum / max(1, count)).toInt(), (bRgbSum / max(1, count)).toInt()
        )
    }

    // ---- QR Code & Barcode Detection (ZXing) ----

    @JvmStatic
    fun findQrCodes(id: Int): Array<String> {
        val bmp = getBitmap(id) ?: return emptyArray()
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val binBmp = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(DecodeHintType.TRY_HARDER to true)
            val results = try {
                QRCodeMultiReader().decodeMultiple(binBmp, hints)
            } catch (_: Exception) {
                val single = MultiFormatReader().apply {
                    setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
                }.decode(binBmp)
                arrayOf(single)
            }
            results.map { res -> formatCodeRecord(res) }.toTypedArray()
        } catch (_: Exception) {
            emptyArray()
        }
    }

    @JvmStatic
    fun findBarcodes(id: Int): Array<String> {
        val bmp = getBitmap(id) ?: return emptyArray()
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val binBmp = BinaryBitmap(HybridBinarizer(source))
            val reader = MultiFormatReader().apply {
                setHints(mapOf(DecodeHintType.TRY_HARDER to true))
            }
            val res = reader.decode(binBmp)
            arrayOf(formatCodeRecord(res))
        } catch (_: Exception) {
            emptyArray()
        }
    }

    private fun formatCodeRecord(res: com.google.zxing.Result): String {
        val pts = res.resultPoints ?: emptyArray()
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        val cornerList = mutableListOf<String>()
        for (p in pts) {
            if (p == null) continue
            val px = p.x.roundToInt()
            val py = p.y.roundToInt()
            if (px < minX) minX = px
            if (py < minY) minY = py
            if (px > maxX) maxX = px
            if (py > maxY) maxY = py
            cornerList.add("$px,$py")
        }
        if (minX == Int.MAX_VALUE) {
            minX = 0; minY = 0; maxX = 0; maxY = 0
        }
        val safeText = (res.text ?: "").replace("\t", " ").replace("\n", "\\n")
        return "$minX\t$minY\t${max(1, maxX - minX)}\t${max(1, maxY - minY)}\t${res.barcodeFormat.name}\t${cornerList.joinToString(";")}\t$safeText"
    }

    // ---- Fast Line Segment Detection ----

    @JvmStatic
    fun findLines(id: Int, threshold: Int): IntArray {
        val bmp = getBitmap(id) ?: return IntArray(0)
        // Downsample to max 160px wide for fast real-time Hough voting
        val scale = max(1, bmp.width / 160)
        val sw = max(8, bmp.width / scale)
        val sh = max(8, bmp.height / scale)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, false)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        val gray = IntArray(sw * sh)
        for (i in pixels.indices) {
            val c = pixels[i]
            gray[i] = (77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8
        }
        val edges = mutableListOf<Pair<Int, Int>>()
        for (y in 1 until sh - 1) {
            for (x in 1 until sw - 1) {
                val gx = abs(gray[y * sw + x + 1] - gray[y * sw + x - 1])
                val gy = abs(gray[(y + 1) * sw + x] - gray[(y - 1) * sw + x])
                if (gx + gy > 48) edges.add(x to y)
            }
        }
        if (edges.isEmpty()) return IntArray(0)

        val maxRho = hypot(sw.toDouble(), sh.toDouble()).roundToInt()
        val numTheta = 90 // 2-degree bins
        val acc = IntArray(numTheta * (2 * maxRho + 1))
        val cosT = DoubleArray(numTheta) { cos(Math.toRadians(it * 2.0)) }
        val sinT = DoubleArray(numTheta) { sin(Math.toRadians(it * 2.0)) }

        for ((x, y) in edges) {
            for (t in 0 until numTheta) {
                val r = (x * cosT[t] + y * sinT[t]).roundToInt() + maxRho
                if (r in 0..(2 * maxRho)) {
                    acc[t * (2 * maxRho + 1) + r]++
                }
            }
        }

        val minVotes = max(12, threshold / 40)
        val lines = mutableListOf<LineResult>()
        val stride = 2 * maxRho + 1
        for (t in 0 until numTheta) {
            for (r in 0 until stride) {
                val v = acc[t * stride + r]
                if (v < minVotes) continue
                val rho = (r - maxRho).toDouble()
                val ct = cosT[t]
                val st = sinT[t]
                val x0 = ct * rho
                val y0 = st * rho
                val x1 = ((x0 + 200 * (-st)) * scale).roundToInt().coerceIn(0, bmp.width - 1)
                val y1 = ((y0 + 200 * ct) * scale).roundToInt().coerceIn(0, bmp.height - 1)
                val x2 = ((x0 - 200 * (-st)) * scale).roundToInt().coerceIn(0, bmp.width - 1)
                val y2 = ((y0 - 200 * ct) * scale).roundToInt().coerceIn(0, bmp.height - 1)
                val len = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).roundToInt()
                lines.add(LineResult(x1, y1, x2, y2, len, t * 2))
                if (lines.size >= 16) break
            }
            if (lines.size >= 16) break
        }
        val out = IntArray(lines.size * 6)
        for (i in lines.indices) {
            val l = lines[i]
            val o = i * 6
            out[o] = l.x1; out[o + 1] = l.y1; out[o + 2] = l.x2; out[o + 3] = l.y2; out[o + 4] = l.length; out[o + 5] = l.theta
        }
        return out
    }
}

/**
 * Maps MaixCAM 2 virtual paths (`/root/models/...`, `/root/...`, `/maixapp/...`)
 * onto Android app-private storage so MaixCAM 2 scripts run unmodified.
 */
object VirtualFs {
    @Volatile
    lateinit var rootDir: File

    fun init(appFilesDir: File) {
        rootDir = File(appFilesDir, "maixroot").apply { mkdirs() }
        File(rootDir, "models").mkdirs()
        File(rootDir, "scripts").mkdirs()
        File(rootDir, "cache/qnn").mkdirs()
        File(rootDir, "data").mkdirs()
    }

    @JvmStatic
    fun modelsDir(): File = File(rootDir, "models").apply { mkdirs() }

    @JvmStatic
    fun scriptsDir(): File = File(rootDir, "scripts").apply { mkdirs() }

    @JvmStatic
    fun qnnCacheDir(): File = File(rootDir, "cache/qnn").apply { mkdirs() }

    @JvmStatic
    fun resolvePath(rawPath: String): File {
        val cleaned = rawPath.trim()
        if (cleaned.startsWith(rootDir.absolutePath)) {
            return File(cleaned)
        }
        return when {
            cleaned.startsWith("/root/models/") -> File(modelsDir(), cleaned.removePrefix("/root/models/"))
            cleaned == "/root/models" -> modelsDir()
            cleaned.startsWith("/root/") -> File(rootDir, cleaned.removePrefix("/root/"))
            cleaned == "/root" -> rootDir
            cleaned.startsWith("/maixapp/") -> File(rootDir, "maixapp/" + cleaned.removePrefix("/maixapp/"))
            cleaned.startsWith("/") -> {
                val direct = File(cleaned)
                if (direct.exists()) direct else File(rootDir, cleaned.removePrefix("/"))
            }
            else -> File(rootDir, cleaned)
        }
    }

    @JvmStatic
    fun resolvePathString(rawPath: String): String = resolvePath(rawPath).absolutePath
}
