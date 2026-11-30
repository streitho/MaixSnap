package com.maixsnap.display

import android.graphics.Bitmap
import com.maixsnap.vision.MaixImageStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bridges MaixPy's `maix.display`, `maix.touchscreen`, `maix.app`, and MaixVision preview streaming
 * to the Android Compose touchscreen viewport and Web IDE live preview.
 */
object MaixDisplayBridge {

    private val _displayBitmap = MutableStateFlow<Bitmap?>(null)
    val displayBitmap: StateFlow<Bitmap?> = _displayBitmap.asStateFlow()

    private val _displayFps = MutableStateFlow(0f)
    val displayFps: StateFlow<Float> = _displayFps.asStateFlow()

    @Volatile private var displayWidth: Int = 640
    @Volatile private var displayHeight: Int = 480
    @Volatile var jpegQuality: Int = 82

    @Volatile var latestJpegFrame: ByteArray = ByteArray(0)
        private set

    val frameCounter = AtomicLong(0)

    // Listener invoked whenever a new JPEG frame is ready (used by WebIdeServer & JpegStreamer)
    @Volatile var onFrameJpegListener: ((ByteArray) -> Unit)? = null

    // FPS meter
    private var fpsWindowStartMs = System.currentTimeMillis()
    private var fpsFramesInWindow = 0

    // Touchscreen state (mapped to displayed image pixel space)
    @Volatile private var touchX: Int = 0
    @Volatile private var touchY: Int = 0
    @Volatile private var touchPressed: Boolean = false

    // App exit flag (`maix.app.need_exit()`)
    private val exitFlag = AtomicBoolean(false)

    // Virtual sys_config KV store (`maix.app.get_sys_config_kv` / `set_sys_config_kv`)
    private val sysConfig = ConcurrentHashMap<String, String>().apply {
        put("comm:method", "tcp")
        put("comm:uart_port", "/dev/ttyUSB0")
        put("comm:uart_baudrate", "115200")
        put("comm:tcp_port", "5555")
        put("npu:backend", "qnn_htp")
    }

    @JvmStatic
    fun showImage(imgHandle: Int) {
        val bmp = MaixImageStore.getBitmap(imgHandle) ?: return
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        displayWidth = copy.width
        displayHeight = copy.height
        _displayBitmap.value = copy

        // Encode JPEG for MaixVision Web IDE & MJPEG subscribers
        val baos = ByteArrayOutputStream()
        copy.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 100), baos)
        val jpeg = baos.toByteArray()
        latestJpegFrame = jpeg
        frameCounter.incrementAndGet()
        onFrameJpegListener?.invoke(jpeg)

        // Update FPS
        fpsFramesInWindow++
        val now = System.currentTimeMillis()
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= 500L) {
            _displayFps.value = (fpsFramesInWindow * 1000f) / elapsed.toFloat()
            fpsFramesInWindow = 0
            fpsWindowStartMs = now
        }
    }

    @JvmStatic
    fun sendToMaixVision(imgHandle: Int) {
        showImage(imgHandle)
    }

    @JvmStatic
    fun setTransImageQuality(quality: Int) {
        jpegQuality = quality.coerceIn(30, 100)
    }

    @JvmStatic
    fun getDisplayWidth(): Int = displayWidth

    @JvmStatic
    fun getDisplayHeight(): Int = displayHeight

    // ---- Touchscreen API ----

    fun updateTouch(normX: Float, normY: Float, pressed: Boolean) {
        touchX = (normX.coerceIn(0f, 1f) * displayWidth).toInt()
        touchY = (normY.coerceIn(0f, 1f) * displayHeight).toInt()
        touchPressed = pressed
    }

    fun updateTouchPixel(px: Int, py: Int, pressed: Boolean) {
        touchX = px.coerceIn(0, maxOf(1, displayWidth - 1))
        touchY = py.coerceIn(0, maxOf(1, displayHeight - 1))
        touchPressed = pressed
    }

    @JvmStatic
    fun readTouch(): IntArray = intArrayOf(touchX, touchY, if (touchPressed) 1 else 0)

    // ---- App Lifecycle & Config ----

    @JvmStatic
    fun needExit(): Boolean = exitFlag.get()

    @JvmStatic
    fun setExitFlag(flag: Boolean) {
        exitFlag.set(flag)
    }

    @JvmStatic
    fun getSysConfigKv(section: String, key: String, defaultValue: String = ""): String {
        return sysConfig["$section:$key"] ?: defaultValue
    }

    @JvmStatic
    fun setSysConfigKv(section: String, key: String, value: String) {
        sysConfig["$section:$key"] = value
    }

    fun resetDisplayStats() {
        _displayFps.value = 0f
        fpsFramesInWindow = 0
        fpsWindowStartMs = System.currentTimeMillis()
    }
}
