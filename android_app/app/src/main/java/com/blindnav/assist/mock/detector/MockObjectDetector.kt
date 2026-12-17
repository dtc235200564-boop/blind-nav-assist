package com.blindnav.assist.mock.detector

import com.blindnav.assist.contract.DetectedObject
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.contract.NormalizedBoundingBox
import kotlin.math.sin

/**
 * Kịch bản dữ liệu giả lập cho [MockObjectDetector] nhằm hỗ trợ kiểm thử nhiều tình huống khác nhau.
 */
enum class MockDetectionScenario(val displayName: String) {
    /** Kịch bản đường phố: người đi bộ, xe máy, ô tô, xe đạp. */
    STREET_MIX("Đường phố giả lập (person, motorbike, car, bicycle)"),

    /** Kịch bản trong nhà: ghế, bàn, người đi bộ. */
    INDOOR_OBJECTS("Trong nhà giả lập (chair, table, person)"),

    /** Kịch bản đường thoáng: không có vật thể nào trong khung hình. */
    EMPTY_SCENE("Khung hình trống giả lập (0 vật thể)")
}

/**
 * Bộ nhận diện vật thể giả lập (Ngày 1 - TV3).
 *
 * Đặc điểm:
 * - Không chạy inference YOLO thật.
 * - Chỉ sử dụng 6 lớp chuẩn COCO cho phép ở Ngày 1:
 *   `person`, `bicycle`, `car`, `motorbike`, `chair`, `table`.
 * - Giữ ổn định `trackId` giữa các khung hình và dịch chuyển nhẹ `bbox` theo `frameId`
 *   để xác minh pipeline cập nhật liên tục.
 */
class MockObjectDetector(
    initialScenario: MockDetectionScenario = MockDetectionScenario.STREET_MIX
) : ObjectDetector {

    override val detectorName: String = "MockObjectDetector (6 lớp COCO giả lập)"
    override val isMock: Boolean = true

    @Volatile
    private var scenario: MockDetectionScenario = initialScenario

    /** Trả về kịch bản giả lập hiện tại. */
    fun currentScenario(): MockDetectionScenario = scenario

    /** Đổi kịch bản giả lập để phục vụ kiểm thử UI và log. */
    fun setScenario(newScenario: MockDetectionScenario) {
        scenario = newScenario
    }

    /** Chuyển vòng sang kịch bản tiếp theo. */
    fun cycleScenario(): MockDetectionScenario {
        val values = MockDetectionScenario.entries
        val next = values[(scenario.ordinal + 1) % values.size]
        scenario = next
        return next
    }

    override fun detect(frameId: Long, timestampNs: Long): DetectionFrame {
        // Dịch chuyển nhỏ theo chu kỳ khung hình để dễ quan sát dữ liệu đang cập nhật sống.
        val drift = (sin(frameId * 0.35) * 0.03).toFloat()

        val objects: List<DetectedObject> = when (scenario) {
            MockDetectionScenario.STREET_MIX -> listOf(
                DetectedObject(
                    classId = CLASS_ID_PERSON,
                    className = "person",
                    confidence = 0.91f,
                    bbox = clampedBox(0.14f + drift, 0.28f, 0.34f + drift, 0.86f),
                    trackId = 101
                ),
                DetectedObject(
                    classId = CLASS_ID_MOTORBIKE,
                    className = "motorbike",
                    confidence = 0.87f,
                    bbox = clampedBox(0.42f - drift, 0.44f, 0.68f - drift, 0.84f),
                    trackId = 102
                ),
                DetectedObject(
                    classId = CLASS_ID_BICYCLE,
                    className = "bicycle",
                    confidence = 0.78f,
                    bbox = clampedBox(0.70f, 0.48f, 0.88f, 0.82f),
                    trackId = 103
                ),
                DetectedObject(
                    classId = CLASS_ID_CAR,
                    className = "car",
                    confidence = 0.84f,
                    bbox = clampedBox(0.58f, 0.30f, 0.94f, 0.62f),
                    trackId = 104
                )
            )

            MockDetectionScenario.INDOOR_OBJECTS -> listOf(
                DetectedObject(
                    classId = CLASS_ID_CHAIR,
                    className = "chair",
                    confidence = 0.86f,
                    bbox = clampedBox(0.18f, 0.52f, 0.42f, 0.90f),
                    trackId = 201
                ),
                DetectedObject(
                    classId = CLASS_ID_TABLE,
                    className = "table",
                    confidence = 0.82f,
                    bbox = clampedBox(0.46f + drift, 0.46f, 0.84f + drift, 0.88f),
                    trackId = 202
                ),
                DetectedObject(
                    classId = CLASS_ID_PERSON,
                    className = "person",
                    confidence = 0.93f,
                    bbox = clampedBox(0.32f - drift, 0.20f, 0.54f - drift, 0.80f),
                    trackId = 203
                )
            )

            MockDetectionScenario.EMPTY_SCENE -> emptyList()
        }

        return DetectionFrame(
            frameId = frameId,
            timestampNs = timestampNs,
            objects = objects,
            isMock = true
        )
    }

    private fun clampedBox(xMin: Float, yMin: Float, xMax: Float, yMax: Float): NormalizedBoundingBox {
        val safeXMin = xMin.coerceIn(0f, 0.95f)
        val safeYMin = yMin.coerceIn(0f, 0.95f)
        val safeXMax = xMax.coerceIn(safeXMin + 0.01f, 1f)
        val safeYMax = yMax.coerceIn(safeYMin + 0.01f, 1f)
        return NormalizedBoundingBox(safeXMin, safeYMin, safeXMax, safeYMax)
    }

    companion object {
        // 6 lớp chuẩn được phép dùng cho Mock Detector ở Ngày 1
        val ALLOWED_MOCK_CLASSES: Set<String> = setOf(
            "person",
            "bicycle",
            "car",
            "motorbike",
            "chair",
            "table"
        )

        const val CLASS_ID_PERSON = 0
        const val CLASS_ID_BICYCLE = 1
        const val CLASS_ID_CAR = 2
        const val CLASS_ID_MOTORBIKE = 3
        const val CLASS_ID_CHAIR = 4
        const val CLASS_ID_TABLE = 5
    }
}
