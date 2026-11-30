package com.maixsnap.npu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.maixsnap.vision.MaixImageStore
import com.maixsnap.vision.VirtualFs
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-accelerated AI inference engine targeting Snapdragon 8 Gen 3 / 8 Elite+ Hexagon HTP NPU
 * via ONNX Runtime QNN Execution Provider, with automatic fallback to QNN-GPU, NNAPI, and CPU.
 */
object MaixNnEngine {
    private const val TAG = "MaixNnEngine"

    data class LoadedModel(
        val handle: Int,
        val config: MudConfig,
        val session: OrtSession,
        val activeBackend: String,
        val inputName: String,
        val inputWidth: Int,
        val inputHeight: Int,
        val inputChannels: Int,
        val isNchw: Boolean,
        val outputNames: List<String>
    )

    data class Detection(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val classId: Int,
        val score: Float,
        val keypoints: IntArray = IntArray(0)
    )

    data class DeviceNpuInfo(
        val socModel: String,
        val socManufacturer: String,
        val isSnapdragon8Gen3Plus: Boolean,
        val qnnAvailable: Boolean,
        val activeBackend: String,
        val lastInferenceMs: Float,
        val totalInferences: Long
    )

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val nextHandle = AtomicInteger(1)
    private val models = ConcurrentHashMap<Int, LoadedModel>()

    @Volatile
    var lastBackendName: String = "Idle (QNN HTP Ready)"
        private set

    @Volatile
    var lastInferenceMs: Float = 0f
        private set

    private val totalInferences = AtomicLong(0)

    @Volatile
    var preferredBackend: String = "qnn_htp" // "qnn_htp", "qnn_gpu", "nnapi", "cpu"

    fun getDeviceNpuInfo(): DeviceNpuInfo {
        val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
        val socMfg = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else Build.MANUFACTURER
        val upper = socModel.uppercase()
        val isSd8Gen3Plus = upper.contains("SM8650") || upper.contains("SM8750") ||
            upper.contains("SM8850") || upper.contains("SM8845") ||
            upper.contains("SM8635") || upper.contains("SM8735") ||
            socMfg.equals("Qualcomm", ignoreCase = true)
        val qnnAvail = try {
            OrtEnvironment.getAvailableProviders().any { it.name.contains("QNN", ignoreCase = true) }
        } catch (_: Throwable) {
            false
        }
        return DeviceNpuInfo(
            socModel = socModel,
            socManufacturer = socMfg,
            isSnapdragon8Gen3Plus = isSd8Gen3Plus,
            qnnAvailable = qnnAvail,
            activeBackend = lastBackendName,
            lastInferenceMs = lastInferenceMs,
            totalInferences = totalInferences.get()
        )
    }

    @JvmStatic
    fun loadModel(mudPath: String, dualBuff: Boolean = true): Int {
        val cfg = MudModelParser.parse(mudPath)
        val modelFile = cfg.resolvedModelFile
            ?: throw IllegalStateException(cfg.resolutionNote)

        val (session, backend) = createBestSession(modelFile, preferredBackend)
        lastBackendName = backend

        val inputName = session.inputNames.first()
        val info = session.inputInfo[inputName]?.info as? TensorInfo
        val shape = info?.shape ?: longArrayOf(1, 3, 640, 640)

        val isNchw: Boolean
        val channels: Int
        val inH: Int
        val inW: Int
        if (shape.size == 4) {
            if (shape[1] == 3L || shape[1] == 1L) {
                isNchw = true
                channels = shape[1].toInt()
                inH = if (shape[2] > 0) shape[2].toInt() else if (cfg.inputHeight > 0) cfg.inputHeight else 640
                inW = if (shape[3] > 0) shape[3].toInt() else if (cfg.inputWidth > 0) cfg.inputWidth else 640
            } else {
                isNchw = false
                inH = if (shape[1] > 0) shape[1].toInt() else if (cfg.inputHeight > 0) cfg.inputHeight else 640
                inW = if (shape[2] > 0) shape[2].toInt() else if (cfg.inputWidth > 0) cfg.inputWidth else 640
                channels = if (shape[3] > 0) shape[3].toInt() else 3
            }
        } else {
            isNchw = true
            channels = 3
            inW = if (cfg.inputWidth > 0) cfg.inputWidth else 640
            inH = if (cfg.inputHeight > 0) cfg.inputHeight else 640
        }

        val handle = nextHandle.getAndIncrement()
        models[handle] = LoadedModel(
            handle = handle,
            config = cfg,
            session = session,
            activeBackend = backend,
            inputName = inputName,
            inputWidth = inW,
            inputHeight = inH,
            inputChannels = channels,
            isNchw = isNchw,
            outputNames = session.outputNames.toList()
        )
        Log.i(TAG, "Loaded '${modelFile.name}' handle=$handle backend=$backend input=${inW}x${inH}x$channels (NCHW=$isNchw)")
        return handle
    }

    private fun createBestSession(modelFile: File, preference: String): Pair<OrtSession, String> {
        val cacheDir = VirtualFs.qnnCacheDir()
        val cacheFile = File(cacheDir, "${modelFile.nameWithoutExtension}_${modelFile.length()}.qnn.onnx")

        val attempts: List<Pair<String, (OrtSession.SessionOptions) -> Unit>> = buildList {
            if (preference == "qnn_htp") {
                add("QNN-HTP (Hexagon NPU)" to { opts ->
                    val qnnOpts = hashMapOf(
                        "backend_path" to "libQnnHtp.so",
                        "htp_performance_mode" to "burst",
                        "htp_graph_finalization_optimization_mode" to "3",
                        "enable_htp_fp16_precision" to "1",
                        "qnn_context_cache_enable" to "1",
                        "qnn_context_cache_path" to cacheFile.absolutePath
                    )
                    opts.addQnn(qnnOpts)
                })
                add("QNN-HTP (No Cache)" to { opts ->
                    opts.addQnn(
                        hashMapOf(
                            "backend_path" to "libQnnHtp.so",
                            "htp_performance_mode" to "burst",
                            "enable_htp_fp16_precision" to "1"
                        )
                    )
                })
            }
            if (preference == "qnn_htp" || preference == "qnn_gpu") {
                add("QNN-GPU (Adreno)" to { opts ->
                    opts.addQnn(hashMapOf("backend_path" to "libQnnGpu.so"))
                })
            }
            if (preference != "cpu") {
                add("Android NNAPI" to { opts ->
                    opts.addNnapi()
                })
            }
            add("XNNPACK CPU (4T)" to { opts ->
                opts.setIntraOpNumThreads(4)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            })
        }

        var lastError: Throwable? = null
        for ((name, configure) in attempts) {
            val opts = OrtSession.SessionOptions()
            try {
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                configure(opts)
                val session = env.createSession(modelFile.absolutePath, opts)
                return session to name
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "Backend $name unavailable for ${modelFile.name}: ${t.message}")
                try { opts.close() } catch (_: Throwable) {}
            }
        }
        throw IllegalStateException("Failed to initialize ONNX Runtime for ${modelFile.name}: ${lastError?.message}", lastError)
    }

    @JvmStatic
    fun unloadModel(handle: Int) {
        val m = models.remove(handle) ?: return
        try { m.session.close() } catch (_: Throwable) {}
    }

    @JvmStatic
    fun unloadAll() {
        for (m in models.values) {
            try { m.session.close() } catch (_: Throwable) {}
        }
        models.clear()
    }

    @JvmStatic
    fun inputWidth(handle: Int): Int = models[handle]?.inputWidth ?: 640

    @JvmStatic
    fun inputHeight(handle: Int): Int = models[handle]?.inputHeight ?: 640

    @JvmStatic
    fun inputFormat(handle: Int): Int {
        val cfg = models[handle]?.config ?: return MaixImageStore.FMT_RGB888
        return when (cfg.inputType) {
            "bgr" -> MaixImageStore.FMT_BGR888
            "gray" -> MaixImageStore.FMT_GRAYSCALE
            else -> MaixImageStore.FMT_RGB888
        }
    }

    @JvmStatic
    fun getLabels(handle: Int): Array<String> = models[handle]?.config?.labels?.toTypedArray() ?: emptyArray()

    @JvmStatic
    fun getBackendName(handle: Int): String = models[handle]?.activeBackend ?: lastBackendName

    @JvmStatic
    fun getResolutionNote(handle: Int): String = models[handle]?.config?.resolutionNote ?: ""

    private data class LetterboxMeta(
        val scaleX: Float,
        val scaleY: Float,
        val padX: Float,
        val padY: Float
    )

    private fun prepareInputTensor(
        model: LoadedModel,
        bmp: Bitmap,
        fitMode: Int
    ): Pair<OnnxTensor, LetterboxMeta> {
        val dstW = model.inputWidth
        val dstH = model.inputHeight
        val ch = model.inputChannels

        val resized: Bitmap
        val meta: LetterboxMeta
        if (fitMode == MaixImageStore.FIT_CONTAIN) {
            val scale = min(dstW.toFloat() / bmp.width, dstH.toFloat() / bmp.height)
            val nw = (bmp.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (bmp.height * scale).roundToInt().coerceAtLeast(1)
            val padX = (dstW - nw) / 2f
            val padY = (dstH - nh) / 2f
            resized = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            resized.eraseColor(android.graphics.Color.rgb(114, 114, 114))
            val canvas = android.graphics.Canvas(resized)
            canvas.drawBitmap(
                bmp,
                null,
                android.graphics.RectF(padX, padY, padX + nw, padY + nh),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            )
            meta = LetterboxMeta(scale, scale, padX, padY)
        } else {
            resized = if (bmp.width == dstW && bmp.height == dstH) {
                bmp
            } else {
                Bitmap.createScaledBitmap(bmp, dstW, dstH, true)
            }
            meta = LetterboxMeta(dstW.toFloat() / bmp.width, dstH.toFloat() / bmp.height, 0f, 0f)
        }

        val pixels = IntArray(dstW * dstH)
        resized.getPixels(pixels, 0, dstW, 0, 0, dstW, dstH)

        val cfg = model.config
        val m0 = cfg.mean.getOrElse(0) { 0f }
        val m1 = cfg.mean.getOrElse(1) { m0 }
        val m2 = cfg.mean.getOrElse(2) { m0 }
        val s0 = cfg.scale.getOrElse(0) { 1f / 255f }
        val s1 = cfg.scale.getOrElse(1) { s0 }
        val s2 = cfg.scale.getOrElse(2) { s0 }
        val isBgr = cfg.inputType == "bgr"

        val floatData = FloatArray(ch * dstW * dstH)
        val planeSize = dstW * dstH
        if (ch == 1) {
            for (i in 0 until planeSize) {
                val c = pixels[i]
                val gray = ((77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8).toFloat()
                floatData[i] = (gray - m0) * s0
            }
        } else if (model.isNchw) {
            val gOff = planeSize
            val bOff = planeSize * 2
            for (i in 0 until planeSize) {
                val c = pixels[i]
                val r = ((c shr 16) and 0xFF).toFloat()
                val g = ((c shr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                if (isBgr) {
                    floatData[i] = (b - m0) * s0
                    floatData[gOff + i] = (g - m1) * s1
                    floatData[bOff + i] = (r - m2) * s2
                } else {
                    floatData[i] = (r - m0) * s0
                    floatData[gOff + i] = (g - m1) * s1
                    floatData[bOff + i] = (b - m2) * s2
                }
            }
        } else {
            var j = 0
            for (i in 0 until planeSize) {
                val c = pixels[i]
                val r = ((c shr 16) and 0xFF).toFloat()
                val g = ((c shr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                if (isBgr) {
                    floatData[j++] = (b - m0) * s0
                    floatData[j++] = (g - m1) * s1
                    floatData[j++] = (r - m2) * s2
                } else {
                    floatData[j++] = (r - m0) * s0
                    floatData[j++] = (g - m1) * s1
                    floatData[j++] = (b - m2) * s2
                }
            }
        }

        val shape = if (model.isNchw) {
            longArrayOf(1, ch.toLong(), dstH.toLong(), dstW.toLong())
        } else {
            longArrayOf(1, dstH.toLong(), dstW.toLong(), ch.toLong())
        }
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatData), shape)
        return tensor to meta
    }

    /**
     * Runs YOLO11 / YOLOv8 / YOLOv5 / YOLO-Pose detection on Snapdragon Hexagon NPU.
     * Returns serialized strings: "x\ty\tw\th\tclassId\tscore\tkptX,kptY,..."
     */
    @JvmStatic
    fun detectYolo(
        handle: Int,
        imgHandle: Int,
        confThreshold: Float,
        iouThreshold: Float,
        fitMode: Int,
        variant: String
    ): Array<String> {
        val model = models[handle] ?: return emptyArray()
        val bmp = MaixImageStore.getBitmap(imgHandle) ?: return emptyArray()
        val (tensor, meta) = prepareInputTensor(model, bmp, fitMode)

        val t0 = System.nanoTime()
        val rawOut: FloatArray
        val outShape: LongArray
        try {
            model.session.run(mapOf(model.inputName to tensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                outShape = outTensor.info.shape
                val fb = outTensor.floatBuffer
                rawOut = FloatArray(fb.remaining())
                fb.get(rawOut)
            }
        } finally {
            tensor.close()
        }
        lastInferenceMs = (System.nanoTime() - t0) / 1_000_000f
        lastBackendName = model.activeBackend
        totalInferences.incrementAndGet()

        val detections = decodeYoloOutput(
            rawOut, outShape, variant.lowercase(), confThreshold, iouThreshold,
            meta, bmp.width, bmp.height, model.inputWidth, model.inputHeight
        )
        return detections.map { d ->
            val kptStr = if (d.keypoints.isNotEmpty()) d.keypoints.joinToString(",") else ""
            "${d.x}\t${d.y}\t${d.w}\t${d.h}\t${d.classId}\t${d.score}\t$kptStr"
        }.toTypedArray()
    }

    private fun decodeYoloOutput(
        data: FloatArray,
        shape: LongArray,
        variant: String,
        confTh: Float,
        iouTh: Float,
        meta: LetterboxMeta,
        origW: Int,
        origH: Int,
        inW: Int,
        inH: Int
    ): List<Detection> {
        val isPose = variant.contains("pose")
        val isV5 = variant == "yolov5"
        val candidates = mutableListOf<Detection>()

        // Normalize 3D shape: [1, D1, D2]
        if (shape.size < 2) return emptyList()
        val d1 = if (shape.size == 3) shape[1].toInt() else shape[0].toInt()
        val d2 = if (shape.size == 3) shape[2].toInt() else shape[1].toInt()

        // Ultralytics YOLOv8/YOLO11 export default: [1, 4+C, N] where d1 < d2 (e.g. [1, 84, 8400])
        // YOLOv5 or transposed export: [1, N, 5+C] or [1, N, 4+C] where d1 > d2 (e.g. [1, 25200, 85])
        val channelFirst = !isV5 && d1 < d2 && d1 <= 512

        if (channelFirst) {
            val numChannels = d1
            val numBoxes = d2
            val numClasses = if (isPose) 1 else (numChannels - 4)
            if (numClasses <= 0) return emptyList()

            for (i in 0 until numBoxes) {
                var bestCls = 0
                var bestScore = -1f
                if (isPose) {
                    bestScore = data[4 * numBoxes + i]
                } else {
                    for (c in 0 until numClasses) {
                        val s = data[(4 + c) * numBoxes + i]
                        if (s > bestScore) {
                            bestScore = s
                            bestCls = c
                        }
                    }
                }
                if (bestScore < confTh) continue

                var cx = data[0 * numBoxes + i]
                var cy = data[1 * numBoxes + i]
                var bw = data[2 * numBoxes + i]
                var bh = data[3 * numBoxes + i]
                // Support normalized coordinates (0..1) if model outputs normalized boxes
                if (bw <= 1.5f && bh <= 1.5f && cx <= 1.5f && cy <= 1.5f) {
                    cx *= inW; cy *= inH; bw *= inW; bh *= inH
                }

                val x1 = (((cx - bw / 2f) - meta.padX) / meta.scaleX).roundToInt().coerceIn(0, origW - 1)
                val y1 = (((cy - bh / 2f) - meta.padY) / meta.scaleY).roundToInt().coerceIn(0, origH - 1)
                val x2 = (((cx + bw / 2f) - meta.padX) / meta.scaleX).roundToInt().coerceIn(x1 + 1, origW)
                val y2 = (((cy + bh / 2f) - meta.padY) / meta.scaleY).roundToInt().coerceIn(y1 + 1, origH)

                val kpts = if (isPose && numChannels >= 56) {
                    IntArray(34).also { arr ->
                        for (k in 0 until 17) {
                            val kx = data[(5 + k * 3) * numBoxes + i]
                            val ky = data[(5 + k * 3 + 1) * numBoxes + i]
                            val kc = data[(5 + k * 3 + 2) * numBoxes + i]
                            if (kc >= 0.3f) {
                                arr[k * 2] = ((kx - meta.padX) / meta.scaleX).roundToInt().coerceIn(0, origW - 1)
                                arr[k * 2 + 1] = ((ky - meta.padY) / meta.scaleY).roundToInt().coerceIn(0, origH - 1)
                            } else {
                                arr[k * 2] = -1; arr[k * 2 + 1] = -1
                            }
                        }
                    }
                } else IntArray(0)

                candidates.add(Detection(x1, y1, x2 - x1, y2 - y1, bestCls, bestScore, kpts))
            }
        } else {
            // [1, N, C] layout (YOLOv5 or transposed YOLOv8/11)
            val numBoxes = d1
            val stride = d2
            val hasObj = isV5 || stride == 85
            val clsOffset = if (hasObj) 5 else 4
            val numClasses = stride - clsOffset
            if (numClasses <= 0) return emptyList()

            for (i in 0 until numBoxes) {
                val base = i * stride
                val objConf = if (hasObj) data[base + 4] else 1f
                if (objConf < confTh) continue

                var bestCls = 0
                var bestScore = -1f
                for (c in 0 until numClasses) {
                    val s = data[base + clsOffset + c] * objConf
                    if (s > bestScore) {
                        bestScore = s
                        bestCls = c
                    }
                }
                if (bestScore < confTh) continue

                var cx = data[base]
                var cy = data[base + 1]
                var bw = data[base + 2]
                var bh = data[base + 3]
                if (bw <= 1.5f && bh <= 1.5f && cx <= 1.5f && cy <= 1.5f) {
                    cx *= inW; cy *= inH; bw *= inW; bh *= inH
                }
                val x1 = (((cx - bw / 2f) - meta.padX) / meta.scaleX).roundToInt().coerceIn(0, origW - 1)
                val y1 = (((cy - bh / 2f) - meta.padY) / meta.scaleY).roundToInt().coerceIn(0, origH - 1)
                val x2 = (((cx + bw / 2f) - meta.padX) / meta.scaleX).roundToInt().coerceIn(x1 + 1, origW)
                val y2 = (((cy + bh / 2f) - meta.padY) / meta.scaleY).roundToInt().coerceIn(y1 + 1, origH)
                candidates.add(Detection(x1, y1, x2 - x1, y2 - y1, bestCls, bestScore))
            }
        }

        return nonMaxSuppression(candidates, iouTh)
    }

    private fun nonMaxSuppression(boxes: List<Detection>, iouThreshold: Float): List<Detection> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedByDescending { it.score }
        val kept = mutableListOf<Detection>()
        val suppressed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            if (kept.size >= 100) break
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                val b = sorted[j]
                if (a.classId == b.classId && iou(a, b) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    private fun iou(a: Detection, b: Detection): Float {
        val x1 = max(a.x, b.x)
        val y1 = max(a.y, b.y)
        val x2 = min(a.x + a.w, b.x + b.w)
        val y2 = min(a.y + a.h, b.y + b.h)
        val inter = max(0, x2 - x1) * max(0, y2 - y1)
        if (inter <= 0) return 0f
        val union = a.w * a.h + b.w * b.h - inter
        return if (union <= 0) 0f else inter.toFloat() / union.toFloat()
    }

    /**
     * Runs classification model (MobileNetV2, ResNet, etc.) and returns "idx\tprob" lines sorted descending.
     */
    @JvmStatic
    fun classify(handle: Int, imgHandle: Int, topK: Int, applySoftmax: Boolean, fitMode: Int): Array<String> {
        val model = models[handle] ?: return emptyArray()
        val bmp = MaixImageStore.getBitmap(imgHandle) ?: return emptyArray()
        val (tensor, _) = prepareInputTensor(model, bmp, fitMode)

        val t0 = System.nanoTime()
        val logits: FloatArray
        try {
            model.session.run(mapOf(model.inputName to tensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                logits = FloatArray(fb.remaining())
                fb.get(logits)
            }
        } finally {
            tensor.close()
        }
        lastInferenceMs = (System.nanoTime() - t0) / 1_000_000f
        lastBackendName = model.activeBackend
        totalInferences.incrementAndGet()

        val probs = if (applySoftmax) softmax(logits) else logits
        val k = min(max(1, topK), probs.size)
        return probs.indices
            .sortedByDescending { probs[it] }
            .take(k)
            .map { idx -> "$idx\t${probs[idx]}" }
            .toTypedArray()
    }

    /**
     * Generic `maix.nn.NN.forward_image(img)` returning map of outputName -> flat FloatArray.
     */
    @JvmStatic
    fun forwardImage(handle: Int, imgHandle: Int, fitMode: Int): Map<String, FloatArray> {
        val model = models[handle] ?: return emptyMap()
        val bmp = MaixImageStore.getBitmap(imgHandle) ?: return emptyMap()
        val (tensor, _) = prepareInputTensor(model, bmp, fitMode)

        val t0 = System.nanoTime()
        val outputs = linkedMapOf<String, FloatArray>()
        try {
            model.session.run(mapOf(model.inputName to tensor)).use { result ->
                for ((name, value) in result) {
                    val t = value as? OnnxTensor ?: continue
                    val fb = t.floatBuffer
                    val arr = FloatArray(fb.remaining())
                    fb.get(arr)
                    outputs[name] = arr
                }
            }
        } finally {
            tensor.close()
        }
        lastInferenceMs = (System.nanoTime() - t0) / 1_000_000f
        lastBackendName = model.activeBackend
        totalInferences.incrementAndGet()
        return outputs
    }

    @JvmStatic
    fun getOutputShapes(handle: Int): Map<String, LongArray> {
        val model = models[handle] ?: return emptyMap()
        return model.session.outputInfo.mapValues { (_, node) ->
            (node.info as? TensorInfo)?.shape ?: LongArray(0)
        }
    }

    private fun softmax(logits: FloatArray): FloatArray {
        if (logits.isEmpty()) return logits
        var maxVal = logits[0]
        for (v in logits) if (v > maxVal) maxVal = v
        val exps = FloatArray(logits.size)
        var sum = 0f
        for (i in logits.indices) {
            val e = exp((logits[i] - maxVal).toDouble()).toFloat()
            exps[i] = e
            sum += e
        }
        if (sum > 0f) {
            for (i in exps.indices) exps[i] /= sum
        }
        return exps
    }
}
