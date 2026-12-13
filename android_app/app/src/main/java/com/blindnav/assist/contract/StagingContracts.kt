package com.blindnav.assist.contract

/**
 * Bộ kiểu dữ liệu STAGING (tạm thời phía Android — TV3 Ngày 1).
 *
 * Mục đích:
 * - Chuẩn bị sẵn 4 kiểu dữ liệu đầu vào/đầu ra trong phạm vi app khung Android:
 *   1. [DetectionFrame]
 *   2. [DepthResult]
 *   3. [Alert]
 *   4. [Mode]
 * - Thống nhất đồng hồ thời gian bằng `timestampNs` (từ `SystemClock.elapsedRealtimeNanos()`)
 *   và thống nhất đơn vị khoảng cách là mét (`*Meters`).
 *
 * LƯU Ý PHẠM VI:
 * - Đây KHÔNG phải hợp đồng dữ liệu chính thức thay cho TV4.
 * - Các JSON Schema chính thức nằm ở thư mục `contracts/` của monorepo do TV4 quản lý
 *   và KHÔNG bị chỉnh sửa bởi TV3.
 * - Xem thêm [Tv4ContractAdapter] để kiểm tra ánh xạ tương thích với `contracts/` v1.0 khi tích hợp Ngày 2+.
 */

/**
 * Chế độ hoạt động dự kiến của hệ thống phía app khung (staging).
 * Lưu ý tích hợp Ngày 2+: cần đối chiếu tên chế độ với `FramePacket.mode` (`INDOOR`, `OUTDOOR`, `OUTDOOR_BUSY`)
 * và `FramePacket.device.thermal_status` trong `contracts/frame_packet.schema.json`.
 */
enum class Mode {
    NORMAL,
    MODERATE,
    SEVERE_PLAN_B2
}

/**
 * Khung bao chuẩn hóa trong khoảng [0.0, 1.0] theo ảnh Portrait.
 * Định dạng 4 tọa độ tương thích trực tiếp với `bbox` trong `contracts/spatial_object.schema.json`.
 */
data class NormalizedBoundingBox(
    val xMin: Float,
    val yMin: Float,
    val xMax: Float,
    val yMax: Float
) {
    init {
        require(xMin in 0f..1f && xMax in 0f..1f && xMin <= xMax) {
            "xMin/xMax phải nằm trong [0, 1] và xMin <= xMax (nhận: $xMin..$xMax)"
        }
        require(yMin in 0f..1f && yMax in 0f..1f && yMin <= yMax) {
            "yMin/yMax phải nằm trong [0, 1] và yMin <= yMax (nhận: $yMin..$yMax)"
        }
    }
}

/**
 * Một vật thể được phát hiện trong một khung hình (staging phía Android).
 */
data class DetectedObject(
    val classId: Int,
    val className: String,
    val confidence: Float,
    val bbox: NormalizedBoundingBox,
    val trackId: Int
) {
    init {
        require(className.isNotBlank()) { "className không được rỗng" }
        require(confidence in 0f..1f) { "confidence phải nằm trong [0, 1] (nhận: $confidence)" }
        require(trackId >= 0) { "trackId phải >= 0 (nhận: $trackId)" }
    }
}

/**
 * Kiểu dữ liệu staging #1: Kết quả nhận diện vật thể của một khung hình.
 *
 * @property frameId Chỉ số khung hình tăng dần từ 0 trong mỗi phiên chạy.
 * @property timestampNs Mốc thời gian từ `SystemClock.elapsedRealtimeNanos()`.
 * @property objects Danh sách vật thể phát hiện được trong khung hình.
 * @property isMock Gắn cờ `true` khi dữ liệu được sinh từ Mock Detector (Ngày 1).
 */
data class DetectionFrame(
    val frameId: Long,
    val timestampNs: Long,
    val objects: List<DetectedObject>,
    val isMock: Boolean = true
) {
    init {
        require(frameId >= 0L) { "frameId phải >= 0" }
        require(timestampNs >= 0L) { "timestampNs phải >= 0" }
    }
}

/**
 * Khoảng trống giả lập/ước lượng cho 3 hành lang Trái / Giữa / Phải theo đơn vị mét.
 */
data class FreeSpaceMeters(
    val leftMeters: Float,
    val centerMeters: Float,
    val rightMeters: Float
) {
    init {
        require(leftMeters >= 0f && centerMeters >= 0f && rightMeters >= 0f) {
            "Khoảng cách Free-Space (mét) không được âm"
        }
    }
}

/**
 * Khoảng cách ngang ước lượng theo đơn vị mét gắn với từng vật thể theo `trackId`.
 */
data class ObjectDepthEstimate(
    val trackId: Int,
    val className: String,
    val dHorizMeters: Float
) {
    init {
        require(dHorizMeters >= 0f) { "Khoảng cách dHorizMeters không được âm (nhận: $dHorizMeters)" }
    }
}

/**
 * Kiểu dữ liệu staging #2: Kết quả ước lượng khoảng cách cho một khung hình.
 *
 * @property frameId Phải trùng khớp với [DetectionFrame.frameId] trong cùng chu kỳ khung hình.
 * @property timestampNs Phải trùng khớp với [DetectionFrame.timestampNs] (cùng đồng hồ monotonic).
 * @property objectDistances Danh sách khoảng cách ngang theo mét cho từng vật thể.
 * @property freeSpaceMeters Khoảng trống hành lang Trái / Giữa / Phải theo mét.
 * @property dropOffDetected Cờ phát hiện bậc xuống (chỉ là dữ liệu giả lập ở Ngày 1).
 * @property inferenceLatencyMs Độ trễ suy luận giả lập (ms).
 * @property isMock Luôn `true` đối với Mock Depth để phân biệt tuyệt đối với khoảng cách thực tế.
 * @property sourceLabel Nhãn nguồn dữ liệu hiển thị rõ trạng thái MOCK.
 */
data class DepthResult(
    val frameId: Long,
    val timestampNs: Long,
    val objectDistances: List<ObjectDepthEstimate>,
    val freeSpaceMeters: FreeSpaceMeters,
    val dropOffDetected: Boolean,
    val inferenceLatencyMs: Float,
    val isMock: Boolean = true,
    val sourceLabel: String = MOCK_SOURCE_LABEL
) {
    init {
        require(frameId >= 0L) { "frameId phải >= 0" }
        require(timestampNs >= 0L) { "timestampNs phải >= 0" }
        require(inferenceLatencyMs >= 0f) { "inferenceLatencyMs không được âm" }
    }

    companion object {
        const val MOCK_SOURCE_LABEL: String = "MOCK_DEPTH_NOT_REAL"
    }
}

/** Mức cảnh báo sẵn sàng tiếp nhận từ Core Engine của TV4. */
enum class AlertLevel {
    HIGH,
    CRITICAL,
    FAIL_SAFE
}

/** Hướng cảnh báo sẵn sàng tiếp nhận từ Core Engine của TV4. */
enum class AlertDirection {
    LEFT,
    CENTER,
    RIGHT,
    STOP,
    NONE
}

/**
 * Kiểu dữ liệu staging #3: Cảnh báo mà app Android (TV3) sẽ tiếp nhận từ Core Engine (TV4).
 * Ở Ngày 1, TV3 KHÔNG cài đặt Risk Scorer hay Watchdog nên không tự sinh cảnh báo thật.
 */
data class Alert(
    val alertId: Long,
    val frameId: Long?,
    val timestampNs: Long,
    val level: AlertLevel,
    val direction: AlertDirection,
    val audioClip: String,
    val hapticPattern: String,
    val distanceMeters: Float? = null,
    val faultReason: String? = null,
    val isMock: Boolean = true
) {
    init {
        require(alertId >= 0L) { "alertId phải >= 0" }
        require(timestampNs >= 0L) { "timestampNs phải >= 0" }
        if (distanceMeters != null) {
            require(distanceMeters >= 0f) { "distanceMeters không được âm" }
        }
    }
}
