package com.maixsnap.npu

import com.maixsnap.vision.VirtualFs
import java.io.File

/**
 * Full parser for Sipeed MaixCAM / MaixCAM 2 `.mud` (Model Universal Description) INI files.
 *
 * Supports:
 * - Standard `[basic]` (`type`, `model`, `model_npu`, `model_vnpu`) and `[extra]` (`model_type`,
 *   `input_type`, `mean`, `scale`, `labels`, `anchors`, `input_width`, `input_height`) sections.
 * - Automatic resolution of MaixCAM 2 `.axmodel` / `.cvimodel` references to local Snapdragon-ready
 *   `.onnx` or `.bin` (QNN context) equivalents so unmodified MaixCAM 2 `.mud` files work seamlessly.
 */
data class MudConfig(
    val mudFile: File,
    val type: String,
    val rawModelPath: String,
    val resolvedModelFile: File?,
    val resolutionNote: String,
    val modelType: String,
    val inputType: String,
    val mean: FloatArray,
    val scale: FloatArray,
    val labels: List<String>,
    val inputWidth: Int,
    val inputHeight: Int,
    val anchors: FloatArray,
    val sections: Map<String, Map<String, String>>
)

object MudModelParser {

    fun parse(path: String): MudConfig {
        val file = VirtualFs.resolvePath(path)

        // Allow passing an `.onnx` directly even without a `.mud` wrapper
        if (file.exists() && file.extension.equals("onnx", ignoreCase = true)) {
            return MudConfig(
                mudFile = file,
                type = "onnx",
                rawModelPath = file.name,
                resolvedModelFile = file,
                resolutionNote = "Direct ONNX model",
                modelType = inferModelType(file.name),
                inputType = "rgb",
                mean = floatArrayOf(0f, 0f, 0f),
                scale = floatArrayOf(1f / 255f, 1f / 255f, 1f / 255f),
                labels = DefaultLabels.COCO_80,
                inputWidth = 640,
                inputHeight = 640,
                anchors = FloatArray(0),
                sections = emptyMap()
            )
        }

        if (!file.exists()) {
            throw IllegalArgumentException(
                "Model .mud file not found: '$path' (resolved to '${file.absolutePath}'). " +
                    "Upload or download the model in MaixSnap Models tab or Web IDE."
            )
        }

        val sections = linkedMapOf<String, MutableMap<String, String>>()
        var currentSection = "basic"
        sections[currentSection] = linkedMapOf()

        for (rawLine in file.readLines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length - 1).trim().lowercase()
                sections.putIfAbsent(currentSection, linkedMapOf())
                continue
            }
            val eqIdx = line.indexOf('=')
            if (eqIdx > 0) {
                val key = line.substring(0, eqIdx).trim().lowercase()
                val value = line.substring(eqIdx + 1).trim()
                sections[currentSection]?.put(key, value)
            }
        }

        val basic = sections["basic"].orEmpty()
        val extra = sections["extra"].orEmpty()
        val baseDir = file.parentFile ?: VirtualFs.modelsDir()

        val type = (basic["type"] ?: "onnx").lowercase()
        val rawModel = basic["model_onnx"]
            ?: basic["model_qnn"]
            ?: basic["model"]
            ?: basic["model_npu"]
            ?: basic["model_vnpu"]
            ?: "${file.nameWithoutExtension}.onnx"

        val (resolvedFile, note) = resolveModelBinary(baseDir, file.nameWithoutExtension, rawModel, type)

        val modelType = (extra["model_type"] ?: inferModelType(file.nameWithoutExtension)).lowercase()
        val inputType = (extra["input_type"] ?: "rgb").lowercase()
        val mean = parseFloatCsv(extra["mean"], floatArrayOf(0f, 0f, 0f))
        val scale = parseFloatCsv(extra["scale"], floatArrayOf(1f / 255f, 1f / 255f, 1f / 255f))
        val anchors = parseFloatCsv(extra["anchors"], FloatArray(0))
        val inputW = extra["input_width"]?.toIntOrNull() ?: 0
        val inputH = extra["input_height"]?.toIntOrNull() ?: 0
        val labels = parseLabels(extra["labels"], baseDir, modelType)

        return MudConfig(
            mudFile = file,
            type = type,
            rawModelPath = rawModel,
            resolvedModelFile = resolvedFile,
            resolutionNote = note,
            modelType = modelType,
            inputType = inputType,
            mean = mean,
            scale = scale,
            labels = labels,
            inputWidth = inputW,
            inputHeight = inputH,
            anchors = anchors,
            sections = sections
        )
    }

    private fun resolveModelBinary(
        baseDir: File,
        mudStem: String,
        rawModel: String,
        type: String
    ): Pair<File?, String> {
        val direct = if (rawModel.startsWith("/")) VirtualFs.resolvePath(rawModel) else File(baseDir, rawModel)
        if (direct.exists() && (direct.extension.equals("onnx", true) || direct.extension.equals("ort", true))) {
            return direct to "Matched ONNX model (${direct.name})"
        }

        // If the MaixCAM 2 .mud points to an Axera .axmodel or Sophgo .cvimodel, transparently
        // resolve a Snapdragon-compatible .onnx model in the same folder or /root/models/.
        val rawStem = File(rawModel).nameWithoutExtension
        val normalizedStem = rawStem
            .replace(Regex("(_npu|_vnpu|_ax620e|_ax630c|_int8|_bf16|_fp16|_cv181x)$", RegexOption.IGNORE_CASE), "")

        val candidateNames = linkedSetOf(
            "$rawStem.onnx",
            "${rawStem}_qnn.onnx",
            "${rawStem}_int8.onnx",
            "$normalizedStem.onnx",
            "${normalizedStem}_int8.onnx",
            "$mudStem.onnx",
            "${mudStem}_int8.onnx"
        )
        val searchDirs = listOf(baseDir, VirtualFs.modelsDir())
        for (dir in searchDirs) {
            for (name in candidateNames) {
                val cand = File(dir, name)
                if (cand.exists()) {
                    val reason = if (type == "axmodel" || type == "cvimodel" || rawModel.endsWith(".axmodel", true)) {
                        "Translated MaixCAM 2 '$rawModel' -> Snapdragon ONNX '${cand.name}'"
                    } else {
                        "Resolved ONNX '${cand.name}'"
                    }
                    return cand to reason
                }
            }
        }

        val note = if (rawModel.endsWith(".axmodel", true) || type == "axmodel") {
            "MaixCAM 2 .axmodel ('$rawModel') targets Axera NPU and cannot execute on Snapdragon Hexagon HTP. " +
                "Place '${normalizedStem}.onnx' in ${baseDir.absolutePath} or run tools/mud_converter.py."
        } else {
            "Model binary '$rawModel' not found in ${baseDir.absolutePath}."
        }
        return null to note
    }

    private fun inferModelType(name: String): String {
        val n = name.lowercase()
        return when {
            "yolo11" in n && "pose" in n -> "yolo11_pose"
            "yolov8" in n && "pose" in n -> "yolov8_pose"
            "yolo11" in n -> "yolo11"
            "yolov8" in n -> "yolov8"
            "yolov5" in n -> "yolov5"
            "mobilenet" in n || "resnet" in n || "efficientnet" in n || "classif" in n -> "classifier"
            else -> "generic"
        }
    }

    private fun parseFloatCsv(raw: String?, default: FloatArray): FloatArray {
        if (raw.isNullOrBlank()) return default
        val parsed = raw.split(',').mapNotNull { it.trim().toFloatOrNull() }
        return if (parsed.isEmpty()) default else parsed.toFloatArray()
    }

    private fun parseLabels(raw: String?, baseDir: File, modelType: String): List<String> {
        if (raw.isNullOrBlank()) {
            return if (modelType.startsWith("yolo")) DefaultLabels.COCO_80 else emptyList()
        }
        // Check if labels points to a text file (MaixCAM 2 supports both inline CSV and labels.txt)
        if (!raw.contains(",") && (raw.endsWith(".txt", true) || raw.endsWith(".names", true))) {
            val f = if (raw.startsWith("/")) VirtualFs.resolvePath(raw) else File(baseDir, raw)
            if (f.exists()) {
                return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
}

object DefaultLabels {
    val COCO_80 = listOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
        "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
        "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
        "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
        "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
        "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
        "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard", "cell phone",
        "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase", "scissors", "teddy bear",
        "hair drier", "toothbrush"
    )
}
