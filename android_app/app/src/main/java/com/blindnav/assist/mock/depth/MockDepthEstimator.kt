package com.blindnav.assist.mock.depth

import com.blindnav.assist.contract.DepthResult
import com.blindnav.assist.contract.DetectionFrame
import com.blindnav.assist.contract.FreeSpaceMeters
import com.blindnav.assist.contract.ObjectDepthEstimate
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Bộ cấu hình giả lập khoảng cách cho [MockDepthEstimator] giúp thay đổi dữ liệu kiểm thử linh hoạt.
 */
enum class MockDepthProfile(
    val displayName: String,
    val baseScaleFactor: Float,
    val simulateDropOff: Boolean
) {
    /** Khoảng cách trung bình giả lập (1.5m – 4.5m). */
    MEDIUM_RANGE("Trung bình (MOCK: ~1.5m – 4.5m)", 1.0f, false),

    /** Khoảng cách gần giả lập để kiểm thử vật cản gần (≤ 1.2m). */
    CLOSE_RANGE("Vật gần (MOCK: ~0.7m – 1.8m)", 0.45f, false),

    /** Khoảng cách xa giả lập (3.0m – 7.0m). */
    FAR_RANGE("Đường thoáng xa (MOCK: ~3.0m – 7.0m)", 1.75f, false),

    /** Kịch bản giả lập có bậc xuống phía trước. */
    DROP_OFF_TEST("Giả lập bậc xuống (MOCK Drop-off)", 0.85f, true)
}

/**
 * Bộ ước lượng khoảng cách giả lập (Ngày 1 - TV3).
 *
 * Đặc điểm:
 * - Không chạy mô hình Depth thật và không thực hiện hiệu chuẩn khoảng cách.
 * - Trả về khoảng cách theo đơn vị mét (`dHorizMeters`), gắn cứng `isMock = true`
 *   và `sourceLabel = DepthResult.MOCK_SOURCE_LABEL` để hiển thị rõ đây là dữ liệu MOCK.
 * - Bảo toàn chính xác `frameId` và `timestampNs` từ [DetectionFrame].
 * - Cho phép đổi [MockDepthProfile] hoặc chỉnh `manualOffsetMeters` để kiểm thử.
 */
class MockDepthEstimator(
    initialProfile: MockDepthProfile = MockDepthProfile.MEDIUM_RANGE
) : DepthEstimator {

    override val estimatorName: String = "MockDepthEstimator (MOCK — không phải khoảng cách thực tế)"
    override val isMock: Boolean = true

    @Volatile
    private var profile: MockDepthProfile = initialProfile

    @Volatile
    private var manualOffsetMeters: Float = 0.0f

    /** Trả về cấu hình Depth giả lập hiện tại. */
    fun currentProfile(): MockDepthProfile = profile

    /** Thay đổi cấu hình Depth giả lập phục vụ kiểm thử. */
    fun setProfile(newProfile: MockDepthProfile) {
        profile = newProfile
    }

    /** Chuyển vòng sang cấu hình Depth giả lập tiếp theo. */
    fun cycleProfile(): MockDepthProfile {
        val values = MockDepthProfile.entries
        val next = values[(profile.ordinal + 1) % values.size]
        profile = next
        return next
    }

    /** Cho phép cộng/trừ thêm độ lệch mét giả lập phục vụ kiểm thử tự động hoặc thủ công. */
    fun setManualOffsetMeters(offsetMeters: Float) {
        manualOffsetMeters = offsetMeters
    }

    override fun estimate(detectionFrame: DetectionFrame): DepthResult {
        val activeProfile = profile
        // Biến thiên nhẹ theo frameId để kiểm chứng kết quả được tính mới ở từng khung hình.
        val waveMeters = (cos(detectionFrame.frameId * 0.4) * 0.12).toFloat()

        val estimates = detectionFrame.objects.map { obj ->
            val baseMeters = baseDistanceForClass(obj.className)
            val scaled = (baseMeters * activeProfile.baseScaleFactor) + manualOffsetMeters + waveMeters
            val safeMeters = roundTwoDecimals(scaled.coerceAtLeast(0.35f))
            ObjectDepthEstimate(
                trackId = obj.trackId,
                className = obj.className,
                dHorizMeters = safeMeters
            )
        }

        val minCenter = estimates
            .filter { est ->
                val box = detectionFrame.objects.firstOrNull { it.trackId == est.trackId }?.bbox
                val centerX = if (box != null) (box.xMin + box.xMax) / 2f else 0.5f
                centerX in 0.33f..0.67f
            }
            .minOfOrNull { it.dHorizMeters }

        val defaultClear = roundTwoDecimals((5.0f * activeProfile.baseScaleFactor).coerceAtLeast(1.2f))
        val freeSpace = FreeSpaceMeters(
            leftMeters = roundTwoDecimals((3.4f * activeProfile.baseScaleFactor).coerceAtLeast(0.8f)),
            centerMeters = minCenter ?: defaultClear,
            rightMeters = roundTwoDecimals((4.1f * activeProfile.baseScaleFactor).coerceAtLeast(0.8f))
        )

        return DepthResult(
            frameId = detectionFrame.frameId,
            timestampNs = detectionFrame.timestampNs,
            objectDistances = estimates,
            freeSpaceMeters = freeSpace,
            dropOffDetected = activeProfile.simulateDropOff,
            inferenceLatencyMs = 0.0f,
            isMock = true,
            sourceLabel = DepthResult.MOCK_SOURCE_LABEL
        )
    }

    private fun baseDistanceForClass(className: String): Float = when (className) {
        "person" -> 2.10f
        "motorbike" -> 2.40f
        "bicycle" -> 2.90f
        "car" -> 4.30f
        "chair" -> 1.60f
        "table" -> 2.25f
        else -> 3.00f
    }

    private fun roundTwoDecimals(value: Float): Float = (value * 100f).roundToInt() / 100f
}
