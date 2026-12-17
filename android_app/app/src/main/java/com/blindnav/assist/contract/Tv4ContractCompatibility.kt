package com.blindnav.assist.contract

/**
 * Lớp adapter chuẩn bị tương thích giữa 4 kiểu dữ liệu staging phía Android
 * ([DetectionFrame], [DepthResult], [Alert], [Mode]) với thư mục `contracts/` v1.0
 * đã được TV4 khởi tạo trong monorepo:
 * - `contracts/frame_packet.schema.json` (FramePacket)
 * - `contracts/spatial_object.schema.json` (SpatialObject)
 * - `contracts/hazard_alert.schema.json` (HazardAlert)
 *
 * Nguyên tắc TV3 - Ngày 1:
 * - KHÔNG chỉnh sửa bất kỳ file nào trong thư mục `contracts/` của TV4.
 * - Tách riêng lớp adapter này để Ngày 2+ khi TV4 bàn giao model Kotlin trong `core_engine/`
 *   có thể cắm nối trực tiếp mà không phải viết lại UI hay Mock/Real ML layer.
 */
object Tv4ContractCompatibility {

    /** Phiên bản schema hiện hành trong các file JSON Schema của `contracts/`. */
    const val TV4_SCHEMA_VERSION: String = "1.0"

    /** Các giá trị enum `mode` hiện có trong `contracts/frame_packet.schema.json`. */
    val TV4_FRAME_PACKET_MODES: Set<String> = setOf("INDOOR", "OUTDOOR", "OUTDOOR_BUSY")

    /** Các giá trị enum `level` hiện có trong `contracts/hazard_alert.schema.json`. */
    val TV4_ALERT_LEVELS: Set<String> = setOf("HIGH", "CRITICAL", "FAIL_SAFE")

    /** Các giá trị enum `audio_clip` hiện có trong `contracts/hazard_alert.schema.json`. */
    val TV4_AUDIO_CLIPS: Set<String> = setOf("STOP", "LEFT", "RIGHT", "NONE")

    /** Các giá trị enum `haptic_pattern` hiện có trong `contracts/hazard_alert.schema.json`. */
    val TV4_HAPTIC_PATTERNS: Set<String> = setOf("HIGH", "CRITICAL", "FAIL_SAFE", "NONE")

    /**
     * Chuyển đổi một cặp ([DetectedObject], [ObjectDepthEstimate]) sang cấu trúc Map
     * khớp khóa trường của `contracts/spatial_object.schema.json` v1.0 (chỉ phục vụ sẵn sàng tích hợp).
     */
    fun toSpatialObjectPayload(
        frameId: Long,
        detected: DetectedObject,
        depthEstimate: ObjectDepthEstimate?
    ): Map<String, Any?> {
        val payload = linkedMapOf<String, Any?>(
            "schema_version" to TV4_SCHEMA_VERSION,
            "frame_id" to frameId,
            "track_id" to detected.trackId,
            "class_id" to detected.classId,
            "class_name" to detected.className,
            "confidence" to detected.confidence.toDouble(),
            "bbox" to mapOf(
                "x_min" to detected.bbox.xMin.toDouble(),
                "y_min" to detected.bbox.yMin.toDouble(),
                "x_max" to detected.bbox.xMax.toDouble(),
                "y_max" to detected.bbox.yMax.toDouble()
            )
        )
        if (depthEstimate != null) {
            payload["depth"] = mapOf(
                "d_horiz_m" to depthEstimate.dHorizMeters.toDouble(),
                // Lưu ý: schema v1.0 chỉ có enum YOLO26N_DEPTH / DEPTH_ANYTHING_V2 / PLAN_B;
                // ở Ngày 1 dùng nhãn đánh dấu MOCK tách biệt trong payload staging.
                "source" to DepthResult.MOCK_SOURCE_LABEL
            )
        }
        return payload
    }

    /**
     * Ánh xạ [Alert] staging phía Android sang cấu trúc khóa trường của `contracts/hazard_alert.schema.json` v1.0.
     */
    fun toHazardAlertPayload(alert: Alert): Map<String, Any?> {
        val mappedDirection = when (alert.direction) {
            AlertDirection.LEFT -> "LEFT"
            AlertDirection.CENTER -> "CENTER"
            AlertDirection.RIGHT -> "RIGHT"
            AlertDirection.STOP, AlertDirection.NONE -> "NONE"
        }
        val mappedAudioClip = when (alert.audioClip.uppercase()) {
            in TV4_AUDIO_CLIPS -> alert.audioClip.uppercase()
            else -> "NONE"
        }
        val mappedHaptic = when (alert.hapticPattern.uppercase()) {
            in TV4_HAPTIC_PATTERNS -> alert.hapticPattern.uppercase()
            else -> alert.level.name
        }
        return linkedMapOf(
            "schema_version" to TV4_SCHEMA_VERSION,
            "alert_id" to alert.alertId,
            "timestamp_ns" to alert.timestampNs,
            "frame_id" to alert.frameId,
            "level" to alert.level.name,
            "direction" to mappedDirection,
            "audio_clip" to mappedAudioClip,
            "haptic_pattern" to mappedHaptic,
            "distance_m" to alert.distanceMeters?.toDouble(),
            "fault_reason" to alert.faultReason
        )
    }

    /**
     * Kiểm tra tính nhất quán cơ bản giữa [DetectionFrame] và [DepthResult] trước khi chuyển sang Core Engine.
     */
    fun areFramesSynchronized(detectionFrame: DetectionFrame, depthResult: DepthResult): Boolean {
        return detectionFrame.frameId == depthResult.frameId &&
            detectionFrame.timestampNs == depthResult.timestampNs
    }
}
