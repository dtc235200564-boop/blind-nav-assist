package com.blindnav.assist.ml

import com.blindnav.assist.contract.DetectedObject
import com.blindnav.assist.contract.NormalizedBoundingBox
import vn.blindnav.core.ClassRegistry
import vn.blindnav.core.RawDetection
import kotlin.math.max
import kotlin.math.min

/** Ánh xạ 1 lớp từ chỉ số đầu ra model (COCO 0..79 hoặc VN-12 0..11) sang `class_id` dự án. */
data class CocoClassMapping(
    val cocoIndex: Int,
    val projectClassId: Int,
    val className: String
)

/**
 * Bộ hậu xử lý YOLO26n LiteRT trên Android (TV3 - Final Sprint).
 *
 * Hỗ trợ đồng thời:
 * - **VN-12 chính thức (`[1, 16, N]` / `[1, N, 16]`)**: 12 lớp đọc trực tiếp từ `ai_pipeline/classes.yaml` (TV1).
 * - **COCO pretrained tạm (`[1, 84, N]` / `[1, N, 84]`)**: lọc 6 lớp COCO chuẩn hoặc ánh xạ về ID VN-12.
 * - **Class-aware Greedy NMS** nhẹ trả về `List<DetectedObject>` hoặc `List<RawDetection>` cho `BlindNavCoreEngine`.
 */
object YoloPostProcessor {

    /** Bảng ánh xạ chuẩn 6 lớp COCO cho benchmark Tuần 1 (trùng chỉ số 0..5). */
    val DEFAULT_COCO6_MAPPINGS: List<CocoClassMapping> = listOf(
        CocoClassMapping(cocoIndex = 0, projectClassId = 0, className = "person"),
        CocoClassMapping(cocoIndex = 1, projectClassId = 1, className = "bicycle"),
        CocoClassMapping(cocoIndex = 2, projectClassId = 2, className = "car"),
        CocoClassMapping(cocoIndex = 3, projectClassId = 3, className = "motorbike"),
        CocoClassMapping(cocoIndex = 56, projectClassId = 4, className = "chair"),
        CocoClassMapping(cocoIndex = 60, projectClassId = 5, className = "table")
    )

    /** Bảng ánh xạ COCO pretrained -> ID VN-12 (`classes.yaml`) khi chạy tạm model COCO với `BlindNavCoreEngine`. */
    val COCO_TO_VN12_MAPPINGS: List<CocoClassMapping> = listOf(
        CocoClassMapping(cocoIndex = 0, projectClassId = 0, className = "person"),
        CocoClassMapping(cocoIndex = 3, projectClassId = 1, className = "motorbike"),
        CocoClassMapping(cocoIndex = 2, projectClassId = 2, className = "car"),
        CocoClassMapping(cocoIndex = 56, projectClassId = 10, className = "chair"),
        CocoClassMapping(cocoIndex = 60, projectClassId = 11, className = "table")
    )

    /** Tạo bảng ánh xạ trực tiếp 1-1 cho model VN-12 (12 lớp `class_id = 0..11`) từ `ClassRegistry`. */
    fun vn12MappingsFrom(registry: ClassRegistry): List<CocoClassMapping> {
        return registry.all.map { info ->
            CocoClassMapping(
                cocoIndex = info.id,
                projectClassId = info.id,
                className = info.name
            )
        }
    }

    private data class CandidateBox(
        val classId: Int,
        val className: String,
        val confidence: Float,
        val xMin: Float,
        val yMin: Float,
        val xMax: Float,
        val yMax: Float
    )

    /**
     * Giải mã tensor đầu ra phẳng [flatOutput] ứng với [outputShape] (`[1, 16, N]`, `[1, 84, N]`, `[1, N, 16]`...)
     * và áp dụng NMS nhẹ.
     */
    fun decodeAndNms(
        flatOutput: FloatArray,
        outputShape: IntArray,
        inputWidth: Int,
        inputHeight: Int,
        confThreshold: Float = DEFAULT_CONF_THRESHOLD,
        iouThreshold: Float = DEFAULT_IOU_THRESHOLD,
        maxDetections: Int = DEFAULT_MAX_DETECTIONS,
        classMappings: List<CocoClassMapping> = DEFAULT_COCO6_MAPPINGS,
        vn12Registry: ClassRegistry? = null
    ): List<DetectedObject> {
        require(outputShape.size == 3 && outputShape[0] == 1) {
            "Kỳ vọng output tensor 3 chiều [1, C, N] hoặc [1, N, C] (nhận: ${outputShape.contentToString()})"
        }
        val dim1 = outputShape[1]
        val dim2 = outputShape[2]

        val channelsFirst = when {
            dim1 in KNOWN_YOLO_CHANNELS && dim2 !in KNOWN_YOLO_CHANNELS -> true
            dim2 in KNOWN_YOLO_CHANNELS && dim1 !in KNOWN_YOLO_CHANNELS -> false
            else -> dim1 <= dim2
        }
        val channels = if (channelsFirst) dim1 else dim2
        val numBoxes = if (channelsFirst) dim2 else dim1
        val numClasses = channels - 4
        if (numClasses <= 0 || numBoxes <= 0 || flatOutput.size < channels * numBoxes) {
            return emptyList()
        }

        // Tự chọn bảng lớp phù hợp giữa VN-12 (12 lớp), COCO-80 (80 lớp), hoặc bản cắt (6/10 lớp).
        val activeMappings: List<CocoClassMapping> = when {
            numClasses == 12 && vn12Registry != null -> vn12MappingsFrom(vn12Registry)
            numClasses >= 80 && vn12Registry != null -> COCO_TO_VN12_MAPPINGS
            numClasses >= 80 -> classMappings
            else -> classMappings
                .filter { it.projectClassId in 0 until numClasses }
                .map { it.copy(cocoIndex = it.projectClassId) }
        }

        val candidates = ArrayList<CandidateBox>(32)

        for (i in 0 until numBoxes) {
            var bestScore = confThreshold
            var bestMapping: CocoClassMapping? = null

            for (m in activeMappings) {
                val clsChannel = 4 + m.cocoIndex
                if (clsChannel >= channels) continue
                val score = if (channelsFirst) {
                    flatOutput[clsChannel * numBoxes + i]
                } else {
                    flatOutput[i * channels + clsChannel]
                }
                if (score >= bestScore) {
                    bestScore = score
                    bestMapping = m
                }
            }

            if (bestMapping == null) continue

            val cx: Float
            val cy: Float
            val w: Float
            val h: Float
            if (channelsFirst) {
                cx = flatOutput[0 * numBoxes + i]
                cy = flatOutput[1 * numBoxes + i]
                w = flatOutput[2 * numBoxes + i]
                h = flatOutput[3 * numBoxes + i]
            } else {
                val base = i * channels
                cx = flatOutput[base]
                cy = flatOutput[base + 1]
                w = flatOutput[base + 2]
                h = flatOutput[base + 3]
            }

            val isPixelCoords = max(max(cx, cy), max(w, h)) > 2.0f
            val scaleX = if (isPixelCoords) 1f / inputWidth.toFloat() else 1f
            val scaleY = if (isPixelCoords) 1f / inputHeight.toFloat() else 1f

            val xMin = ((cx - w * 0.5f) * scaleX).coerceIn(0f, 1f)
            val yMin = ((cy - h * 0.5f) * scaleY).coerceIn(0f, 1f)
            val xMax = ((cx + w * 0.5f) * scaleX).coerceIn(0f, 1f)
            val yMax = ((cy + h * 0.5f) * scaleY).coerceIn(0f, 1f)

            if (xMax <= xMin || yMax <= yMin) continue

            candidates.add(
                CandidateBox(
                    classId = bestMapping.projectClassId,
                    className = bestMapping.className,
                    confidence = bestScore.coerceIn(0f, 1f),
                    xMin = xMin,
                    yMin = yMin,
                    xMax = xMax,
                    yMax = yMax
                )
            )
        }

        if (candidates.isEmpty()) return emptyList()

        candidates.sortByDescending { it.confidence }
        val kept = ArrayList<CandidateBox>(min(candidates.size, maxDetections))

        for (candidate in candidates) {
            if (kept.size >= maxDetections) break
            var suppressed = false
            for (selected in kept) {
                if (selected.classId == candidate.classId && computeIoU(selected, candidate) > iouThreshold) {
                    suppressed = true
                    break
                }
            }
            if (!suppressed) {
                kept.add(candidate)
            }
        }

        return kept.mapIndexed { idx, box ->
            DetectedObject(
                classId = box.classId,
                className = box.className,
                confidence = box.confidence,
                bbox = NormalizedBoundingBox(box.xMin, box.yMin, box.xMax, box.yMax),
                trackId = idx
            )
        }
    }

    /** Chuyển trực tiếp sang danh sách [RawDetection] để đưa vào `BlindNavCoreEngine.onDetections(...)`. */
    fun toCoreRawDetections(objects: List<DetectedObject>): List<RawDetection> {
        return objects.map { obj ->
            RawDetection(
                classId = obj.classId,
                confidence = obj.confidence,
                xMin = obj.bbox.xMin,
                yMin = obj.bbox.yMin,
                xMax = obj.bbox.xMax,
                yMax = obj.bbox.yMax
            )
        }
    }

    private fun computeIoU(a: CandidateBox, b: CandidateBox): Float {
        val interXMin = max(a.xMin, b.xMin)
        val interYMin = max(a.yMin, b.yMin)
        val interXMax = min(a.xMax, b.xMax)
        val interYMax = min(a.yMax, b.yMax)

        val interW = (interXMax - interXMin).coerceAtLeast(0f)
        val interH = (interYMax - interYMin).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f

        val areaA = (a.xMax - a.xMin) * (a.yMax - a.yMin)
        val areaB = (b.xMax - b.xMin) * (b.yMax - b.yMin)
        val unionArea = areaA + areaB - interArea
        return if (unionArea <= 0f) 0f else interArea / unionArea
    }

    private val KNOWN_YOLO_CHANNELS: Set<Int> = setOf(10, 14, 16, 84)
    const val DEFAULT_CONF_THRESHOLD: Float = 0.25f
    const val DEFAULT_IOU_THRESHOLD: Float = 0.45f
    const val DEFAULT_MAX_DETECTIONS: Int = 20
}
