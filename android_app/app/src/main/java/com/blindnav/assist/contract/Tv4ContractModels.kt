package com.blindnav.assist.contract

import java.util.Locale

/**
 * Các kiểu dữ liệu Kotlin ánh xạ trực tiếp từ thư mục `contracts/` v1.0 của TV4
 * để app khung (TV3 - Ngày 2 / Thứ 3) kết nối end-to-end mà KHÔNG sửa file schema của TV4:
 * - `contracts/frame_packet.schema.json` -> [FramePacket]
 * - `contracts/spatial_object.schema.json` -> [SpatialObjectContract]
 * - `contracts/hazard_alert.schema.json` -> giữ sẵn qua [Alert] + [Tv4ContractCompatibility]
 */

/** Chế độ môi trường khớp đúng enum `mode` trong `contracts/frame_packet.schema.json`. */
enum class EnvironmentMode {
    INDOOR,
    OUTDOOR,
    OUTDOOR_BUSY
}

/** Định dạng ảnh đầu ra của CameraX khớp đúng enum `image.format` trong `contracts/frame_packet.schema.json`. */
enum class FrameImageFormat {
    YUV_420_888,
    RGBA_8888
}

/** Thông số ảnh chụp từ CameraX ImageAnalysis (Portrait) cho [FramePacket]. */
data class FrameImageMeta(
    val width: Int,
    val height: Int,
    val rotationDeg: Int,
    val format: FrameImageFormat = FrameImageFormat.YUV_420_888
) {
    init {
        require(width >= 1 && height >= 1) { "Kích thước ảnh phải >= 1x1 (nhận: ${width}x${height})" }
        require(rotationDeg in ALLOWED_ROTATIONS) {
            "rotationDeg phải thuộc {0, 90, 180, 270} (nhận: $rotationDeg)"
        }
    }

    companion object {
        val ALLOWED_ROTATIONS: Set<Int> = setOf(0, 90, 180, 270)
    }
}

/**
 * Giá trị IMU giữ chỗ (placeholder) cho Ngày 2 / Thứ 3 để đảm bảo [FramePacket] hợp lệ theo
 * `contracts/frame_packet.schema.json` trong khi cảm biến IMU thật + Gait LPF được tích hợp vào Thứ 5.
 */
data class FrameImuSample(
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
    val stepDetected: Boolean = false,
    val isPlaceholder: Boolean = true
) {
    init {
        require(pitchDeg in -90.0..90.0) { "pitchDeg phải nằm trong [-90, 90]" }
        require(rollDeg in -180.0..180.0) { "rollDeg phải nằm trong [-180, 180]" }
    }
}

/**
 * Bản ghi FramePacket phía Android khớp `contracts/frame_packet.schema.json` (schema_version = "1.0").
 */
data class FramePacket(
    val schemaVersion: String = Tv4ContractCompatibility.TV4_SCHEMA_VERSION,
    val frameId: Long,
    val timestampNs: Long,
    val mode: EnvironmentMode,
    val image: FrameImageMeta,
    val imu: FrameImuSample = FrameImuSample()
) {
    init {
        require(schemaVersion == Tv4ContractCompatibility.TV4_SCHEMA_VERSION) {
            "schemaVersion phải là ${Tv4ContractCompatibility.TV4_SCHEMA_VERSION}"
        }
        require(frameId >= 0L) { "frameId phải >= 0" }
        require(timestampNs >= 0L) { "timestampNs phải >= 0" }
    }
}

/**
 * Bộ chuyển đổi JSON nhẹ (không cần thư viện ngoài) xuất chuỗi JSON hợp lệ theo schema v1.0 của TV4
 * để kiểm chứng tích hợp và ghi log cấu trúc.
 */
object ContractJsonSerializer {

    /**
     * Xuất [FramePacket] sang JSON khớp 100% `contracts/frame_packet.schema.json` (additionalProperties=false).
     */
    fun toFramePacketJson(packet: FramePacket): String {
        return String.format(
            Locale.US,
            "{\"schema_version\":\"%s\",\"frame_id\":%d,\"timestamp_ns\":%d,\"mode\":\"%s\"," +
                "\"image\":{\"width\":%d,\"height\":%d,\"rotation_deg\":%d,\"format\":\"%s\"}," +
                "\"imu\":{\"pitch_deg\":%.2f,\"roll_deg\":%.2f,\"step_detected\":%s}}",
            packet.schemaVersion,
            packet.frameId,
            packet.timestampNs,
            packet.mode.name,
            packet.image.width,
            packet.image.height,
            packet.image.rotationDeg,
            packet.image.format.name,
            packet.imu.pitchDeg,
            packet.imu.rollDeg,
            packet.imu.stepDetected
        )
    }

    /**
     * Xuất một vật thể phát hiện + khoảng cách giả lập sang JSON khớp khóa của `contracts/spatial_object.schema.json`.
     * Lưu ý: ở chế độ MOCK Ngày 2, trường `depth` chỉ xuất khi [includeDepth] = true (dùng `PLAN_B` khi kiểm thử
     * strict schema hoặc ghi rõ cờ MOCK ở lớp log).
     */
    fun toSpatialObjectJson(
        frameId: Long,
        detected: DetectedObject,
        depthEstimate: ObjectDepthEstimate?,
        depthSourceForSchema: String = "PLAN_B"
    ): String {
        val base = String.format(
            Locale.US,
            "{\"schema_version\":\"%s\",\"frame_id\":%d,\"track_id\":%d,\"class_id\":%d," +
                "\"class_name\":\"%s\",\"confidence\":%.4f," +
                "\"bbox\":{\"x_min\":%.4f,\"y_min\":%.4f,\"x_max\":%.4f,\"y_max\":%.4f}",
            Tv4ContractCompatibility.TV4_SCHEMA_VERSION,
            frameId,
            detected.trackId,
            detected.classId,
            detected.className,
            detected.confidence,
            detected.bbox.xMin,
            detected.bbox.yMin,
            detected.bbox.xMax,
            detected.bbox.yMax
        )
        return if (depthEstimate != null) {
            base + String.format(
                Locale.US,
                ",\"depth\":{\"d_horiz_m\":%.3f,\"source\":\"%s\"}}",
                depthEstimate.dHorizMeters,
                depthSourceForSchema
            )
        } else {
            "$base}"
        }
    }
}
