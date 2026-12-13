package com.blindnav.assist.mock.detector

import com.blindnav.assist.contract.DetectionFrame

/**
 * Interface chuẩn hóa bộ nhận diện vật thể cho tầng Android (TV3).
 *
 * Mục đích:
 * - Ngày 1 sử dụng [MockObjectDetector] để chạy end-to-end không cần model thật.
 * - Các ngày sau thay thế trực tiếp bằng bộ suy luận YOLO LiteRT mà không cần sửa Pipeline hay UI.
 */
interface ObjectDetector {
    /** Tên hiển thị của bộ nhận diện hiện đang gắn vào pipeline. */
    val detectorName: String

    /** Cho biết bộ nhận diện hiện tại có phải bản giả lập (MOCK) hay không. */
    val isMock: Boolean

    /**
     * Thực hiện nhận diện vật thể cho khung hình ứng với [frameId] và [timestampNs].
     *
     * @param frameId Chỉ số khung hình do pipeline cấp phát.
     * @param timestampNs Mốc thời gian từ `SystemClock.elapsedRealtimeNanos()`.
     */
    fun detect(frameId: Long, timestampNs: Long): DetectionFrame
}
