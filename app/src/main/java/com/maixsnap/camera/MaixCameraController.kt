package com.maixsnap.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.core.content.ContextCompat
import com.maixsnap.vision.MaixImageStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * High-speed Android Camera2 controller bridging Snapdragon ISP/Camera sensors directly
 * to MaixPy's `maix.camera.Camera` API.
 */
object MaixCameraController {
    private const val TAG = "MaixCameraController"

    @Volatile
    private lateinit var appContext: Context

    private val lock = Any()
    private val frameLock = Object()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var currentRequestBuilder: CaptureRequest.Builder? = null

    @Volatile private var targetWidth = 640
    @Volatile private var targetHeight = 480
    @Volatile private var targetFormat = MaixImageStore.FMT_RGB888
    @Volatile private var sensorOrientation = 90
    @Volatile private var isFrontFacing = false
    @Volatile private var hMirror = false
    @Volatile private var vFlip = false
    @Volatile private var manualRotation = -1 // -1 = auto from sensorOrientation
    @Volatile private var opened = AtomicBoolean(false)

    @Volatile private var latestBitmap: Bitmap? = null
    private val frameSequence = AtomicLong(0)
    private var lastReadSequence = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @JvmStatic
    fun listDevices(): Array<String> {
        if (!::appContext.isInitialized) return emptyArray()
        val mgr = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return try {
            mgr.cameraIdList.map { id ->
                val chars = mgr.getCameraCharacteristics(id)
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    else -> "external"
                }
                val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
                "$id ($facing, ${String.format("%.1f", focal)}mm)"
            }.toTypedArray()
        } catch (e: Exception) {
            Log.e(TAG, "listDevices failed", e)
            emptyArray()
        }
    }

    @SuppressLint("MissingPermission")
    @JvmStatic
    fun open(
        width: Int = 640,
        height: Int = 480,
        format: Int = MaixImageStore.FMT_RGB888,
        device: String = "",
        fps: Int = 30
    ): Boolean {
        synchronized(lock) {
            if (!::appContext.isInitialized) {
                throw IllegalStateException("Camera controller not initialized")
            }
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("CAMERA permission not granted. Please grant Camera permission in MaixSnap.")
            }

            closeInternal()

            targetWidth = width.coerceIn(64, 3840)
            targetHeight = height.coerceIn(64, 2160)
            targetFormat = format

            val mgr = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = selectCameraId(mgr, device)
                ?: throw IllegalStateException("No camera found on device")

            val chars = mgr.getCameraCharacteristics(cameraId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            isFrontFacing = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: arrayOf(Size(640, 480))
            val captureSize = chooseBestSize(yuvSizes, targetWidth, targetHeight, sensorOrientation)
            Log.i(TAG, "Opening camera $cameraId capture=${captureSize.width}x${captureSize.height} -> target=${targetWidth}x$targetHeight orient=$sensorOrientation")

            val thread = HandlerThread("MaixCam2").apply { start() }
            val handler = Handler(thread.looper)
            cameraThread = thread
            cameraHandler = handler

            val reader = ImageReader.newInstance(captureSize.width, captureSize.height, ImageFormat.YUV_420_888, 3)
            reader.setOnImageAvailableListener({ r ->
                val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val bmp = yuvToBitmap(img, targetWidth, targetHeight, targetFormat)
                    latestBitmap = bmp
                    frameSequence.incrementAndGet()
                    synchronized(frameLock) {
                        frameLock.notifyAll()
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Frame convert error: ${t.message}")
                } finally {
                    img.close()
                }
            }, handler)
            imageReader = reader

            val openLatch = CountDownLatch(1)
            var openError: String? = null

            mgr.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    cameraDevice = cam
                    try {
                        val reqBuilder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            val clampedFps = fps.coerceIn(10, 60)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(minOf(15, clampedFps), clampedFps))
                        }
                        currentRequestBuilder = reqBuilder
                        @Suppress("DEPRECATION")
                        cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                try {
                                    session.setRepeatingRequest(reqBuilder.build(), null, handler)
                                    opened.set(true)
                                } catch (e: Exception) {
                                    openError = e.message
                                }
                                openLatch.countDown()
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                openError = "Camera2 session configure failed"
                                openLatch.countDown()
                            }
                        }, handler)
                    } catch (e: Exception) {
                        openError = e.message
                        openLatch.countDown()
                    }
                }

                override fun onDisconnected(cam: CameraDevice) {
                    cam.close()
                    opened.set(false)
                    openLatch.countDown()
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    openError = "Camera2 error code $error"
                    cam.close()
                    opened.set(false)
                    openLatch.countDown()
                }
            }, handler)

            openLatch.await(5, TimeUnit.SECONDS)
            if (openError != null || !opened.get()) {
                closeInternal()
                throw IllegalStateException("Camera open failed: ${openError ?: "timeout"}")
            }
            return true
        }
    }

    @JvmStatic
    fun read(block: Boolean = true, blockMs: Int = 1000): Int {
        if (!opened.get()) return -1
        if (block) {
            val deadline = System.currentTimeMillis() + blockMs.coerceIn(10, 5000)
            synchronized(frameLock) {
                while (frameSequence.get() == lastReadSequence && opened.get()) {
                    val rem = deadline - System.currentTimeMillis()
                    if (rem <= 0) break
                    try {
                        frameLock.wait(minOf(rem, 50L))
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }
        val bmp = latestBitmap ?: return -1
        lastReadSequence = frameSequence.get()
        return MaixImageStore.wrapBitmap(bmp.copy(Bitmap.Config.ARGB_8888, true), targetFormat)
    }

    @JvmStatic
    fun isOpened(): Boolean = opened.get()

    @JvmStatic
    fun width(): Int = targetWidth

    @JvmStatic
    fun height(): Int = targetHeight

    @JvmStatic
    fun format(): Int = targetFormat

    @JvmStatic
    fun setHMirror(en: Boolean) {
        hMirror = en
    }

    @JvmStatic
    fun setVFlip(en: Boolean) {
        vFlip = en
    }

    @JvmStatic
    fun setRotation(degrees: Int) {
        manualRotation = degrees
    }

    @JvmStatic
    fun setExposure(exposureUs: Long) {
        val builder = currentRequestBuilder ?: return
        val session = captureSession ?: return
        val handler = cameraHandler ?: return
        try {
            if (exposureUs <= 0) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureUs * 1000L)
            }
            session.setRepeatingRequest(builder.build(), null, handler)
        } catch (e: Exception) {
            Log.w(TAG, "setExposure failed: ${e.message}")
        }
    }

    @JvmStatic
    fun setGain(iso: Int) {
        val builder = currentRequestBuilder ?: return
        val session = captureSession ?: return
        val handler = cameraHandler ?: return
        try {
            if (iso <= 0) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso.coerceIn(50, 6400))
            }
            session.setRepeatingRequest(builder.build(), null, handler)
        } catch (e: Exception) {
            Log.w(TAG, "setGain failed: ${e.message}")
        }
    }

    @JvmStatic
    fun close() {
        synchronized(lock) {
            closeInternal()
        }
    }

    private fun closeInternal() {
        opened.set(false)
        synchronized(frameLock) { frameLock.notifyAll() }
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        currentRequestBuilder = null
        try {
            cameraThread?.quitSafely()
            cameraThread?.join(500)
        } catch (_: Exception) {}
        cameraThread = null
        cameraHandler = null
        latestBitmap = null
        lastReadSequence = 0L
    }

    private fun selectCameraId(mgr: CameraManager, device: String): String? {
        val ids = mgr.cameraIdList
        if (ids.isEmpty()) return null
        if (device.isNotBlank()) {
            val clean = device.substringBefore(" ").trim()
            if (clean in ids) return clean
            if (clean.equals("front", true)) {
                return ids.firstOrNull {
                    mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                } ?: ids[0]
            }
        }
        return ids.firstOrNull {
            mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: ids[0]
    }

    private fun chooseBestSize(sizes: Array<Size>, reqW: Int, reqH: Int, orientation: Int): Size {
        // Sensor is usually landscape; if rotated 90/270, swap comparison target
        val needSwap = (orientation == 90 || orientation == 270)
        val wantW = if (needSwap) reqH else reqW
        val wantH = if (needSwap) reqW else reqH
        val targetPixels = wantW * wantH

        // Pick smallest size >= target (capped at 1280x960 for blazing fast real-time vision)
        val candidates = sizes.filter { it.width >= wantW && it.height >= wantH && it.width <= 1920 && it.height <= 1440 }
        if (candidates.isNotEmpty()) {
            return candidates.minBy { it.width * it.height - targetPixels }
        }
        return sizes.minBy { abs(it.width * it.height - targetPixels) }
    }

    private fun yuvToBitmap(image: Image, dstW: Int, dstH: Int, format: Int): Bitmap {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uvRowStride = uPlane.rowStride
        val uvPixStride = uPlane.pixelStride

        val yBytes = ByteArray(yBuf.remaining()).also { yBuf.get(it) }
        val uBytes = ByteArray(uBuf.remaining()).also { uBuf.get(it) }
        val vBytes = ByteArray(vBuf.remaining()).also { vBuf.get(it) }

        val argb = IntArray(w * h)
        val isGray = format == MaixImageStore.FMT_GRAYSCALE

        for (y in 0 until h) {
            val yRow = y * yRowStride
            val uvRow = (y shr 1) * uvRowStride
            val outRow = y * w
            for (x in 0 until w) {
                val yVal = (yBytes[yRow + x * yPixStride].toInt() and 0xFF)
                if (isGray) {
                    argb[outRow + x] = (0xFF shl 24) or (yVal shl 16) or (yVal shl 8) or yVal
                } else {
                    val uvOff = uvRow + (x shr 1) * uvPixStride
                    val uVal = (uBytes[uvOff].toInt() and 0xFF) - 128
                    val vVal = (vBytes[uvOff].toInt() and 0xFF) - 128

                    var r = yVal + ((1436 * vVal) shr 10)
                    var g = yVal - ((352 * uVal + 731 * vVal) shr 10)
                    var b = yVal + ((1814 * uVal) shr 10)
                    if (r < 0) r = 0 else if (r > 255) r = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255
                    argb[outRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        val rawBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        rawBmp.setPixels(argb, 0, w, 0, 0, w, h)

        val rot = if (manualRotation >= 0) manualRotation else sensorOrientation
        val m = Matrix()
        if (rot != 0) m.postRotate(rot.toFloat())
        val mirrorX = hMirror xor isFrontFacing
        if (mirrorX || vFlip) {
            m.postScale(if (mirrorX) -1f else 1f, if (vFlip) -1f else 1f)
        }
        val transformed = if (!m.isIdentity) {
            Bitmap.createBitmap(rawBmp, 0, 0, w, h, m, false).also { rawBmp.recycle() }
        } else {
            rawBmp
        }
        return if (transformed.width != dstW || transformed.height != dstH) {
            Bitmap.createScaledBitmap(transformed, dstW, dstH, true).also { transformed.recycle() }
        } else {
            transformed
        }
    }
}
