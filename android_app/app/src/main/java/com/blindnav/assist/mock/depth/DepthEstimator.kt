package com.blindnav.assist.mock.depth

import com.blindnav.assist.contract.DepthResult
import com.blindnav.assist.contract.DetectionFrame

/**
 * Interface chuẩn hóa bộ ước lượng khoảng cách cho tầng Android (TV3).
 *
 * Mục đích:
 * - Ngày 1 sử dụng [MockDepthEstimator] trả về khoảng cách giả lập (đơn vị mét).
 * - Các ngày sau thay thế bằng bộ suy luận Depth thật (LiteRT/ONNX từ TV2) mà không đổi Pipeline hay UI.
 */
interface DepthEstimator {
    /** Tên hiển thị của bộ đo khoảng cách hiện tại. */
    val estimatorName: String

    /** Cho biết bộ đo khoảng cách hiện tại có phải bản giả lập (MOCK) hay không. */
    val isMock: Boolean

    /**
     * Ước lượng khoảng cách cho các vật thể trong [detectionFrame],
     * bảo toàn chính xác `frameId` và `timestampNs` của khung hình đầu vào.
     */
    fun estimate(detectionFrame: DetectionFrame): DepthResult
}
